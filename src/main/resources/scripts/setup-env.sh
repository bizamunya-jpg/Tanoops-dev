#!/usr/bin/env bash
# Create an environment's folder and clone the repository into it as deploy.
#
# Usage: setup-env.sh <test|staging|prod>      (as root)
#
# Reads /etc/tanoops/app.conf (APP_NAME, REPO) and /etc/tanoops/<env>.conf (BRANCH).
# Clones git@github.com:<REPO>.git into /apps/<app>/<env> with the deploy key.
# An existing checkout of the same repository is kept. Safe to run again.
set -euo pipefail

ETC=/etc/tanoops
APPS=/apps

env_name=${1:-}
case "$env_name" in
    test|staging|prod) ;;
    *) echo "Usage: setup-env.sh <test|staging|prod>" >&2; exit 2 ;;
esac
[ "$(id -u)" = 0 ] || { echo "setup-env.sh must run as root" >&2; exit 1; }
id deploy >/dev/null 2>&1 || { echo "No deploy account. Prepare the server first." >&2; exit 1; }

conf_value() { # <file> <key>
    local key value
    while IFS='=' read -r key value || [ -n "$key" ]; do
        if [ "$key" = "$2" ]; then
            printf '%s' "$value"
            return 0
        fi
    done < "$1"
}

for file in "$ETC/app.conf" "$ETC/$env_name.conf"; do
    [ -r "$file" ] || { echo "Missing $file" >&2; exit 2; }
done
app=$(conf_value "$ETC/app.conf" APP_NAME)
repo=$(conf_value "$ETC/app.conf" REPO)
branch=$(conf_value "$ETC/$env_name.conf" BRANCH)
re_app='^[a-z][a-z0-9-]{0,38}[a-z0-9]$'
re_repo='^[A-Za-z0-9-]+/[A-Za-z0-9._-]+$'
re_branch='^[A-Za-z0-9._][A-Za-z0-9._/-]*$'
[[ "$app" =~ $re_app ]] || { echo "Invalid APP_NAME: $app" >&2; exit 2; }
[[ "$repo" =~ $re_repo ]] || { echo "Invalid REPO: $repo" >&2; exit 2; }
[[ "$branch" =~ $re_branch ]] || { echo "Invalid BRANCH: $branch" >&2; exit 2; }

url="git@github.com:$repo.git"
dir="$APPS/$app/$env_name"
install -d -m 755 -o deploy -g deploy "$APPS/$app"

as_deploy() { (cd / && sudo -u deploy -H "$@"); }

if [ -d "$dir/.git" ]; then
    current=$(as_deploy git -C "$dir" remote get-url origin)
    if [ "$current" != "$url" ]; then
        echo "$dir is a checkout of $current, not $url. Move it away first." >&2
        exit 1
    fi
    echo "$dir is already set up"
    exit 0
fi
if [ -e "$dir" ] && [ -n "$(ls -A "$dir")" ]; then
    echo "$dir exists and is not empty. Move it away first." >&2
    exit 1
fi

echo "Cloning $repo ($branch) into $dir"
if ! as_deploy git clone --quiet --branch "$branch" "$url" "$dir"; then
    echo "Cloning failed. Check that the server's deploy key is added to $repo on GitHub" \
        "and that the branch $branch exists." >&2
    exit 1
fi
echo "Cloned $(as_deploy git -C "$dir" rev-parse --short HEAD)"
