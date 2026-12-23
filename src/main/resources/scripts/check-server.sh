#!/usr/bin/env bash
# Read-only check: OS, sudo, Docker, nginx, certbot, panels, ports, memory, disk.
#
# Changes nothing. Prints one line per finding:
#   CHECK <ok|install|warn|fail> <id> <message>
#   ok      ready
#   install missing; prepare-server.sh will install it
#   warn    worth knowing, does not block
#   fail    must be fixed before TanoOps can use this server
# Other output is informational. Exit code is 0 even when items fail; the app decides.
set -uo pipefail
export LC_ALL=C

report() { printf 'CHECK %s %s %s\n' "$1" "$2" "$3"; }
have() { command -v "$1" >/dev/null 2>&1; }

# --- Operating system ---------------------------------------------------------
os_id="unknown"; os_version=""; os_name="unknown"
if [ -r /etc/os-release ]; then
    # shellcheck disable=SC1091
    os_id=$(. /etc/os-release && echo "${ID:-unknown}")
    os_version=$(. /etc/os-release && echo "${VERSION_ID:-}")
    os_name=$(. /etc/os-release && echo "${PRETTY_NAME:-$os_id}")
fi
case "$os_id:$os_version" in
    ubuntu:22.04|ubuntu:24.04) report ok os "$os_name" ;;
    ubuntu:*)                  report warn os "$os_name (TanoOps is tested on Ubuntu 22.04 and 24.04)" ;;
    debian:*)                  report warn os "$os_name (works, but TanoOps is tested on Ubuntu)" ;;
    *)                         report fail os "$os_name: TanoOps needs Ubuntu (or Debian)" ;;
esac

if [ "$(cat /proc/1/comm 2>/dev/null)" = "systemd" ]; then
    report ok systemd "systemd is running"
else
    report fail systemd "systemd is not running; TanoOps needs it for its watcher service"
fi

# --- Administrator rights -----------------------------------------------------
if [ "$(id -u)" -eq 0 ]; then
    report ok sudo "Running with administrator rights"
elif have sudo && sudo -n true 2>/dev/null; then
    report ok sudo "$(id -un) can use sudo without a password"
else
    report fail sudo "$(id -un) cannot use sudo without a password; log in as root"
fi

# --- Control panels (they own nginx/Apache and fight over config) ---------------
panel=""
[ -d /usr/local/cpanel ] && panel="cPanel"
[ -d /usr/local/psa ] && panel="Plesk"
[ -d /usr/local/directadmin ] && panel="DirectAdmin"
[ -d /usr/local/CyberCP ] && panel="CyberPanel"
if [ -n "$panel" ]; then
    report fail panel "$panel is installed; TanoOps needs a server without a hosting panel"
else
    report ok panel "No hosting panel"
fi

# --- Software -----------------------------------------------------------------
if have docker; then
    report ok docker "$(docker --version 2>/dev/null | head -n1)"
    if docker compose version >/dev/null 2>&1; then
        report ok compose "$(docker compose version 2>/dev/null | head -n1)"
    else
        report install compose "Docker Compose plugin"
    fi
else
    report install docker "Docker (from Docker's apt repository)"
    report install compose "Docker Compose plugin"
fi

if have nginx; then
    report ok nginx "$(nginx -v 2>&1 | head -n1)"
else
    report install nginx "nginx"
fi

if have certbot; then
    report ok certbot "$(certbot --version 2>&1 | head -n1)"
else
    report install certbot "certbot (HTTPS certificates)"
fi

if have git; then report ok git "$(git --version)"; else report install git "git"; fi
if have ufw; then report ok ufw "ufw firewall"; else report install ufw "ufw firewall"; fi
if have fail2ban-client; then report ok fail2ban "fail2ban"; else report install fail2ban "fail2ban"; fi
if [ -f /etc/apt/apt.conf.d/20auto-upgrades ] && grep -q 'Unattended-Upgrade "1"' /etc/apt/apt.conf.d/20auto-upgrades; then
    report ok updates "Automatic security updates are on"
else
    report install updates "Automatic security updates"
fi

if id deploy >/dev/null 2>&1; then
    report ok deploy-user "User deploy exists"
else
    report install deploy-user "User deploy (runs the apps)"
fi

if [ -d /opt/tanoops ]; then
    report ok tanoops "TanoOps has prepared this server before"
fi

# --- Ports 80 and 443 -----------------------------------------------------------
if have ss; then
    for port in 80 443; do
        # Programs listening on the port, e.g. users:(("nginx",pid=1,fd=6)) -> nginx
        owners=$(ss -H -ltnp "sport = :$port" 2>/dev/null \
            | grep -o 'users:(("[^"]*"' | sed 's/users:(("//' | sort -u | tr '\n' ' ' | sed 's/ $//')
        listening=$(ss -H -ltn "sport = :$port" 2>/dev/null | wc -l | tr -d ' ')
        if [ "$listening" = "0" ]; then
            report ok "port-$port" "Port $port is free"
        elif [ -z "$owners" ]; then
            report warn "port-$port" "Port $port is in use by an unknown program"
        elif [ "$owners" = "nginx" ]; then
            report ok "port-$port" "Port $port is used by nginx"
        else
            report fail "port-$port" "Port $port is used by $owners; stop it so nginx can serve the sites"
        fi
    done
else
    report warn ports "Cannot check ports 80/443 (ss is missing)"
fi

# --- Memory and disk ------------------------------------------------------------
mem_mb=$(awk '/^MemTotal:/ {print int($2 / 1024)}' /proc/meminfo 2>/dev/null || echo 0)
swap_mb=$(awk '/^SwapTotal:/ {print int($2 / 1024)}' /proc/meminfo 2>/dev/null || echo 0)
if [ "$mem_mb" -lt 900 ]; then
    report fail memory "${mem_mb} MB memory; at least 1 GB is needed"
elif [ "$mem_mb" -lt 1900 ]; then
    report warn memory "${mem_mb} MB memory; three environments fit better in 2 GB or more"
else
    report ok memory "${mem_mb} MB memory"
fi
if [ "$swap_mb" -eq 0 ]; then
    report warn swap "No swap; builds may run out of memory"
else
    report ok swap "${swap_mb} MB swap"
fi

disk_gb=$(df -Pk / 2>/dev/null | awk 'NR == 2 {print int($4 / 1048576)}')
disk_gb=${disk_gb:-0}
if [ "$disk_gb" -lt 5 ]; then
    report fail disk "${disk_gb} GB free on /; at least 5 GB is needed"
elif [ "$disk_gb" -lt 15 ]; then
    report warn disk "${disk_gb} GB free on /; Docker images grow, 15 GB or more is better"
else
    report ok disk "${disk_gb} GB free on /"
fi

exit 0
