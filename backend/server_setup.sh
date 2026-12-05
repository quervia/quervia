#!/bin/sh
# One-time preparation of a fresh Debian or Ubuntu server for the stack; run as root.
set -eu

. /etc/os-release
case "$ID" in
  debian | ubuntu) ;;
  *) echo "Only Debian and Ubuntu are supported, found $ID" >&2; exit 1 ;;
esac

export DEBIAN_FRONTEND=noninteractive
apt-get update -q
apt-get install -y -q ca-certificates curl python3 rsync tmux ufw unattended-upgrades zstd

install -m 0755 -d /etc/apt/keyrings
curl -fsSL "https://download.docker.com/linux/$ID/gpg" -o /etc/apt/keyrings/docker.asc
chmod a+r /etc/apt/keyrings/docker.asc
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/$ID $VERSION_CODENAME stable" \
  > /etc/apt/sources.list.d/docker.list
apt-get update -q
apt-get install -y -q docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin

# Every service already sets logging none; this also covers containers started by hand, which could log request data.
mkdir -p /etc/docker
echo '{"log-driver": "none"}' > /etc/docker/daemon.json

printf 'APT::Periodic::Update-Package-Lists "1";\nAPT::Periodic::Unattended-Upgrade "1";\n' > /etc/apt/apt.conf.d/20auto-upgrades

# Docker publishes ports past ufw; the stack only publishes 80/443 publicly and 18750 on loopback.
ufw default deny incoming
ufw default allow outgoing
ssh_port=$(sshd -T 2> /dev/null | awk '$1 == "port" { print $2; exit }')
ufw allow "${ssh_port:-22}/tcp"
ufw allow 80/tcp
ufw allow 443/tcp
ufw allow 443/udp
ufw --force enable

# Only with a key in place, so the setup never locks the operator out; the hoster's console still takes the password.
if [ -s /root/.ssh/authorized_keys ]; then
  printf 'PasswordAuthentication no\nKbdInteractiveAuthentication no\nPermitRootLogin prohibit-password\n' > /etc/ssh/sshd_config.d/00-keys-only.conf
  sshd -t
fi

mkdir -p /opt/open-maps
if command -v systemctl > /dev/null && [ -d /run/systemd/system ]; then
  systemctl enable --now docker
  systemctl restart docker
  [ ! -f /etc/ssh/sshd_config.d/00-keys-only.conf ] || systemctl reload ssh
  # Hourly, every 15 minutes in the Saturday night and every 5 minutes in gtfs.de's usual Saturday window
  # (NIGHT_PUBLICATION_HOURS and PUBLICATION_HOURS in pipeline/update.py); a build only starts
  # for new timetables or the nightly OSM and search refresh.
  printf '[Unit]\nDescription=open-maps data release when new timetables appear\nAfter=docker.service\n\n[Service]\nType=oneshot\nWorkingDirectory=/opt/open-maps\nExecStart=/usr/bin/python3 backend/data_release.py update\n' \
    > /etc/systemd/system/open-maps-update.service
  printf '[Unit]\nDescription=Check for new open-maps timetables\n\n[Timer]\nOnCalendar=hourly\nOnCalendar=Sat *-*-* 00..07:00/15:00 UTC\nOnCalendar=Sat *-*-* 08..12:00/5:00 UTC\nRandomizedDelaySec=30s\n\n[Install]\nWantedBy=timers.target\n' \
    > /etc/systemd/system/open-maps-update.timer
  systemctl daemon-reload
fi
docker --version
docker compose version
