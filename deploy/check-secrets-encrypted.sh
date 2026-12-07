#!/bin/sh
# Fails if a committed *.enc.yaml file is not fully SOPS-encrypted (ADR-0015):
# it must carry a top-level "sops:" block, and every value under data or
# stringData must be an ENC[...] value. Runs in CI and works as a pre-push check.
set -u

status=0
files=$(git ls-files -- '*.enc.yaml')

for f in $files; do
  if ! grep -q '^sops:' "$f"; then
    echo "NOT ENCRYPTED: $f has no sops block"
    status=1
    continue
  fi
  if ! awk -v file="$f" '
    /^(data|stringData):/ { inside = 1; next }
    /^[^[:space:]]/       { inside = 0 }
    inside && /:/ && $0 !~ /ENC\[/ { print "PLAINTEXT VALUE: " file ": " $1; bad = 1 }
    END { exit bad }
  ' "$f"; then
    status=1
  fi
done

if [ "$status" -eq 0 ]; then
  echo "All $(echo "$files" | grep -c .) *.enc.yaml file(s) are SOPS-encrypted"
fi
exit "$status"
