#!/usr/bin/env bash
set -euo pipefail
[[ $EUID == 0 ]] || { echo 'Run with sudo.'; exit 1; }
[[ $# == 2 ]] || { echo 'Usage: sudo bash install-public-demo.sh /home/admin/qingzhou.jar /home/admin/qingzhou.jar.sha256'; exit 1; }
jar=$(realpath -- "$1")
checksum=$(realpath -- "$2")
[[ -f "$jar" && -f "$checksum" ]] || { echo 'Missing release files.'; exit 1; }
expected=$(awk 'NR==1{print $1}' "$checksum")
[[ "$expected" =~ ^[a-fA-F0-9]{64}$ && "$(sha256sum "$jar" | cut -d' ' -f1)" == "$expected" ]] || { echo 'Release checksum mismatch.'; exit 1; }
install -d -m 755 /opt/qingzhou-public-demo
install -m 644 "$jar" /opt/qingzhou-public-demo/app.jar
cat >/etc/systemd/system/qingzhou-public-demo.service <<'UNIT'
[Unit]
Description=Qingzhou isolated public demonstration
After=network.target
StartLimitIntervalSec=0
[Service]
Type=simple
DynamicUser=yes
StateDirectory=qingzhou-public-demo
WorkingDirectory=/var/lib/qingzhou-public-demo
ExecStart=/usr/bin/java -Xms64m -Xmx160m -XX:MaxMetaspaceSize=112m -XX:ReservedCodeCacheSize=24m -XX:+UseSerialGC -jar /opt/qingzhou-public-demo/app.jar --spring.profiles.active=public-demo
Environment=DEMO_PORT=8081
Environment=DEMO_COOKIE_SECURE=true
Restart=always
RestartSec=5s
RuntimeMaxSec=30min
MemoryMax=384M
TasksMax=64
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
IPAddressDeny=any
IPAddressAllow=localhost
[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable --now qingzhou-public-demo.service
systemctl restart qingzhou-public-demo.service
for attempt in $(seq 1 60); do
  if curl --fail --silent http://127.0.0.1:8081/actuator/health | grep -q '"UP"'; then
    echo 'Isolated demo ready on localhost:8081. Configure a separate HTTPS virtual host; do not expose this port.'
    exit 0
  fi
  sleep 2
done
echo 'Demo health check failed. See journalctl -u qingzhou-public-demo.'
exit 1
