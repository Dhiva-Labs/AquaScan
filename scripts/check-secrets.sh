#!/usr/bin/env bash
# Fails if a secret, a signing key, a photo or a document is committed, now or
# anywhere in the history that is checked out. Prints file names only, never
# the secret.
#
#   ./scripts/check-secrets.sh
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
bad=0

# Names as they are (not "F\303\274hrerschein.jpg"), and also what a merge adds.
log=(git -c core.quotePath=false log --all -m --no-renames --format=)

# Binary files, whatever their name: photos and documents are. Look at a new
# one before you add it here.
binaries='androidApp/debug\.keystore
androidApp/src/main/assets/models/[A-Za-z0-9_.-]+\.onnx
androidApp/src/main/res/font/instrument_sans\.ttf
gradle/wrapper/gradle-wrapper\.jar'

names='(^|/)(client_secret[^/]*\.json|credentials[^/]*\.json|[^/]*\.env(\.[^/]*)?|[^/]*\.(jks|keystore|p12|pfx|pem|key|p8|der|bks|kdbx)|(keystore|signing)\.properties|local\.properties|[^/]*\.(jpe?g|heic|heif|dng|png|webp|avif|gif|bmp|tiff?|pdf|p[gpn]m))"?$'
found=$(
  {
    "${log[@]}" --numstat | grep -P '^-\t-\t' | cut -f3- || true
    "${log[@]}" --name-only | grep -iE "$names" || true
  } | sort -u | grep -vxE "$binaries" || true
)
if [ -n "$found" ]; then
  echo "Files that must not be in the repository or its history:"
  echo "$found"
  bad=1
fi

# Google client secrets, API keys and tokens, GitHub tokens, private keys.
content='GOCSPX-[A-Za-z0-9_-]{10,}|AIza[0-9A-Za-z_-]{35}|ya29\.[A-Za-z0-9_-]{20,}|1//0[A-Za-z0-9_-]{20,}|[0-9]{8,}-[a-z0-9]{20,}\.apps\.googleusercontent\.com|gh[pousr]_[A-Za-z0-9]{36,}|github_pat_[A-Za-z0-9_]{40,}|AKIA[0-9A-Z]{16}|-----BEGIN [A-Z ]*PRIVATE KEY'
commits=$(git log --all -m --text --format=%h -G"$content" --extended-regexp -- . ':!scripts/check-secrets.sh' | sort -u || true)
if [ -n "$commits" ]; then
  echo "Commits that add or remove something that looks like a secret:"
  for c in $commits; do git log -1 --format='%h %s' "$c"; done
  bad=1
fi

[ "$bad" = 0 ] && echo "No secrets, photos or documents found."
exit "$bad"
