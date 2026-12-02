#!/usr/bin/env bash
# Root-owned, argument-free update from the verified production package.
set -euo pipefail
umask 077
[[ $EUID -eq 0 && $# -eq 0 ]] || { echo 'Run as root without arguments.'; exit 1; }
prod=/opt/qingzhou/app.jar
demo=/opt/qingzhou-public-demo/app.jar
service=qingzhou-public-demo
[[ -f "$prod" && -f "$demo" ]] || { echo 'Production and public demo must already be installed.'; exit 1; }
systemctl cat "$service" >/dev/null
exec 9>/run/lock/qingzhou-deploy.lock
flock -x -w 300 9
healthy() {
  for attempt in {1..60}; do
    if systemctl is-active --quiet "$service" && curl --fail --silent --max-time 2 http://127.0.0.1:8081/actuator/health | grep -Eq '"status"[[:space:]]*:[[:space:]]*"UP"'; then return 0; fi
    if systemctl is-failed --quiet "$service"; then return 1; fi
    sleep 2
  done
  return 1
}
expected=$(sha256sum "$prod" | cut -d ' ' -f 1)
if ! cmp -s "$prod" "$demo"; then
  install -d -o root -g root -m 0700 /opt/qingzhou-public-demo/releases
  previous=$(mktemp /opt/qingzhou-public-demo/releases/app.XXXXXXXX.jar)
  install -o root -g root -m 0600 "$demo" "$previous"
  next=$(mktemp /opt/qingzhou-public-demo/app.XXXXXXXX.jar)
  install -o root -g root -m 0644 "$prod" "$next"
  [[ $(sha256sum "$next" | cut -d ' ' -f 1) == "$expected" ]]
  systemctl stop "$service"
  mv -f -- "$next" "$demo"
  if ! systemctl start "$service" || ! healthy; then
    echo 'Demo update failed; restoring previous demo package.'
    systemctl stop "$service" || true
    install -o root -g root -m 0644 "$previous" "$demo"
    systemctl start "$service" || true
    healthy || true
    exit 1
  fi
else
  systemctl start "$service"
  healthy
fi
[[ $(sha256sum "$demo" | cut -d ' ' -f 1) == "$expected" ]]
printf 'DEMO_DEPLOYED_SHA256=%s\n' "$expected"
echo 'Public demo healthy; existing isolated service configuration preserved.'
