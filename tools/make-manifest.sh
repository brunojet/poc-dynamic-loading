#!/usr/bin/env bash
# Gera o doom.json (manifesto da CDN) a partir dos bytes que ESTÃO na CDN.
# Cada artefato recebe url + sha256 + size; o app baixa só o que o hash disser
# que mudou. Rode depois de subir payload/WAD novos e suba o doom.json gerado.
#
#   ./tools/make-manifest.sh > doom.json
#   aws s3 cp doom.json s3://.../doom/doom.json --content-type application/json \
#       --profile PowerUserAccess-845281339908
set -euo pipefail

BASE="https://cdn.brunojet.com.br/doom"
ARTIFACTS=(payload.enc payload-glue.enc doom1.wad)

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

entries=""
for f in "${ARTIFACTS[@]}"; do
    curl -fsS -o "$tmp/$f" "$BASE/$f"
    sz=$(stat -c %s "$tmp/$f")
    sh=$(sha256sum "$tmp/$f" | cut -d' ' -f1)
    [ -n "$entries" ] && entries="$entries,"
    entries="$entries
    \"$f\": {
      \"url\": \"$BASE/$f\",
      \"sha256\": \"$sh\",
      \"size\": $sz
    }"
done

cat <<EOF
{
  "schema": 1,
  "generated": "$(date -u +%Y-%m-%d)",
  "artifacts": {$entries
  }
}
EOF
