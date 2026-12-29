#!/usr/bin/env bash
# Team access: the SSH keys that may log in as root (server administration) and deploy (the apps).
#
# Usage (as root):
#   team-keys.sh list                 prints "KEY <line>" for every key root accepts
#   team-keys.sh add '<key line>'     adds an ed25519 key for root and deploy (once)
#   team-keys.sh remove '<key line>'  removes that exact line for root and deploy
# Exit codes: 0 done, 1 a step failed, 2 bad usage or not an ed25519 key line,
#             3 refused: removing it would leave root with no key.
# TANOOPS_ROOT_HOME and TANOOPS_DEPLOY_HOME override the home folders (tests).
set -euo pipefail
export LC_ALL=C

ROOT_HOME="${TANOOPS_ROOT_HOME:-/root}"
DEPLOY_HOME="${TANOOPS_DEPLOY_HOME:-/home/deploy}"
KEY_RE='^ssh-ed25519 [A-Za-z0-9+/]+=* [A-Za-z0-9._@-]+$'

die() { printf 'ERROR: %s\n' "$1" >&2; exit "${2:-1}"; }
usage() { die "Usage: team-keys.sh list | add '<key line>' | remove '<key line>'" 2; }

# keys <file>: the key lines of an authorized_keys file (no blanks, no comments)
keys() {
    [ -f "$1" ] || return 0
    grep -v -e '^[[:space:]]*$' -e '^[[:space:]]*#' "$1" || true
}

# ensure <user> <home>: ~/.ssh and authorized_keys exist with the right owner and modes
ensure() {
    local dir="$2/.ssh"
    mkdir -p "$dir"
    touch "$dir/authorized_keys"
    chmod 700 "$dir"
    chmod 600 "$dir/authorized_keys"
    if [ "$(id -u)" -eq 0 ] && id "$1" >/dev/null 2>&1; then
        chown "$1:$1" "$dir" "$dir/authorized_keys"
    fi
}

add_to() {
    ensure "$1" "$2"
    local file="$2/.ssh/authorized_keys"
    if ! grep -qxF -- "$KEY" "$file"; then
        printf '%s\n' "$KEY" >> "$file"
    fi
}

# remove_from <user> <home>: rewrites the file without the line (atomic move, same modes)
remove_from() {
    local file="$2/.ssh/authorized_keys" tmp
    [ -f "$file" ] || return 0
    grep -qxF -- "$KEY" "$file" || return 0
    tmp=$(mktemp "$file.XXXXXX")
    grep -vxF -- "$KEY" "$file" > "$tmp" || true
    chmod 600 "$tmp"
    if [ "$(id -u)" -eq 0 ] && id "$1" >/dev/null 2>&1; then
        chown "$1:$1" "$tmp"
    fi
    mv -f "$tmp" "$file"
}

[ $# -ge 1 ] || usage
case "$1" in
    list)
        [ $# -eq 1 ] || usage
        keys "$ROOT_HOME/.ssh/authorized_keys" | while IFS= read -r line; do
            printf 'KEY %s\n' "$line"
        done
        ;;
    add)
        [ $# -eq 2 ] || usage
        KEY="$2"
        [[ "$KEY" =~ $KEY_RE ]] || die "Not an ed25519 public key line" 2
        add_to root "$ROOT_HOME"
        add_to deploy "$DEPLOY_HOME"
        echo "Added ${KEY##* } for root and deploy."
        ;;
    remove)
        [ $# -eq 2 ] || usage
        KEY="$2"
        [ -n "$KEY" ] || usage
        root_file="$ROOT_HOME/.ssh/authorized_keys"
        left=$(keys "$root_file" | grep -cvxF -- "$KEY" || true)
        if [ "${left:-0}" -eq 0 ]; then
            die "Refused: that is the only key root accepts; nobody could log in afterwards." 3
        fi
        remove_from root "$ROOT_HOME"
        remove_from deploy "$DEPLOY_HOME"
        echo "Removed it for root and deploy."
        ;;
    *) usage ;;
esac
