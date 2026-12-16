#!/usr/bin/env bash
# Stores AquaScan's Google OAuth client ("Desktop app" type) for builds with
# Google Drive upload, the same way CloudDrop does. The file it writes,
# oauth-client.env at the repository root, is gitignored: the public
# repository never contains the client, but local builds of the cloud flavor
# pick it up.
#
#   ./scripts/set-oauth-client.sh ~/Downloads/client_secret_….json
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
out="$root/oauth-client.env"
[ $# -eq 1 ] || { sed -n '8s/^#  //p' "$0"; exit 2; }
umask 077
python3 - "$out" "$1" <<'PY'
import json, sys
out, path = sys.argv[1], sys.argv[2]
c = json.load(open(path)).get("installed")
if not c or not c.get("client_id") or not c.get("client_secret"):
    sys.exit(f"{path}: not a Google 'Desktop app' client JSON file")
with open(out, "w") as f:
    f.write(f"AQUASCAN_GOOGLE_CLIENT_ID={c['client_id']}\n")
    f.write(f"AQUASCAN_GOOGLE_CLIENT_SECRET={c['client_secret']}\n")
print(f"Saved Google client {c['client_id'].split('-')[0]}… (project {c.get('project_id')}) to {out}")
PY
