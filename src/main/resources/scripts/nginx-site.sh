#!/usr/bin/env bash
# Install an nginx site safely: nginx -t, restore the previous config on failure.
#
# Usage: nginx-site.sh <app>-<env>
#
# Installs /etc/tanoops/nginx/<app>-<env>.conf (uploaded by TanoOps) as
# /etc/nginx/sites-available/<app>-<env>.conf, enables it and reloads nginx, but only
# if nginx -t accepts the result. Otherwise the previous site (or none) is put back.
# Exit codes: 0 installed, 1 nginx refused it (previous config restored), 2 usage error.
set -euo pipefail

ETC=${TANOOPS_ETC:-/etc/tanoops}
NGINX_DIR=${TANOOPS_NGINX_DIR:-/etc/nginx}
NGINX=${TANOOPS_NGINX:-nginx}

re_name='^[a-z][a-z0-9-]{0,38}[a-z0-9]-(test|staging|prod)$'
if [ $# -ne 1 ] || ! [[ "$1" =~ $re_name ]]; then
    echo "Usage: nginx-site.sh <app>-<env>" >&2
    exit 2
fi
name=$1
if [ "$(id -u)" != 0 ] && [ -z "${TANOOPS_NGINX_DIR:-}" ]; then
    echo "nginx-site.sh must run as root" >&2
    exit 2
fi

staged="$ETC/nginx/$name.conf"
available="$NGINX_DIR/sites-available/$name.conf"
enabled="$NGINX_DIR/sites-enabled/$name.conf"
backup="$available.tanoops-previous"
upgrade_map="$NGINX_DIR/conf.d/tanoops-upgrade.conf"
[ -r "$staged" ] || { echo "Missing $staged" >&2; exit 2; }
mkdir -p "$NGINX_DIR/sites-available" "$NGINX_DIR/sites-enabled" "$NGINX_DIR/conf.d"

# WebSocket support for every TanoOps site (a variable name no other config uses).
made_map=0
if [ ! -e "$upgrade_map" ]; then
    cat > "$upgrade_map" <<'EOF'
# Managed by TanoOps: WebSocket upgrade header for TanoOps sites.
map $http_upgrade $tanoops_connection_upgrade {
    default upgrade;
    ''      close;
}
EOF
    made_map=1
fi

had_site=0
if [ -e "$available" ]; then
    cp -p "$available" "$backup"
    had_site=1
fi
had_link=0
if [ -e "$enabled" ] || [ -L "$enabled" ]; then
    had_link=1
fi

cp "$staged" "$available.tmp"
chmod 644 "$available.tmp"
mv -f "$available.tmp" "$available"
ln -sfn "$available" "$enabled"

restore() {
    if [ "$had_site" = 1 ]; then
        mv -f "$backup" "$available"
    else
        rm -f "$available"
    fi
    [ "$had_link" = 1 ] || rm -f "$enabled"
    [ "$made_map" = 0 ] || rm -f "$upgrade_map"
}

reload() {
    if command -v systemctl >/dev/null 2>&1 && systemctl is-active --quiet nginx; then
        systemctl reload nginx
    else
        "$NGINX" -s reload
    fi
}

if ! output=$("$NGINX" -t 2>&1); then
    printf '%s\n' "$output"
    restore
    echo "nginx refused the new configuration for $name; the previous configuration was restored."
    exit 1
fi
rm -f "$backup"
if ! reload; then
    echo "The configuration is valid but nginx did not reload. Check: systemctl status nginx"
    exit 1
fi
echo "nginx site $name installed and nginx reloaded"
