#!/usr/bin/env bash
# Installs Docker (apt repo), nginx, certbot, ufw, fail2ban, security updates; creates the deploy user.
#
# Usage (as root): prepare-server.sh '<ssh public key line>'
# The key is added for root (server administration) and for deploy (the apps).
# Safe to run again: every step checks first.
# Exit codes: 0 done, 2 the server is not suitable (nothing changed), 1 a step failed.
set -euo pipefail
export LC_ALL=C DEBIAN_FRONTEND=noninteractive

say() { printf '==> %s\n' "$*"; }
die() { printf 'ERROR: %s\n' "$*" >&2; exit "${2:-1}"; }
have() { command -v "$1" >/dev/null 2>&1; }
apt_get() { apt-get -o DPkg::Lock::Timeout=600 -y -q "$@"; }

[ "$(id -u)" -eq 0 ] || die "Run as root" 2
[ $# -eq 1 ] || die "Usage: prepare-server.sh '<ssh public key>'" 2
key="$1"
[[ "$key" =~ ^ssh-ed25519\ [A-Za-z0-9+/]+=*\ [A-Za-z0-9._@-]+$ ]] || die "Not an ed25519 public key line" 2

# --- The blocking checks again (the app ran check-server.sh, but things change) ---
# shellcheck disable=SC1091
os_id=$(. /etc/os-release && echo "${ID:-}")
case "$os_id" in ubuntu|debian) ;; *) die "Unsupported OS: $os_id" 2 ;; esac
[ "$(cat /proc/1/comm 2>/dev/null)" = "systemd" ] || die "systemd is not running" 2
for d in /usr/local/cpanel /usr/local/psa /usr/local/directadmin /usr/local/CyberCP; do
    [ ! -d "$d" ] || die "A hosting panel is installed ($d)" 2
done
for port in 80 443; do
    owners=$(ss -H -ltnp "sport = :$port" 2>/dev/null | grep -o 'users:(("[^"]*"' | sed 's/users:(("//' | sort -u)
    if [ -n "$owners" ] && [ "$owners" != "nginx" ]; then
        die "Port $port is used by $(echo "$owners" | tr '\n' ' ')" 2
    fi
done

# --- Packages -------------------------------------------------------------------
say "Updating the package list"
apt_get update

say "Installing nginx, certbot, git, ufw, fail2ban, automatic updates"
apt_get install ca-certificates curl gnupg git nginx certbot python3-certbot-nginx \
    ufw fail2ban unattended-upgrades

if have docker && docker compose version >/dev/null 2>&1; then
    say "Docker is already installed"
else
    say "Installing Docker from Docker's apt repository"
    install -m 0755 -d /etc/apt/keyrings
    curl -fsSL "https://download.docker.com/linux/$os_id/gpg" -o /etc/apt/keyrings/docker.asc
    chmod a+r /etc/apt/keyrings/docker.asc
    # shellcheck disable=SC1091
    codename=$(. /etc/os-release && echo "${VERSION_CODENAME:-}")
    [ -n "$codename" ] || die "Cannot tell the release codename"
    echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/$os_id $codename stable" \
        > /etc/apt/sources.list.d/docker.list
    apt_get update
    apt_get install docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
fi
systemctl enable --now docker

# --- Accounts and keys ------------------------------------------------------------
if id deploy >/dev/null 2>&1; then
    say "User deploy exists"
else
    say "Creating user deploy"
    useradd --create-home --shell /bin/bash deploy
fi
usermod -aG docker deploy

add_key() { # <user> <home>
    local ssh_dir="$2/.ssh"
    install -d -m 700 -o "$1" -g "$1" "$ssh_dir"
    touch "$ssh_dir/authorized_keys"
    if ! grep -qxF "$key" "$ssh_dir/authorized_keys"; then
        printf '%s\n' "$key" >> "$ssh_dir/authorized_keys"
    fi
    chown "$1:$1" "$ssh_dir/authorized_keys"
    chmod 600 "$ssh_dir/authorized_keys"
}
say "Adding your key for root and deploy"
add_key root /root
add_key deploy /home/deploy

# --- TanoOps folders ------------------------------------------------------------------
say "Creating TanoOps folders"
install -d -m 755 -o root -g root /opt/tanoops /etc/tanoops
install -d -m 755 -o deploy -g deploy /apps /var/log/tanoops

# --- Firewall: SSH (on the port sshd really uses), HTTP, HTTPS ----------------------
say "Turning on the firewall (SSH, 80, 443)"
ssh_ports=$(sshd -T 2>/dev/null | awk '$1 == "port" {print $2}' | sort -u)
[ -n "$ssh_ports" ] || ssh_ports=22
for p in $ssh_ports; do
    ufw allow "$p/tcp" comment 'SSH' >/dev/null
done
ufw allow 80/tcp comment 'HTTP' >/dev/null
ufw allow 443/tcp comment 'HTTPS' >/dev/null
ufw --force enable >/dev/null
ufw status | sed 's/^/    /'

say "Turning on fail2ban"
systemctl enable --now fail2ban

say "Turning on automatic security updates"
cat > /etc/apt/apt.conf.d/20auto-upgrades <<'EOF'
APT::Periodic::Update-Package-Lists "1";
APT::Periodic::Unattended-Upgrade "1";
EOF

systemctl enable --now nginx

say "Server prepared"
