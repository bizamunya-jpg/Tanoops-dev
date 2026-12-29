#!/usr/bin/env bash
# Give the deploy account a read-only GitHub key; print its public half.
#
# Usage: deploy-key.sh      (as root, after prepare-server.sh)
#
# Creates ~deploy/.ssh/tanoops_deploy (ed25519) once, points git@github.com at it and
# pins GitHub's host key. Prints "DEPLOY_KEY <public key line>" for TanoOps, which adds
# it to the repository as a read-only deploy key. Safe to run again.
set -euo pipefail

# GitHub's published ed25519 host key (SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU).
GITHUB_HOST_KEY='github.com ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl'

[ "$(id -u)" = 0 ] || { echo "deploy-key.sh must run as root" >&2; exit 1; }
id deploy >/dev/null 2>&1 || { echo "No deploy account. Prepare the server first." >&2; exit 1; }

home=$(getent passwd deploy | cut -d: -f6)
ssh_dir="$home/.ssh"
key="$ssh_dir/tanoops_deploy"
install -d -m 700 -o deploy -g deploy "$ssh_dir"

if [ ! -f "$key" ]; then
    echo "Creating the server's read-only GitHub key"
    (cd / && sudo -u deploy -H ssh-keygen -q -t ed25519 -N '' -C "tanoops-deploy@$(hostname -s)" -f "$key")
fi

config="$ssh_dir/config"
if ! grep -qs '^# TanoOps deploy key' "$config"; then
    {
        echo "# TanoOps deploy key (read-only access to the app's repository)"
        echo "Host github.com"
        echo "    IdentityFile ~/.ssh/tanoops_deploy"
        echo "    IdentitiesOnly yes"
        echo "    StrictHostKeyChecking yes"
        echo
    } >> "$config"
fi

known="$ssh_dir/known_hosts"
grep -qxF "$GITHUB_HOST_KEY" "$known" 2>/dev/null || echo "$GITHUB_HOST_KEY" >> "$known"

chown deploy:deploy "$config" "$known"
chmod 600 "$config" "$known"

echo "DEPLOY_KEY $(cut -d' ' -f1-3 "$key.pub")"
