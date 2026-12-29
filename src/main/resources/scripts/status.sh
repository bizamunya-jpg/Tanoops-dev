#!/usr/bin/env bash
# Read-only status of the server and its environments: the dashboard and the health
# check on sign-in. Changes nothing.
#
# Usage: status.sh
#
# Prints one line per fact (other output is informational):
#   STAT cpu <percent>                      busy CPU over half a second
#   STAT cpus <count>
#   STAT mem <used MB> <total MB>
#   STAT disk <used %> <free MB>            the root file system
#   STAT uptime <seconds>
#   ENV <env> <branch> <commit|-> <state> <commit subject>
#                                           state: ready, paused, rolled-back or not-set-up
#   HEALTH <env> <frontend code> <backend code>   000 = no answer; only 2xx is healthy
#   CONTAINER <env> <name> <state> <status>
#   DEPLOY <deploy log line>                the newest result line of each environment
#   ITEM <ok|warn|problem> <id> <message>   the health check
# Exit code is 0 even when items are problems; the app decides.
set -uo pipefail
export LC_ALL=C

ETC=${TANOOPS_ETC:-/etc/tanoops}
APPS=${TANOOPS_APPS:-/apps}
LOG=${TANOOPS_LOG:-/var/log/tanoops/deploy.log}
PROC=${TANOOPS_PROC:-/proc}
CERTS=${TANOOPS_CERTS:-/etc/letsencrypt/live}

item() { printf 'ITEM %s %s %s\n' "$1" "$2" "$3"; }
have() { command -v "$1" >/dev/null 2>&1; }

# Prints the value of KEY in a KEY=value file (empty if missing); never sources the file.
conf_value() { # <file> <key>
    local key value
    [ -r "$1" ] || return 0
    while IFS='=' read -r key value || [ -n "$key" ]; do
        if [ "$key" = "$2" ]; then
            printf '%s' "$value"
            return 0
        fi
    done < "$1"
}

re_app='^[a-z][a-z0-9-]{0,38}[a-z0-9]$'
re_branch='^[A-Za-z0-9._][A-Za-z0-9._/-]*$'
re_port='^[0-9]{4,5}$'

# --- The machine --------------------------------------------------------------
cpu_sample() { # prints "<busy> <total>"
    local _ u n s i w q sq st rest
    read -r _ u n s i w q sq st rest < "$PROC/stat" || return 1
    echo "$((u + n + s + q + sq + st)) $((u + n + s + i + w + q + sq + st))"
}
if [ -r "$PROC/stat" ]; then
    first=$(cpu_sample) && sleep 0.5 && second=$(cpu_sample) && {
        busy=$(( ${second% *} - ${first% *} ))
        total=$(( ${second#* } - ${first#* } ))
        [ "$total" -gt 0 ] && echo "STAT cpu $(( busy * 100 / total ))"
    }
fi
if have nproc; then
    echo "STAT cpus $(nproc)"
fi

if [ -r "$PROC/meminfo" ]; then
    mem_total=0; mem_avail=0
    while read -r key value _; do
        case "$key" in
            MemTotal:) mem_total=$value ;;
            MemAvailable:) mem_avail=$value ;;
        esac
    done < "$PROC/meminfo"
    if [ "$mem_total" -gt 0 ]; then
        echo "STAT mem $(( (mem_total - mem_avail) / 1024 )) $(( mem_total / 1024 ))"
        if [ $(( mem_avail * 100 / mem_total )) -lt 10 ]; then
            item warn memory "Only $(( mem_avail / 1024 )) MB of $(( mem_total / 1024 )) MB memory is free"
        else
            item ok memory "$(( mem_avail / 1024 )) MB of $(( mem_total / 1024 )) MB memory free"
        fi
    fi
fi

# df -P: Filesystem 1024-blocks Used Available Capacity Mounted-on
disk_line=$(df -Pk / 2>/dev/null | tail -n 1)
if [ -n "$disk_line" ]; then
    read -r _ _ _ disk_avail disk_pct _ <<< "$disk_line"
    disk_pct=${disk_pct%\%}
    disk_free_mb=$(( disk_avail / 1024 ))
    echo "STAT disk $disk_pct $disk_free_mb"
    if [ "$disk_pct" -ge 90 ]; then
        item problem disk "Disk is ${disk_pct}% full ($disk_free_mb MB free); builds and logs will start failing"
    elif [ "$disk_pct" -ge 80 ]; then
        item warn disk "Disk is ${disk_pct}% full ($disk_free_mb MB free)"
    else
        item ok disk "Disk ${disk_pct}% used ($disk_free_mb MB free)"
    fi
fi

if [ -r "$PROC/uptime" ]; then
    read -r up _ < "$PROC/uptime"
    echo "STAT uptime ${up%.*}"
fi

if have journalctl; then
    ooms=$(journalctl -k --since "-24h" --no-pager -q 2>/dev/null | grep -ciE 'out of memory|oom-kill' || true)
    if [ "${ooms:-0}" -gt 0 ]; then
        item warn oom "$ooms programs were stopped for lack of memory in the last 24 hours"
    else
        item ok oom "No programs stopped for lack of memory in the last 24 hours"
    fi
    failed=$(journalctl -u ssh -u sshd --since "-24h" --no-pager -q 2>/dev/null \
        | grep -cE 'Failed password|Failed publickey|Invalid user' || true)
    if [ "${failed:-0}" -ge 500 ]; then
        item warn ssh-logins "$failed failed SSH logins in the last 24 hours (fail2ban blocks repeat attempts)"
    else
        item ok ssh-logins "${failed:-0} failed SSH logins in the last 24 hours"
    fi
fi

if [ -x /usr/lib/update-notifier/apt-check ]; then
    # Prints "<updates>;<security updates>" on stderr.
    counts=$(/usr/lib/update-notifier/apt-check 2>&1 >/dev/null || true)
    security=${counts#*;}
    if [[ "$security" =~ ^[0-9]+$ ]] && [ "$security" -gt 0 ]; then
        item warn updates "$security security updates are waiting (they install automatically each night)"
    elif [[ "$security" =~ ^[0-9]+$ ]]; then
        item ok updates "No security updates waiting"
    fi
fi
if [ -e /var/run/reboot-required ]; then
    item warn reboot "A restart is needed to finish installing updates"
fi

if have systemctl; then
    if systemctl is-active --quiet tanoops-watcher 2>/dev/null; then
        item ok watcher "The watcher is running"
    else
        item problem watcher "The watcher is not running: pushes will not deploy"
    fi
    if ! systemctl is-active --quiet fail2ban 2>/dev/null; then
        item warn fail2ban "fail2ban is not running: repeated SSH login attempts are not blocked"
    fi
fi

# --- The app's environments ---------------------------------------------------
app=$(conf_value "$ETC/app.conf" APP_NAME)
if ! [[ "$app" =~ $re_app ]]; then
    item problem app "No TanoOps app is set up on this server ($ETC/app.conf is missing or invalid)"
    exit 0
fi

docker_ok=0
if have docker && docker info >/dev/null 2>&1; then
    docker_ok=1
    item ok docker "Docker is running"
else
    item problem docker "Docker is not running"
fi

http_code() {
    local code
    code=$(curl --silent --output /dev/null --max-time 3 --write-out '%{http_code}' "$1" 2>/dev/null) || true
    [[ "$code" =~ ^[0-9]{3}$ ]] || code=000
    printf '%s' "$code"
}

for env in test staging prod; do
    conf="$ETC/$env.conf"
    dir="$APPS/$app/$env"
    branch=$(conf_value "$conf" BRANCH)
    if [ ! -r "$conf" ] || [ ! -d "$dir/.git" ] || ! [[ "$branch" =~ $re_branch ]]; then
        continue
    fi

    commit=$(git -c safe.directory="$dir" -C "$dir" rev-parse HEAD 2>/dev/null || echo -)
    subject=$(git -c safe.directory="$dir" -C "$dir" log -1 --format=%s 2>/dev/null || true)
    state=ready
    skip=$(cat "$APPS/$app/.tanoops/$env.skip" 2>/dev/null || true)
    [ "${skip#* }" = "rollback" ] && state=rolled-back
    [ -e "$APPS/$app/.tanoops/$env.paused" ] && state=paused
    echo "ENV $env $branch $commit $state $subject"

    front=$(conf_value "$conf" FRONTEND_PORT)
    back=$(conf_value "$conf" BACKEND_PORT)
    health=$(conf_value "$ETC/app.conf" HEALTH_PATH)
    [[ "$health" =~ ^/[A-Za-z0-9._~/-]*$ ]] || health=/
    if have curl && [[ "$front" =~ $re_port ]] && [[ "$back" =~ $re_port ]]; then
        f=$(http_code "http://127.0.0.1:$front/")
        b=$(http_code "http://127.0.0.1:$back$health")
        echo "HEALTH $env $f $b"
        if [[ "$f" =~ ^2 ]] && [[ "$b" =~ ^2 ]]; then
            item ok "health:$env" "$env answers (frontend $f, backend $b)"
        else
            item problem "health:$env" "$env is down (frontend $f, backend $b; 000 = no answer)"
        fi
    fi

    if [ "$docker_ok" = 1 ]; then
        found=0; stopped=""
        while IFS='|' read -r name cstate cstatus; do
            [ -n "$name" ] || continue
            found=1
            echo "CONTAINER $env $name $cstate $cstatus"
            case "$cstate:$cstatus" in
                running:*"(unhealthy)"*) stopped="$stopped $name" ;;
                running:*|exited:"Exited (0)"*) ;;
                *) stopped="$stopped $name" ;;
            esac
        done < <(docker ps -a --filter "label=com.docker.compose.project=$app-$env" \
            --format '{{.Names}}|{{.State}}|{{.Status}}' 2>/dev/null)
        if [ "$found" = 0 ]; then
            item problem "containers:$env" "$env has no containers"
        elif [ -n "$stopped" ]; then
            item problem "containers:$env" "Stopped or crashing in $env:$stopped"
        else
            item ok "containers:$env" "$env containers are running"
        fi
    fi

    cert="$CERTS/$app-$env/cert.pem"
    if [ -r "$cert" ] && have openssl; then
        until=$(openssl x509 -enddate -noout -in "$cert" 2>/dev/null | sed 's/^notAfter=//')
        if ! openssl x509 -checkend $(( 7 * 86400 )) -noout -in "$cert" >/dev/null 2>&1; then
            item problem "ssl:$env" "The $env HTTPS certificate expires within 7 days ($until); renewal is failing"
        elif ! openssl x509 -checkend $(( 21 * 86400 )) -noout -in "$cert" >/dev/null 2>&1; then
            item warn "ssl:$env" "The $env HTTPS certificate expires soon ($until); certbot should renew it"
        else
            item ok "ssl:$env" "The $env HTTPS certificate is valid until $until"
        fi
    else
        item warn "ssl:$env" "$env has no HTTPS certificate"
    fi

    last=$(grep -E "^[^ ]+ $env RESULT " "$LOG" 2>/dev/null | tail -n 1 || true)
    [ -z "$last" ] || echo "DEPLOY $last"
done
exit 0
