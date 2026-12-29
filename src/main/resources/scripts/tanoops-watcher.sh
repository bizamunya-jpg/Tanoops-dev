#!/usr/bin/env bash
# Every minute: one git ls-remote for all branches; if one changed, run deploy.sh.
#
# Usage: tanoops-watcher.sh [--once]
#
# Runs as the deploy user (systemd: tanoops-watcher.service). Each round asks GitHub once
# for the branches of every environment that is set up, then deploys, one at a time, each
# environment whose branch moved. It skips a commit that failed before or was rolled back
# (deploy.sh keeps that marker), so a broken commit is not retried every minute.
set -euo pipefail

ETC=${TANOOPS_ETC:-/etc/tanoops}
APPS=${TANOOPS_APPS:-/apps}
INTERVAL=${TANOOPS_INTERVAL:-60}
JITTER=${TANOOPS_JITTER:-15}
DEPLOY=${TANOOPS_DEPLOY:-$(cd "$(dirname "$0")" && pwd)/deploy.sh}

# Prints the value of KEY in a KEY=value file (empty if missing).
conf_value() { # <file> <key>
    local key value
    while IFS='=' read -r key value || [ -n "$key" ]; do
        if [ "$key" = "$2" ]; then
            printf '%s' "$value"
            return 0
        fi
    done < "$1"
}

round() {
    local app env branch dir var first="" refs="" remote sha local_head skip re_app re_branch
    re_app='^[a-z][a-z0-9-]{0,38}[a-z0-9]$'
    re_branch='^[A-Za-z0-9._][A-Za-z0-9._/-]*$'

    if [ ! -r "$ETC/app.conf" ]; then
        echo "No $ETC/app.conf yet; waiting"
        return 0
    fi
    app=$(conf_value "$ETC/app.conf" APP_NAME)
    [[ "$app" =~ $re_app ]] || { echo "Invalid APP_NAME in $ETC/app.conf"; return 0; }

    # Environments that are set up: a config file and a checkout.
    local envs=""
    for env in test staging prod; do
        dir="$APPS/$app/$env"
        [ -r "$ETC/$env.conf" ] && [ -d "$dir/.git" ] || continue
        branch=$(conf_value "$ETC/$env.conf" BRANCH)
        [[ "$branch" =~ $re_branch ]] || { echo "Invalid BRANCH in $ETC/$env.conf"; continue; }
        printf -v "BRANCH_$env" '%s' "$branch"
        envs="$envs $env"
        refs="$refs refs/heads/$branch"
        [ -n "$first" ] || first=$dir
    done
    [ -n "$envs" ] || return 0

    # One request for all branches. ($refs is a list of validated words.)
    # shellcheck disable=SC2086
    if ! remote=$(git -C "$first" ls-remote origin $refs 2>&1); then
        echo "Could not reach GitHub; trying again next round: $remote"
        return 0
    fi

    for env in $envs; do
        dir="$APPS/$app/$env"
        var="BRANCH_$env"
        branch=${!var}
        sha=$(printf '%s\n' "$remote" | awk -v ref="refs/heads/$branch" '$2 == ref { print $1 }')
        if [ -z "$sha" ]; then
            echo "$env: branch $branch is not on GitHub"
            continue
        fi
        local_head=$(git -C "$dir" rev-parse HEAD 2>/dev/null || true)
        skip=$(cut -d' ' -f1 "$APPS/$app/.tanoops/$env.skip" 2>/dev/null || true)
        if [ "$sha" = "$local_head" ] || [ "$sha" = "$skip" ]; then
            continue
        fi
        echo "$env: $branch moved to ${sha:0:7}; deploying"
        "$DEPLOY" "$env" || echo "$env: deploy.sh ended with exit code $?"
    done
}

if [ "${1:-}" = "--once" ]; then
    round
    exit 0
fi

while :; do
    # Jitter spreads the checks of many servers over the minute.
    sleep $((RANDOM % (JITTER + 1)))
    round || echo "Round failed; trying again next round"
    sleep "$INTERVAL"
done
