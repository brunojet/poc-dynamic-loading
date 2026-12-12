#!/usr/bin/env bash
# Gera o manifesto de UM jogo (ex.: doom.json) a partir dos bytes que ESTÃO na
# CDN. Cada artefato recebe url + sha256 + size; o app baixa só o que o hash
# disser que mudou. Rode depois de subir payload/dados novos e suba o manifesto.
#
#   ./tools/make-manifest.sh > doom.json
#   aws s3 cp doom.json s3://.../doom/doom.json --content-type application/json \
#       --profile PowerUserAccess-845281339908
#
# Metadados de carga (ajuste por jogo):
ENTRY="com.poc.dynload.DoomView"   # classe que implementa GamePayload
LIB="doomgeneric"                  # nome base da .so (lib<LIB>.so)
DATA="doom1.wad"                   # arquivo de dados (WAD/PAK/GRP)
FULL="payload.enc"                 # payload completo (glue + .so) p/ cdn*
GLUE="payload-glue.enc"            # payload só-glue p/ a variante embed
set -euo pipefail

BASE="https://cdn.brunojet.com.br/doom"
ARTIFACTS=("$FULL" "$GLUE" "$DATA")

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
  "schema": 2,
  "generated": "$(date -u +%Y-%m-%d)",
  "entry": "$ENTRY",
  "lib": "$LIB",
  "data": "$DATA",
  "payload": { "full": "$FULL", "glue": "$GLUE" },
  "artifacts": {$entries
  }
}
EOF
