#!/usr/bin/env bash
# One-time setup from the existing server administrator's session.
set -euo pipefail
umask 077
[[ $EUID -eq 0 && $# -eq 1 ]] || { echo 'Usage: sudo bash setup-ci-deploy.sh /path/to/deploy-public-key.pub'; exit 1; }
base=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
[[ -f /opt/qingzhou/app.jar && -f /etc/qingzhou/server.env ]] || { echo 'Existing Qingzhou installation required.'; exit 1; }
[[ -f "$base/update-server.sh" && -f "$base/ci-deploy-server.sh" ]] || { echo 'Upload all three setup scripts to the same directory.'; exit 1; }
public_key=$(< "$1")
[[ "$public_key" =~ ^ssh-ed25519[[:space:]][A-Za-z0-9+/=]+([[:space:]][^[:cntrl:]]*)?$ ]] || { echo 'Expected one Ed25519 public key.'; exit 1; }
ssh-keygen -lf "$1" >/dev/null
if ! id -u qingzhou-deploy >/dev/null 2>&1; then
  useradd --create-home --user-group --shell /bin/bash qingzhou-deploy
fi
[[ $(id -nG qingzhou-deploy) == qingzhou-deploy &&
   $(getent passwd qingzhou-deploy | cut -d: -f6) == /home/qingzhou-deploy ]] || {
  echo 'The existing deployment account has unexpected groups or home directory.'; exit 1;
}
install -d -o qingzhou-deploy -g qingzhou-deploy -m 0700 /home/qingzhou-deploy/.ssh /home/qingzhou-deploy/incoming
key_file=/home/qingzhou-deploy/.ssh/authorized_keys
key_line="restrict $public_key"
if [[ -e "$key_file" ]]; then
  grep -Fxq "$key_line" "$key_file" || { echo 'Existing deployment key differs; rotate it deliberately before proceeding.'; exit 1; }
else
  printf '%s\n' "$key_line" > "$key_file"
  chown qingzhou-deploy:qingzhou-deploy "$key_file"
  chmod 0600 "$key_file"
fi
install -d -o root -g root -m 0755 /usr/local/libexec
install -o root -g root -m 0755 "$base/update-server.sh" /usr/local/libexec/qingzhou-update-server
install -o root -g root -m 0755 "$base/ci-deploy-server.sh" /usr/local/sbin/qingzhou-ci-deploy
rule=$(mktemp)
trap 'rm -f -- "$rule"' EXIT
printf 'qingzhou-deploy ALL=(root) NOPASSWD: /usr/local/sbin/qingzhou-ci-deploy ""\n' > "$rule"
visudo -cf "$rule"
install -o root -g root -m 0440 "$rule" /etc/sudoers.d/qingzhou-ci-deploy
echo 'Dedicated CI deployment account configured.'
echo 'Record the trusted SSH host public key for GitHub known_hosts:'
cat /etc/ssh/ssh_host_ed25519_key.pub
