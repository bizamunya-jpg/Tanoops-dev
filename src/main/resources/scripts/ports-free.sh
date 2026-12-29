#!/usr/bin/env bash
# Fail if another program holds the environment's ports.
#
# Usage: ports-free.sh <compose project> <port>...
#
# A port is fine if nothing listens on it, or if the environment's own containers
# (Docker Compose project <app>-<env>) publish it, as after an earlier deploy.
# Exit codes: 0 all free, 1 a port is used by something else, 2 usage error.
set -euo pipefail

re_project='^[a-z][a-z0-9-]{0,38}[a-z0-9]-(test|staging|prod)$'
re_port='^[0-9]{1,5}$'
if [ $# -lt 2 ] || ! [[ "$1" =~ $re_project ]]; then
    echo "Usage: ports-free.sh <app>-<env> <port>..." >&2
    exit 2
fi
project=$1
shift

if ! command -v ss >/dev/null 2>&1; then
    echo "The ss command is missing (package iproute2)." >&2
    exit 2
fi

ours=""
if command -v docker >/dev/null 2>&1; then
    ours=$(docker ps --filter "label=com.docker.compose.project=$project" --format '{{.Ports}}' 2>/dev/null || true)
fi

busy=0
for port in "$@"; do
    [[ "$port" =~ $re_port ]] || { echo "Not a port: $port" >&2; exit 2; }
    listeners=$(ss -H -ltnp "sport = :$port" 2>/dev/null || true)
    if [ -z "$listeners" ]; then
        echo "Port $port is free"
    elif printf '%s\n' "$ours" | grep -Eq "(^|[ ,])(127\.0\.0\.1|0\.0\.0\.0|\[::\]|::):$port->"; then
        echo "Port $port is used by $project itself (fine)"
    else
        program=$(printf '%s\n' "$listeners" | grep -o 'users:(("[^"]*"' | head -n 1 | cut -d'"' -f2 || true)
        echo "Port $port is already used by ${program:-another program}. Choose other ports or stop it."
        busy=1
    fi
done
exit "$busy"
