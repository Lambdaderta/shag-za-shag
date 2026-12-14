#!/bin/sh
# Run after ./gradlew :server:installDist. The home directory must belong to the SSH user.
set -eu
cd "$(dirname "$0")"
host=${1:-gpu-arch}
mode=${2:-live}
case $mode in live|stage) ;; *) exit 2;; esac
ssh "$host" 'umask 077; mkdir -p ~/.local/lib/shag ~/.local/share/shag ~/.config/systemd/user'
rsync -az build/install/shag/ "$host":.local/lib/shag/
sed "s|/shag/live|/shag/$mode|" shag.service |
    ssh "$host" "set -eu; umask 077
    data=~/.local/share/shag/$mode
    test -s \"\$data/owner.sha256\" && test -s \"\$data/key\" || exit 2
    cat > ~/.config/systemd/user/shag.service
    systemctl --user daemon-reload
    systemctl --user enable shag.service
    systemctl --user restart shag.service
    sleep 2
    curl -fsS http://127.0.0.1:18444/health"
