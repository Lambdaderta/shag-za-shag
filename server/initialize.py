"""Provision an empty server data directory. Only the owner hash leaves this computer."""
import argparse
import hashlib
import os
from pathlib import Path
import secrets
import subprocess

parser = argparse.ArgumentParser()
parser.add_argument("mode", choices=("stage", "live"))
parser.add_argument("output", type=Path)
parser.add_argument("--host", default="gpu-arch")
args = parser.parse_args()
code = secrets.token_urlsafe(32)
digest = hashlib.sha256(code.encode()).hexdigest()
with os.fdopen(os.open(args.output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w") as out:
    out.write(code + "\n")
subprocess.run(["ssh", args.host, f"""set -eu
    umask 077
    mkdir -p ~/.local/share/shag
    cd ~/.local/share/shag
    mkdir {args.mode}
    cd {args.mode}
    openssl rand 32 > key
    cat > owner.sha256
"""], input=digest.encode(), check=True)
print("Created an empty journal. Keep the local owner code private.")
