#!/usr/bin/env bash
# Installed as a root-owned, argument-free sudo command.
set -euo pipefail
umask 077
[[ $EUID -eq 0 && $# -eq 0 ]] || { echo 'Invalid deployment invocation.'; exit 1; }
incoming=/home/qingzhou-deploy/incoming
stage=$(mktemp -d /opt/qingzhou/ci-stage.XXXXXXXX)
trap 'rm -rf -- "$stage"' EXIT

# Read untrusted upload files as the deployment account, not as root.
# Limit package size and copy to a root-only directory before verification.
timeout 60s runuser -u qingzhou-deploy -- head -c 157286401 "$incoming/qingzhou.jar" > "$stage/qingzhou.jar"
timeout 10s runuser -u qingzhou-deploy -- head -c 256 "$incoming/qingzhou.jar.sha256" > "$stage/qingzhou.jar.sha256"
[[ $(stat -c %s "$stage/qingzhou.jar") -gt 0 && $(stat -c %s "$stage/qingzhou.jar") -le 157286400 ]] || {
  echo 'Invalid JAR size.'; exit 1;
}
[[ $(wc -c < "$stage/qingzhou.jar.sha256") -eq 79 && $(wc -l < "$stage/qingzhou.jar.sha256") -eq 1 ]] &&
  grep -Eq '^[a-f0-9]{64}  qingzhou\.jar$' "$stage/qingzhou.jar.sha256" || {
  echo 'Invalid checksum format.'; exit 1;
}
(
  cd "$stage"
  sha256sum -c qingzhou.jar.sha256
)
/usr/bin/bash /usr/local/libexec/qingzhou-update-server "$stage"
expected=$(cut -d ' ' -f 1 "$stage/qingzhou.jar.sha256")
actual=$(sha256sum /opt/qingzhou/app.jar | cut -d ' ' -f 1)
[[ "$actual" == "$expected" ]] || { echo 'Installed version checksum mismatch.'; exit 1; }
systemctl is-active --quiet qingzhou
curl --fail --silent --max-time 5 http://127.0.0.1:8080/actuator/health | grep -Eq '"status"[[:space:]]*:[[:space:]]*"UP"'
printf 'DEPLOYED_SHA256=%s\n' "$actual"
/usr/bin/bash /usr/local/libexec/qingzhou-update-public-demo
