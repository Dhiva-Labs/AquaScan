#!/usr/bin/env bash
# Fails if a secret, a signing key or a photo is committed, now or anywhere in
# the history that is checked out. Prints file names only, never the secret.
#
#   ./scripts/check-secrets.sh
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
bad=0

names='(^|/)(client_secret[^/]*\.json|[^/]*\.env|[^/]*\.(jks|keystore|p12|pfx|pem|key)|(keystore|signing)\.properties|local\.properties|[^/]*\.(jpe?g|heic|heif|dng))$'
found=$(git log --all --name-only --format= | sort -u | grep -iE "$names" | grep -vx 'androidApp/debug.keystore' || true)
if [ -n "$found" ]; then
  echo "Files that must not be in the repository or its history:"
  echo "$found"
  bad=1
fi

# Google client secrets, API keys and tokens, GitHub tokens, private keys.
content='GOCSPX-[A-Za-z0-9_-]{10,}|AIza[0-9A-Za-z_-]{35}|ya29\.[A-Za-z0-9_-]{20,}|1//0[A-Za-z0-9_-]{20,}|[0-9]{8,}-[a-z0-9]{20,}\.apps\.googleusercontent\.com|gh[pousr]_[A-Za-z0-9]{36,}|github_pat_[A-Za-z0-9_]{40,}|AKIA[0-9A-Z]{16}|-----BEGIN [A-Z ]*PRIVATE KEY-----'
commits=$(git log --all --format=%h -G"$content" --extended-regexp -- . ':!scripts/check-secrets.sh' || true)
if [ -n "$commits" ]; then
  echo "Commits that add or remove something that looks like a secret:"
  for c in $commits; do git log -1 --format='%h %s' "$c"; done
  bad=1
fi

[ "$bad" = 0 ] && echo "No secrets or photos found."
exit "$bad"
