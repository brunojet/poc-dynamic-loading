#!/usr/bin/env bash
# Redeploy rápido do Duke: (re)empacota o payload, regenera o manifesto com os
# hashes novos e sobe payload + manifesto na CDN + invalida o CloudFront.
# A GRP não muda, então não é re-enviada. Rode da raiz do repo.
#
#   AWS_PROFILE=PowerUserAccess-845281339908 bash tools/deploy-duke.sh
set -euo pipefail

export AWS_PROFILE="${AWS_PROFILE:-PowerUserAccess-845281339908}"
B="laranjinha-store-mfe-poc-845281339908"
DIST="E2S3NWXGKHOKND"
GRP="${DUKE_GRP:-/c/Users/bruno/AppData/Local/Temp/claude/s/321164826234/scratchpad/grp/DUKE3D.GRP}"

echo "== empacotando payload =="
bash tools/build-duke-payload.sh >/dev/null
OUT=out-duke

pe=$(sha256sum "$OUT/duke-payload.enc" | cut -d' ' -f1);      pes=$(stat -c %s "$OUT/duke-payload.enc")
ge=$(sha256sum "$OUT/duke-payload-glue.enc" | cut -d' ' -f1); ges=$(stat -c %s "$OUT/duke-payload-glue.enc")
gr=$(sha256sum "$GRP" | cut -d' ' -f1);                       grs=$(stat -c %s "$GRP")

echo "== gerando manifesto =="
cat > tools/duke_nukem-3d.json <<EOF
{
  "schema": 2,
  "generated": "$(date -u +%Y-%m-%d)",
  "entry": "com.poc.dynload.DukeView",
  "lib": "duke3d",
  "data": "DUKE3D.GRP",
  "payload": { "full": "duke-payload.enc", "glue": "duke-payload-glue.enc" },
  "artifacts": {
    "duke-payload.enc": { "url": "https://cdn.brunojet.com.br/duke/duke-payload.enc", "sha256": "$pe", "size": $pes },
    "duke-payload-glue.enc": { "url": "https://cdn.brunojet.com.br/duke/duke-payload-glue.enc", "sha256": "$ge", "size": $ges },
    "DUKE3D.GRP": { "url": "https://cdn.brunojet.com.br/duke/DUKE3D.GRP", "sha256": "$gr", "size": $grs }
  }
}
EOF

echo "== upload =="
aws s3 cp "$OUT/duke-payload.enc"      "s3://$B/duke/duke-payload.enc"      --content-type application/octet-stream >/dev/null
aws s3 cp "$OUT/duke-payload-glue.enc" "s3://$B/duke/duke-payload-glue.enc" --content-type application/octet-stream >/dev/null
aws s3 cp tools/duke_nukem-3d.json     "s3://$B/doom/duke_nukem-3d.json"    --content-type application/json >/dev/null

echo "== invalidando CloudFront =="
MSYS_NO_PATHCONV=1 aws cloudfront create-invalidation --distribution-id "$DIST" \
  --paths "/doom/duke_nukem-3d.json" "/duke/duke-payload.enc" "/duke/duke-payload-glue.enc" >/dev/null
echo "OK (payload.enc sha=$pe)"
