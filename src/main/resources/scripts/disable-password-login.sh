#!/usr/bin/env bash
# Keys only: run after key login is confirmed.
#
# Turns off SSH password login and allows root only with a key. The settings go in
# /etc/ssh/sshd_config.d/10-tanoops.conf: sshd uses the first value it reads, and
# files there are read in name order, so this wins over e.g. 50-cloud-init.conf.
# If sshd rejects the new configuration, it is removed again and sshd is not reloaded.
set -euo pipefail
export LC_ALL=C

say() { printf '==> %s\n' "$*"; }
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

[ "$(id -u)" -eq 0 ] || die "Run as root"

conf_dir=/etc/ssh/sshd_config.d
conf=$conf_dir/10-tanoops.conf
grep -Eqi '^[[:space:]]*Include[[:space:]]+/etc/ssh/sshd_config\.d/' /etc/ssh/sshd_config \
    || die "/etc/ssh/sshd_config does not include $conf_dir; change it by hand"

# Someone must be able to log in with a key before passwords are turned off.
for f in /root/.ssh/authorized_keys /home/deploy/.ssh/authorized_keys; do
    [ -s "$f" ] || die "$f is empty; refusing to turn off password login"
done

backup=""
if [ -f "$conf" ]; then
    backup=$(mktemp)
    cp -p "$conf" "$backup"
fi

say "Writing $conf"
install -d -m 755 "$conf_dir"
cat > "$conf" <<'EOF'
# Written by TanoOps: log in with keys only.
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin prohibit-password
EOF
chmod 644 "$conf"

if ! sshd -t; then
    if [ -n "$backup" ]; then mv "$backup" "$conf"; else rm -f "$conf"; fi
    die "sshd rejected the new settings; nothing was changed"
fi
[ -z "$backup" ] || rm -f "$backup"

say "Reloading sshd (open sessions stay connected)"
systemctl reload ssh 2>/dev/null || systemctl reload sshd

effective=$(sshd -T 2>/dev/null | awk '$1 == "passwordauthentication" {print $2}')
[ "$effective" = "no" ] || die "Password login is still on (sshd reports: ${effective:-unknown})"
say "Password login is off"
