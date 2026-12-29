#!/usr/bin/env bash
# Read-only diagnosis on the server: why is an environment down? Changes nothing.
#
# Usage: diagnose.sh <test|staging|prod|all>
#
# Prints findings in the order they are checked (other output is informational):
#   FIND <ok|warn|problem> <id> <message>
#   DETAIL <id> <line>          evidence for the finding above (log excerpts)
# Ids: disk, memory, docker, nginx, nginx-config, setup:<env>, paused:<env>,
# last-deploy:<env>, container:<env>, health:<env>, site:<env>, boot, watcher.
# Exit code is 0; the app explains the findings.
set -uo pipefail
export LC_ALL=C

ETC=${TANOOPS_ETC:-/etc/tanoops}
APPS=${TANOOPS_APPS:-/apps}
LOG=${TANOOPS_LOG:-/var/log/tanoops/deploy.log}
NGINX=${TANOOPS_NGINX:-/etc/nginx}
NGINX_LOG=${TANOOPS_NGINX_LOG:-/var/log/nginx/error.log}
PROC=${TANOOPS_PROC:-/proc}

find_() { printf 'FIND %s %s %s\n' "$1" "$2" "$3"; }
# Copies lines from stdin as evidence (at most $2, the newest).
detail() { # <id> <max lines>
    local line
    tail -n "$2" | while IFS= read -r line; do printf 'DETAIL %s %s\n' "$1" "$line"; done
}
have() { command -v "$1" >/dev/null 2>&1; }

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

http_code() {
    local code
    code=$(curl --silent --output /dev/null --max-time 5 --write-out '%{http_code}' "$1" 2>/dev/null) || true
    [[ "$code" =~ ^[0-9]{3}$ ]] || code=000
    printf '%s' "$code"
}

# What an HTTP code means for a health check.
explain_code() {
    case "$1" in
        000) echo "does not answer" ;;
        2??) echo "answers $1" ;;
        3??) echo "answers $1 (a redirect; only 2xx counts as healthy)" ;;
        4??) echo "answers $1 (not found or refused; check the health path)" ;;
        *) echo "answers $1 (a server error)" ;;
    esac
}

WHICH=${1:-all}
case "$WHICH" in
    test|staging|prod) ENVS=$WHICH ;;
    all) ENVS="test staging prod" ;;
    *) echo "Usage: diagnose.sh <test|staging|prod|all>" >&2; exit 2 ;;
esac

# --- The machine --------------------------------------------------------------
disk_line=$(df -Pk / 2>/dev/null | tail -n 1)
if [ -n "$disk_line" ]; then
    read -r _ _ _ avail pct _ <<< "$disk_line"
    pct=${pct%\%}
    if [ "$pct" -ge 95 ]; then
        find_ problem disk "The disk is ${pct}% full ($(( avail / 1024 )) MB free)"
    elif [ "$pct" -ge 85 ]; then
        find_ warn disk "The disk is ${pct}% full ($(( avail / 1024 )) MB free)"
    else
        find_ ok disk "Disk ${pct}% used"
    fi
fi

if have journalctl; then
    ooms=$(journalctl -k --since "-24h" --no-pager -q 2>/dev/null | grep -iE 'out of memory|oom-kill' || true)
    if [ -n "$ooms" ]; then
        find_ warn memory "Programs were stopped for lack of memory in the last 24 hours"
        printf '%s\n' "$ooms" | detail memory 5
    else
        find_ ok memory "No programs stopped for lack of memory"
    fi
fi

docker_ok=0
if have docker && docker info >/dev/null 2>&1; then
    docker_ok=1
    find_ ok docker "Docker is running"
else
    find_ problem docker "Docker is not running"
    if have systemctl; then
        systemctl status docker --no-pager 2>&1 | detail docker 8
    fi
fi

nginx_ok=1
if have systemctl && ! systemctl is-active --quiet nginx 2>/dev/null; then
    nginx_ok=0
    find_ problem nginx "nginx is not running: no website on this server can be reached"
    systemctl status nginx --no-pager 2>&1 | detail nginx 8
elif have nginx; then
    find_ ok nginx "nginx is running"
fi
if have nginx; then
    if out=$(nginx -t 2>&1); then
        find_ ok nginx-config "The nginx configuration is valid"
    else
        find_ problem nginx-config "The nginx configuration has an error"
        printf '%s\n' "$out" | detail nginx-config 8
    fi
fi

# --- The app's environments ---------------------------------------------------
app=$(conf_value "$ETC/app.conf" APP_NAME)
if ! [[ "$app" =~ ^[a-z][a-z0-9-]{0,38}[a-z0-9]$ ]]; then
    find_ problem setup "No TanoOps app is set up on this server ($ETC/app.conf is missing)"
    exit 0
fi
health_path=$(conf_value "$ETC/app.conf" HEALTH_PATH)
[[ "$health_path" =~ ^/[A-Za-z0-9._~/-]*$ ]] || health_path=/

for env in $ENVS; do
    conf="$ETC/$env.conf"
    dir="$APPS/$app/$env"
    if [ ! -r "$conf" ] || [ ! -d "$dir/.git" ]; then
        if [ "$WHICH" != all ]; then
            find_ problem "setup:$env" "$env is not set up on this server"
        fi
        continue
    fi
    find_ ok "setup:$env" "$env is set up in $dir"

    if [ -e "$APPS/$app/.tanoops/$env.paused" ]; then
        find_ problem "paused:$env" "Deploys of $env are paused: files tracked by git were edited on the server"
        git -c safe.directory="$dir" -C "$dir" status --porcelain --untracked-files=no 2>/dev/null \
            | detail "paused:$env" 10
    fi

    last=$(grep -E "^[^ ]+ $env RESULT " "$LOG" 2>/dev/null | tail -n 1 || true)
    case "$last" in
        *" RESULT failed "*)
            find_ warn "last-deploy:$env" "The last deploy of $env failed: ${last#* RESULT failed }"
            grep -E "^[^ ]+ $env " "$LOG" 2>/dev/null | detail "last-deploy:$env" 15 ;;
        *" RESULT "*)
            find_ ok "last-deploy:$env" "Last deploy of $env: ${last#* RESULT }" ;;
    esac

    if [ "$docker_ok" = 1 ]; then
        found=0
        while IFS='|' read -r name state status; do
            [ -n "$name" ] || continue
            found=1
            case "$state:$status" in
                running:*"(unhealthy)"*)
                    find_ problem "container:$env" "Container $name is running but reports itself unhealthy"
                    docker logs --tail 20 "$name" 2>&1 </dev/null | detail "container:$env" 20 ;;
                running:*)
                    find_ ok "container:$env" "Container $name is running ($status)" ;;
                exited:"Exited (0)"*)
                    find_ ok "container:$env" "Container $name finished its work ($status)" ;;
                restarting:*)
                    find_ problem "container:$env" "Container $name keeps crashing and restarting ($status)"
                    docker logs --tail 20 "$name" 2>&1 </dev/null | detail "container:$env" 20 ;;
                *)
                    find_ problem "container:$env" "Container $name is stopped ($status)"
                    docker logs --tail 20 "$name" 2>&1 </dev/null | detail "container:$env" 20 ;;
            esac
        done < <(docker ps -a --filter "label=com.docker.compose.project=$app-$env" \
            --format '{{.Names}}|{{.State}}|{{.Status}}' 2>/dev/null)
        if [ "$found" = 0 ]; then
            find_ problem "container:$env" "$env has no containers: it was never started or was removed"
        fi
    fi

    front=$(conf_value "$conf" FRONTEND_PORT)
    back=$(conf_value "$conf" BACKEND_PORT)
    if have curl && [[ "$front" =~ ^[0-9]{4,5}$ ]] && [[ "$back" =~ ^[0-9]{4,5}$ ]]; then
        f=$(http_code "http://127.0.0.1:$front/")
        b=$(http_code "http://127.0.0.1:$back$health_path")
        if [[ "$f" =~ ^2 ]] && [[ "$b" =~ ^2 ]]; then
            find_ ok "health:$env" "$env frontend and backend answer ($f, $b)"
        else
            [[ "$f" =~ ^2 ]] || find_ problem "health:$env" \
                "The $env frontend on 127.0.0.1:$front $(explain_code "$f")"
            [[ "$b" =~ ^2 ]] || find_ problem "health:$env" \
                "The $env backend on 127.0.0.1:$back$health_path $(explain_code "$b")"
        fi
    fi

    site="$app-$env.conf"
    if [ "$nginx_ok" = 1 ] && [ -d "$NGINX/sites-enabled" ]; then
        if [ -e "$NGINX/sites-enabled/$site" ]; then
            find_ ok "site:$env" "The nginx site $site is enabled"
        else
            find_ problem "site:$env" "The nginx site $site is not enabled: its domains do not reach $env"
        fi
    fi
    domain=$(conf_value "$conf" FRONTEND_DOMAIN)
    if [[ "$domain" =~ ^[a-z0-9.-]+$ ]] && [ -r "$NGINX_LOG" ]; then
        errors=$(tail -n 500 "$NGINX_LOG" | grep -F "$domain" || true)
        if [ -n "$errors" ]; then
            find_ warn "site:$env" "nginx logged errors for $domain"
            printf '%s\n' "$errors" | detail "site:$env" 5
        fi
    fi
done

# --- Restarts and the watcher -------------------------------------------------
if [ -r "$PROC/uptime" ]; then
    read -r up _ < "$PROC/uptime"
    up=${up%.*}
    if [ "$up" -lt 86400 ]; then
        find_ warn boot "The server restarted $(( up / 3600 )) h $(( up % 3600 / 60 )) min ago"
        if have journalctl; then
            journalctl -b -1 -p err --no-pager -q -n 15 2>/dev/null | detail boot 15
        fi
    fi
fi

if have systemctl; then
    if systemctl is-active --quiet tanoops-watcher 2>/dev/null; then
        find_ ok watcher "The watcher is running"
    else
        find_ warn watcher "The watcher is not running: pushes will not deploy"
        journalctl -u tanoops-watcher --no-pager -q -n 10 2>/dev/null | detail watcher 10
    fi
fi
exit 0
