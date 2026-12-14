# Android API ingress

Nginx accepts HTTPS on TCP port 18443 and streams requests to the API on `127.0.0.1:18444`. The router forwards this one TCP port. Android trusts the app’s public CA certificate and verifies the public IPv4 address against the server certificate.

## Install on the server

Copy this directory to the host. Run the installer as the account that will operate the service. Replace the example addresses and description URL with your own.

```sh
export SHAG_PUBLIC_IP=203.0.113.42
export SHAG_LAN_IP=192.168.1.20
export SHAG_ROUTER_DESCRIPTION=http://192.168.1.1:1900/gatedesc.xml
sh install.sh
systemctl --user status shag-ingress.service
systemctl --user list-timers 'shag-ingress*'
```

The installer uses two pinned Arch Linux x86-64 packages. It checks their SHA-256 digests and their signatures with the machine’s Arch keyring, then extracts Nginx and its OpenSSL libraries under `~/.local/lib/shag-ingress`. The user service manager on this host has lingering enabled and can start the proxy at boot.

The installer saves the three settings in `~/.config/shag-ingress/ingress.env` and reuses them on upgrades. To change the configuration, supply all three variables together. The lease helper checks the router’s WAN address, the outgoing LAN interface and the ownership of an existing mapping before writing it.

## TLS and uploads

The first installation creates a ten-year CA and a one-year server certificate. Both private keys are owned by the service account under `~/.local/share/shag-ingress/pki` with mode 0600. Back up this directory privately. Reinstalling uses the existing CA. The daily timer renews the server certificate within 30 days of expiry and reloads Nginx. Replacing the CA requires distributing its new public certificate to the app.

On the build computer, run the following from the project root. Replace the example IP and SSH alias. Copy only the public certificate.

```sh
mkdir -p app/src/online/res/raw
scp gpu-arch:.local/share/shag-ingress/pki/ca.pem app/src/online/res/raw/shag_ca.pem
echo https://203.0.113.42:18443 > shag-server.local
curl --cacert app/src/online/res/raw/shag_ca.pem "$(cat shag-server.local)/health"
```

The proxy accepts 1025 MiB per request, with room for the application’s 1 GiB video and multipart overhead. It streams request and response bodies. It disables proxy caching, sends `Cache-Control: no-store` and disables access logs.

## Router lease

The router grants a one-hour lease. The user timer requests renewal every 15 minutes. If the router or service restarts, a later run restores the mapping. Keep the server’s LAN address stable. If the public IP changes, update the client endpoint and rerun the installer for the new IP to issue a matching certificate signed by the same CA.

To remove this deployment’s public route, stop its timers and proxy, then remove its tagged mapping:

```sh
systemctl --user disable --now shag-ingress-map.timer shag-ingress-tls.timer shag-ingress.service
set -a
. "$HOME/.config/shag-ingress/ingress.env"
set +a
python3 "$HOME/.local/lib/shag-ingress/port_mapping.py" --remove
```
