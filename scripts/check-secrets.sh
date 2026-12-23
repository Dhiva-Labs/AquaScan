#!/usr/bin/env bash
# Fails if a secret, a signing key, a photo or a document is staged for the
# next commit, or was ever committed on this branch. Prints file names only,
# never the secret. CI runs it for every branch.
#
#   ./scripts/check-secrets.sh
#
# To run it before every commit, when it can still keep a file private, copy it
# (a link would do nothing on a branch without this script):
#
#   cp scripts/check-secrets.sh "$(git rev-parse --git-path hooks)/pre-commit"
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
bad=0
if [ "$(git rev-parse --is-shallow-repository)" = true ]; then
  echo "This clone has only part of the history. Run: git fetch --unshallow"
  exit 1
fi

# Binary files, whatever their name: photos and documents are. Look at a new
# one before you add it here.
allowed='androidApp/debug\.keystore
androidApp/src/main/assets/models/[A-Za-z0-9_.-]+\.onnx
androidApp/src/main/res/font/instrument_sans\.ttf
gradle/wrapper/gradle-wrapper\.jar'

names='(^|/)(client_secret[^/]*\.json|credentials[^/]*\.json|[^/]*\.env(\.[^/]*)?|[^/]*\.(jks|keystore|p12|pfx|pem|key|p8|der|bks|kdbx)(\.[^/]*)?|(keystore|signing)\.properties|local\.properties|[^/]*\.(jpe?g|heic|heif|dng|png|webp|avif|gif|bmp|tiff?|pdf|p[gpn]m|docx|ipynb))"?$'

# Google client secrets, API keys and tokens, GitHub tokens, private keys, and
# photos, PDFs, keys or keystores as base64 text.
content='GOCSPX-[A-Za-z0-9_-]{10,}|AIza[0-9A-Za-z_-]{35}|ya29\.[A-Za-z0-9_-]{20,}|1//0[A-Za-z0-9_-]{20,}|[0-9]{8,}-[a-z0-9]{20,}\.apps\.googleusercontent\.com|gh[pousr]_[A-Za-z0-9]{36,}|github_pat_[A-Za-z0-9_]{40,}|AKIA[0-9A-Z]{16}|-----BEGIN [A-Z ]*PRIVATE KEY|(/9j/|iVBORw0KGgo|JVBERi0|/u3[+]7Q|MII[A-Za-z0-9+/])[A-Za-z0-9+/]{60,}'
# Commits that match but were looked at and hold no secret, one full id a line.
reviewed='none'
here=(-- . ':!scripts/check-secrets.sh')

# Everything git says is collected before it is searched, so that a git that
# fails stops the script. Names come as they are (not "F\303\274hrerschein.jpg"),
# and -m also shows what a merge adds.
git=(git -c core.quotePath=false)
# A branch without commits has nothing to look at yet.
history=(HEAD)
git rev-parse -q --verify HEAD >/dev/null || history=(--all --max-count=0)
all=$(
  "${git[@]}" log "${history[@]}" -m --no-renames --format= --numstat &&
  "${git[@]}" diff --cached --no-renames --numstat
)
# In numstat, binary files have "-" instead of a number of lines.
found=$(
  {
    awk -F'\t' '$1 == "-" && $2 == "-"' <<<"$all"
    awk -F'\t' 'NF >= 3' <<<"$all" | grep -iE "$names" || true
  } | cut -f3- | sort -u | grep -vxE "$allowed" || true
)
if [ -n "$found" ]; then
  echo "Files that must not be in the repository or its history:"
  echo "$found"
  bad=1
fi

commits=$("${git[@]}" log "${history[@]}" -m --text --format=%H -G"$content" --extended-regexp "${here[@]}")
commits=$(sort -u <<<"$commits" | grep -vxF "$reviewed" | grep . || true)
if [ -n "$commits" ]; then
  echo "Commits that add or remove something that looks like a secret:"
  for c in $commits; do git log -1 --format='%h %s' "$c"; done
  bad=1
fi
staged=$("${git[@]}" diff --cached --text --name-only -G"$content" "${here[@]}")
if [ -n "$staged" ]; then
  echo "Files about to be committed with something that looks like a secret:"
  echo "$staged"
  bad=1
fi

if [ "$bad" = 0 ]; then
  echo "No secrets, photos or documents found."
else
  cat <<'END'

- To take a file out of the last commit, if it was never pushed:
  git reset --soft HEAD~1, git restore --staged FILE, and commit again.
  For an older commit, do the same in git rebase -i, where that commit is marked "edit".
- If you looked at it and it is harmless, commit with --no-verify and add the file or
  the commit to the lists in scripts/check-secrets.sh.
END
fi
exit "$bad"
