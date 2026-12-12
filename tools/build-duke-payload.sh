#!/usr/bin/env bash
# Monta os payloads do Duke Nukem 3D p/ a CDN:
#   duke-payload.enc       = glue.jar + libduke3d-<abi>.so   (variantes cdn*)
#   duke-payload-glue.enc  = glue.jar                        (variante embed)
#
# Pre-requisitos:
#   - app buildado uma vez (GamePayload.class existe)
#   - libduke3d-<abi>.so em $SO_DIR (do build nativo em scratchpad/duke/android/out)
# Ajuste os caminhos do SDK abaixo. Saida em out/.
set -euo pipefail

# Java tools (javac/java) need Windows-style paths in -cp; bash coreutils use POSIX.
SDK_WIN="${ANDROID_SDK_ROOT_WIN:-C:/Users/bruno/AppData/Local/Android/Sdk}"
PLATFORM="$SDK_WIN/platforms/android-35/android.jar"
BUILD_TOOLS="$SDK_WIN/build-tools/34.0.0"
APP_CLASSES="app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
SO_DIR="${SO_DIR:-/c/Users/bruno/AppData/Local/Temp/claude/s/321164826234/scratchpad/duke/android/out}"
# chave/iv iguais aos do PayloadLoader.java (so ofuscacao de demo)
KEY="000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
IV="0f0e0d0c0b0a09080706050403020100"

rm -rf out-duke && mkdir -p out-duke/classes

echo "[1/6] compilando o glue (DukeNative + DukeView)"
javac -source 17 -target 17 -encoding UTF-8 \
  -cp "$PLATFORM;$APP_CLASSES" \
  -d out-duke/classes \
  payload-src/com/poc/dynload/DukeNative.java \
  payload-src/com/poc/dynload/DukeView.java

echo "[2/6] dex OFUSCADO via R8 (DukeView + DukeNative; GamePayload fica no app)"
java -cp "$BUILD_TOOLS/lib/d8.jar" com.android.tools.r8.R8 \
  --release --min-api 26 \
  --lib "$PLATFORM" \
  --classpath "$APP_CLASSES" \
  --pg-conf tools/duke-proguard.pro \
  --output out-duke \
  out-duke/classes/com/poc/dynload/DukeNative.class \
  out-duke/classes/com/poc/dynload/DukeView*.class

echo "[3/6] empacotando glue.jar"
( cd out-duke && jar cfM glue.jar classes.dex )

echo "[4/6] coletando as .so por ABI"
for abi in arm64-v8a armeabi-v7a x86_64; do
  src="$SO_DIR/libduke3d-$abi.so"
  if [ -f "$src" ]; then cp "$src" "out-duke/libduke3d-$abi.so"; else echo "  (aviso: sem $src)"; fi
done

echo "[5/6] zipando os payloads"
( cd out-duke && jar cfM payload.zip glue.jar libduke3d-*.so )
( cd out-duke && jar cfM payload-glue.zip glue.jar )

echo "[6/6] encriptando -> out-duke/duke-payload.enc + duke-payload-glue.enc"
openssl enc -aes-256-cbc -nosalt -K "$KEY" -iv "$IV" -in out-duke/payload.zip      -out out-duke/duke-payload.enc
openssl enc -aes-256-cbc -nosalt -K "$KEY" -iv "$IV" -in out-duke/payload-glue.zip -out out-duke/duke-payload-glue.enc

ls -la out-duke/*.enc
echo "OK"
