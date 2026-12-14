#!/bin/sh
set -eu
umask 077
src=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
app="$HOME/.local/lib/shag-ingress"
cfg="$HOME/.config/shag-ingress"
pki="$HOME/.local/share/shag-ingress/pki"
units="$HOME/.config/systemd/user"
mkdir -p "$app/lib" "$cfg" "$units"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

# Both Arch packages are installed privately. The host can keep its own OpenSSL ABI.
fetch_package() {
    archive=$1
    name=${archive##*/}
    for extension in "" ".sig"; do
        curl --proto '=https' --proto-redir '=https' -fsSL --retry 2 \
            "https://archive.archlinux.org/packages/$archive$extension" -o "$tmp/$name$extension"
    done
    printf '%s  %s\n' "$2" "$tmp/$name" | sha256sum -c -
    pacman-key --verify "$tmp/$name.sig" "$tmp/$name"
}
nginx_pkg=nginx-1.30.9-1-x86_64.pkg.tar.zst
ssl_pkg=openssl-4.1.1-1-x86_64.pkg.tar.zst
fetch_package "n/nginx/$nginx_pkg" 818384cd9054d0dfd66e24f95eae33dee443a955eedaf44714751b65cf44b9c5
fetch_package "o/openssl/$ssl_pkg" bcacca8db9a301e33791efa8405daddec9de78c3b046b9633d5d1516b1aa0dd1
for library in libcrypto.so.4 libssl.so.4; do
    bsdtar -xOf "$tmp/$ssl_pkg" "usr/lib/$library" > "$tmp/$library"
    install -m 0600 "$tmp/$library" "$app/lib/$library.new"
    mv "$app/lib/$library.new" "$app/lib/$library"
done
bsdtar -xOf "$tmp/$nginx_pkg" usr/bin/nginx > "$tmp/nginx"
install -m 0700 "$tmp/nginx" "$app/nginx.new"
mv "$app/nginx.new" "$app/nginx"
LD_LIBRARY_PATH="$app/lib" "$app/nginx" -v
install -m 0600 "$src/port_mapping.py" "$src/renew-tls.sh" "$app/"
# Reuse this host's settings on upgrades. Provision a new host with all three variables.
if [ -n "${SHAG_PUBLIC_IP:-}${SHAG_LAN_IP:-}${SHAG_ROUTER_DESCRIPTION:-}" ] || [ ! -s "$cfg/ingress.env" ]; then
    : "${SHAG_PUBLIC_IP:?Set the public IPv4 address}"
    : "${SHAG_LAN_IP:?Set the server LAN IPv4 address}"
    : "${SHAG_ROUTER_DESCRIPTION:?Set the router UPnP description URL}"
    export SHAG_PUBLIC_IP SHAG_LAN_IP SHAG_ROUTER_DESCRIPTION
    /usr/bin/python3 - "$cfg/ingress.env" <<'PYCONFIG'
import ipaddress
import os
from pathlib import Path
import shlex
import sys
from urllib.parse import urlparse
values = {key: os.environ[key] for key in ("SHAG_PUBLIC_IP", "SHAG_LAN_IP", "SHAG_ROUTER_DESCRIPTION")}
for key in ("SHAG_PUBLIC_IP", "SHAG_LAN_IP"):
    ipaddress.IPv4Address(values[key])
router = urlparse(values["SHAG_ROUTER_DESCRIPTION"])
if router.scheme not in ("http", "https") or not router.hostname:
    raise SystemExit("Invalid router description URL")
Path(sys.argv[1]).write_text("".join(f"{key}={shlex.quote(value)}\n" for key, value in values.items()))
PYCONFIG
fi
set -a
. "$cfg/ingress.env"
set +a
/usr/bin/python3 - "$src/nginx.conf.in" "$cfg/nginx.conf" "$pki" <<'PY'
import ipaddress
import os
from pathlib import Path
import sys
source, target, pki = sys.argv[1:]
config = Path(source).read_text()
for key in ("PUBLIC_IP", "LAN_IP"):
    value = str(ipaddress.IPv4Address(os.environ["SHAG_" + key]))
    config = config.replace("@" + key + "@", value)
Path(target).write_text(config.replace("@PKI@", pki))
PY
/bin/sh "$app/renew-tls.sh"
install -m 0600 "$src"/shag-ingress*.service "$src"/shag-ingress*.timer "$units/"
systemctl --user daemon-reload
systemctl --user enable shag-ingress.service shag-ingress-map.timer shag-ingress-tls.timer
systemctl --user restart shag-ingress.service
systemctl --user start shag-ingress-map.service shag-ingress-map.timer shag-ingress-tls.timer
