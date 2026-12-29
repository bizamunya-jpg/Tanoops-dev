#!/usr/bin/env bash
# Deploy one environment: pull, build, health-check, roll back on failure.
#
# Usage: deploy.sh <test|staging|prod> [--force] [--to <commit>]
#        deploy.sh <test|staging|prod> --restart      same commit, new values or settings
#        deploy.sh <test|staging|prod> --check        health check only
#
# Runs as the deploy user: by the watcher, or by TanoOps through sudo -u deploy.
# Installed at /opt/tanoops/deploy.sh (root-owned). Reads /etc/tanoops/app.conf and
# /etc/tanoops/<env>.conf; the checkout is /apps/<app>/<env>.
#
#   --force        deploy even if this commit failed before
#   --to <commit>  deploy an earlier commit of the branch (rollback); the watcher then
#                  leaves the environment alone until the next push
#   --restart      build and start the commit that is checked out again, e.g. after its
#                  .env or ports changed; nothing is fetched
#
# Exit codes: 0 deployed (with --check: healthy), 1 failed (the earlier version was
# restored when there was one), 2 usage or configuration error, 3 paused because files
# tracked by git were edited on the server, 4 skipped because this commit failed before.
#
# Lines in the deploy log: <UTC time> <env> <text>. Each deploy ends with one line
#   <UTC time> <env> RESULT <deployed|failed|paused|rollback|restarted> <commit> <message>
# which is also printed (without time and env) for TanoOps to read.
set -euo pipefail

ETC=${TANOOPS_ETC:-/etc/tanoops}
APPS=${TANOOPS_APPS:-/apps}
LOG=${TANOOPS_LOG:-/var/log/tanoops/deploy.log}
HEALTH_SECONDS=${TANOOPS_HEALTH_SECONDS:-60}
read -r -a COMPOSE <<< "${TANOOPS_COMPOSE:-docker compose}"

usage() {
    echo "Usage: deploy.sh <test|staging|prod> [--force] [--to <commit>] | --restart | --check" >&2
    exit 2
}

ENV_NAME=${1:-}
case "$ENV_NAME" in
    test|staging|prod) shift ;;
    *) usage ;;
esac

FORCE=0
RESTART=0
CHECK_ONLY=0
TO=""
while [ $# -gt 0 ]; do
    case "$1" in
        --force) FORCE=1; shift ;;
        --check) CHECK_ONLY=1; shift ;;
        --restart) RESTART=1; shift ;;
        --to) [ $# -ge 2 ] || usage; TO=$2; shift 2 ;;
        *) usage ;;
    esac
done
re_commit='^[0-9a-f]{7,40}$'
if [ "$RESTART" = 1 ] && { [ -n "$TO" ] || [ "$FORCE" = 1 ]; }; then
    usage
fi
if [ -n "$TO" ] && ! [[ "$TO" =~ $re_commit ]]; then
    echo "Not a commit id: $TO" >&2
    exit 2
fi
[ "$CHECK_ONLY" = 0 ] || LOG=/dev/null

now() { date -u +%Y-%m-%dT%H:%M:%SZ; }

# Prints a line and appends it to the deploy log (a full or missing log never stops a deploy).
log() {
    printf '%s\n' "$*"
    printf '%s %s %s\n' "$(now)" "$ENV_NAME" "$*" >> "$LOG" 2>/dev/null || true
}

result() { # <deployed|failed|paused|rollback|restarted> <commit> <message>
    log "RESULT $1 $2 $3"
}

die_config() {
    echo "$*" >&2
    exit 2
}

# Runs a command, sending its output (stdout and stderr) to the log; returns its exit code.
run() {
    local status line
    set +e
    "$@" 2>&1 | while IFS= read -r line; do log "  $line"; done
    status=${PIPESTATUS[0]}
    set -e
    return "$status"
}

# Reads KEY=value lines; sets only the listed keys and requires each of them.
read_conf() {
    local file=$1 key value k
    shift
    [ -r "$file" ] || die_config "Missing or unreadable $file. Set up the app with the TanoOps wizard."
    while IFS='=' read -r key value || [ -n "$key" ]; do
        for k in "$@"; do
            if [ "$key" = "$k" ]; then
                printf -v "$k" '%s' "$value"
            fi
        done
    done < "$file"
    for k in "$@"; do
        [ -n "${!k:-}" ] || die_config "$k is missing in $file"
    done
}

check() { # <value> <regex> <name>
    [[ "$1" =~ $2 ]] || die_config "Invalid $3 in the TanoOps configuration: $1"
}

read_conf "$ETC/app.conf" APP_NAME HEALTH_PATH
read_conf "$ETC/$ENV_NAME.conf" BRANCH FRONTEND_PORT BACKEND_PORT
check "$APP_NAME" '^[a-z][a-z0-9-]{0,38}[a-z0-9]$' "app name"
check "$HEALTH_PATH" '^/[A-Za-z0-9._~/-]*$' "health path"
check "$BRANCH" '^[A-Za-z0-9._][A-Za-z0-9._/-]*$' "branch"
check "$FRONTEND_PORT" '^[0-9]{4,5}$' "frontend port"
check "$BACKEND_PORT" '^[0-9]{4,5}$' "backend port"

http_code() {
    curl --silent --output /dev/null --max-time 5 --write-out '%{http_code}' "$1" 2>/dev/null || true
}

# Frontend / and backend health path on 127.0.0.1; only 2xx counts (a redirect does not).
healthy() {
    local front="http://127.0.0.1:$FRONTEND_PORT/" back="http://127.0.0.1:$BACKEND_PORT$HEALTH_PATH"
    local deadline=$((SECONDS + HEALTH_SECONDS)) f b re_ok='^2[0-9][0-9]$'
    log "Health check: $front and $back (up to ${HEALTH_SECONDS}s)"
    while :; do
        f=$(http_code "$front")
        b=$(http_code "$back")
        if [[ "$f" =~ $re_ok ]] && [[ "$b" =~ $re_ok ]]; then
            log "Healthy: frontend $f, backend $b"
            return 0
        fi
        if [ "$SECONDS" -ge "$deadline" ]; then
            log "Not healthy: frontend ${f:-000}, backend ${b:-000} (000 = no answer; only 2xx counts)"
            return 1
        fi
        sleep 2
    done
}

if [ "$CHECK_ONLY" = 1 ]; then
    healthy
    exit $?
fi

DIR="$APPS/$APP_NAME/$ENV_NAME"
STATE="$APPS/$APP_NAME/.tanoops"
PROJECT="$APP_NAME-$ENV_NAME"
SKIP_FILE="$STATE/$ENV_NAME.skip"       # "<commit> failed" or "<branch tip> rollback"
PAUSED_FILE="$STATE/$ENV_NAME.paused"

[ -d "$DIR/.git" ] || die_config "$DIR is not set up yet. Run the first deploy from TanoOps."
cd "$DIR"
mkdir -p "$STATE"

# One deploy at a time on this server.
lock() {
    local file="$STATE/deploy.lock" waited=0
    if command -v flock >/dev/null 2>&1; then
        exec 9>"$file"
        if ! flock -n 9; then
            log "Waiting for another deploy to finish"
            flock -w 1800 9 || { echo "Another deploy is still running after 30 minutes" >&2; exit 1; }
        fi
    else
        until mkdir "$file.d" 2>/dev/null; do
            [ "$waited" -gt 0 ] || log "Waiting for another deploy to finish"
            waited=$((waited + 1))
            [ "$waited" -lt 1800 ] || { echo "Another deploy is still running after 30 minutes" >&2; exit 1; }
            sleep 1
        done
        trap 'rmdir "$STATE/deploy.lock.d" 2>/dev/null || true' EXIT
    fi
}
lock

# Builds run at low CPU and disk priority (nice and ionice need a program, not a function).
LOWPRIO=(nice -n 10)
if command -v ionice >/dev/null 2>&1; then
    LOWPRIO+=(ionice -c 3)
fi
build() { "${LOWPRIO[@]}" "${COMPOSE[@]}" -p "$PROJECT" build; }
start() { "${COMPOSE[@]}" -p "$PROJECT" up -d --remove-orphans; }

switch_to() { git checkout --quiet -B "$BRANCH" "$1"; }

short() { printf '%.7s' "$1"; }

PREV=$(git rev-parse HEAD)

# Same commit, new values or settings: build (from cache) and start again, then check.
if [ "$RESTART" = 1 ]; then
    log "Restarting $ENV_NAME at $(short "$PREV") with its current values and settings"
    if run build && run start && healthy; then
        result restarted "$PREV" "healthy"
        exit 0
    fi
    result failed "$PREV" "not healthy after the restart; put back the earlier values or settings"
    exit 1
fi

# 1. Never deploy over hand edits to tracked files (untracked files such as .env are fine).
if [ -n "$(git status --porcelain --untracked-files=no)" ]; then
    echo "Deploys of $ENV_NAME are paused: files tracked by git were changed on the server."
    if [ ! -e "$PAUSED_FILE" ]; then
        git status --porcelain --untracked-files=no | while IFS= read -r line; do log "  changed: $line"; done
        log "Undo the changes (git checkout -- . in $DIR) and deploys start again."
        result paused "$PREV" "tracked files were edited on the server"
        : > "$PAUSED_FILE"
    fi
    exit 3
fi
rm -f "$PAUSED_FILE"

# 2. Fetch and choose the commit.
log "Fetching $BRANCH"
if ! run git fetch --prune --quiet origin; then
    result failed "$PREV" "could not fetch from GitHub; nothing was changed"
    exit 1
fi
if ! TIP=$(git rev-parse --verify --quiet "refs/remotes/origin/$BRANCH^{commit}"); then
    result failed "$PREV" "branch $BRANCH was not found on GitHub; nothing was changed"
    exit 1
fi

MODE=deployed
TARGET=$TIP
if [ -n "$TO" ]; then
    MODE=rollback
    if ! TARGET=$(git rev-parse --verify --quiet "$TO^{commit}") \
            || ! git merge-base --is-ancestor "$TARGET" "$TIP"; then
        result failed "$PREV" "commit $TO is not on $BRANCH; nothing was changed"
        exit 1
    fi
elif [ "$FORCE" = 0 ] && [ -r "$SKIP_FILE" ] && [ "$(cut -d' ' -f1 "$SKIP_FILE")" = "$TARGET" ]; then
    echo "Commit $(short "$TARGET") was not deployed: it failed before, or was rolled back. Push a fix, or deploy with --force."
    exit 4
fi

log "Deploying $(short "$TARGET") to $ENV_NAME (was $(short "$PREV")): $(git log -1 --format=%s "$TARGET" | cut -c1-80)"
if ! run switch_to "$TARGET"; then
    run switch_to "$PREV" || true
    result failed "$TARGET" "git checkout failed; nothing was changed"
    exit 1
fi

mark_failed() {
    # A failed rollback keeps the earlier marker (the reason for rolling back).
    [ "$MODE" = rollback ] || echo "$TARGET failed" > "$SKIP_FILE"
}

# 3. Build first: a failed build leaves the running containers untouched.
log "Building (low priority)"
if ! run build; then
    run switch_to "$PREV" || true
    mark_failed
    result failed "$TARGET" "build failed; $(short "$PREV") is still running"
    exit 1
fi

# 4. Swap and health-check.
log "Starting containers"
if run start && healthy; then
    if [ "$MODE" = rollback ]; then
        echo "$TIP rollback" > "$SKIP_FILE"
        result rollback "$TARGET" "healthy; the watcher waits for the next push to $BRANCH"
    else
        rm -f "$SKIP_FILE"
        result deployed "$TARGET" "healthy"
    fi
    exit 0
fi

# 5. Failed after the swap: return to the recorded commit.
mark_failed
if [ "$PREV" = "$TARGET" ]; then
    result failed "$TARGET" "not healthy; there is no earlier version to return to"
    exit 1
fi
log "Returning to $(short "$PREV")"
if run switch_to "$PREV" && run build && run start && healthy; then
    result failed "$TARGET" "not healthy; returned to $(short "$PREV")"
else
    result failed "$TARGET" "not healthy; returning to $(short "$PREV") also failed, see the log"
fi
exit 1
