#!/bin/sh
set -eu
umask 077

address=${SHAG_PUBLIC_IP:?Set SHAG_PUBLIC_IP to the public IPv4 address}
pki="$HOME/.local/share/shag-ingress/pki"
mkdir -p "$pki"
chmod 700 "$pki"
exec 9>"$pki/renew.lock"
flock -x 9
work=$(mktemp -d "$pki/.issue.XXXXXX")
trap 'rm -rf "$work"' EXIT

if [ ! -e "$pki/ca.pem" ] && [ ! -e "$pki/ca.key" ]; then
    openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -noenc -days 3650 \
        -subj "/CN=Shag za shagom app root" \
        -addext "basicConstraints=critical,CA:TRUE,pathlen:0" \
        -addext "keyUsage=critical,keyCertSign,cRLSign" \
        -keyout "$work/ca.key" -out "$work/ca.pem"
    mv "$work/ca.key" "$pki/ca.key"
    mv "$work/ca.pem" "$pki/ca.pem"
fi
test -s "$pki/ca.key" && test -s "$pki/ca.pem" || {
    echo "The existing CA is incomplete. Restore its matching key and certificate." >&2
    exit 1
}
if [ -s "$pki/server.key" ] && [ -s "$pki/server.pem" ] &&
    openssl x509 -in "$pki/server.pem" -checkend 2592000 -noout >/dev/null &&
    openssl verify -CAfile "$pki/ca.pem" -purpose sslserver -verify_ip "$address" "$pki/server.pem" >/dev/null; then
    exit 0
fi
openssl req -new -newkey ec -pkeyopt ec_paramgen_curve:P-256 -noenc \
    -subj "/CN=$address" -keyout "$work/server.key" -out "$work/server.csr"
cat > "$work/extensions" <<EOF
basicConstraints=critical,CA:FALSE
keyUsage=critical,digitalSignature
extendedKeyUsage=serverAuth
subjectAltName=IP:$address
EOF
openssl x509 -req -in "$work/server.csr" -CA "$pki/ca.pem" -CAkey "$pki/ca.key" \
    -set_serial "0x$(openssl rand -hex 16)" -days 365 -sha256 \
    -extfile "$work/extensions" -out "$work/server.pem"
openssl verify -CAfile "$pki/ca.pem" -purpose sslserver -verify_ip "$address" "$work/server.pem"
mv "$work/server.key" "$pki/server.key"
mv "$work/server.pem" "$pki/server.pem"
if systemctl --user is-active --quiet shag-ingress.service; then
    systemctl --user reload shag-ingress.service
fi
