#!/usr/bin/env bash
# Monta o payload da FASE 2: glue (dex) + .so por ABI -> zip -> AES -> assets/payload.enc
#
# Rode DEPOIS de um build do app (precisa do GamePayload compilado e das .so).
# Ajuste os caminhos do SDK abaixo. Testado conceitualmente — valide no seu ambiente.
set -euo pipefail

# ---- ajuste ----
SDK="${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}"
PLATFORM="$SDK/platforms/android-35/android.jar"
BUILD_TOOLS="$SDK/build-tools/35.0.0"
APP_CLASSES="app/build/intermediates/javac/debug/classes"          # onde o Gradle põe GamePayload.class
NATIVE_LIBS="app/build/intermediates/merged_native_libs/debug/mergeDebugNativeLibs/out/lib"
# chave/iv iguais aos do PayloadLoader.java (só ofuscação de demo)
KEY="000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
IV="0f0e0d0c0b0a09080706050403020100"
# ----------------

rm -rf out && mkdir -p out/classes app/src/main/assets

echo "[1/6] compilando o glue (GamePayload no classpath, mas fora do dex)"
javac -source 17 -target 17 -encoding UTF-8 \
  -cp "$PLATFORM:$APP_CLASSES" \
  -d out/classes \
  payload-src/com/poc/dynload/DoomNative.java \
  payload-src/com/poc/dynload/DoomView.java

echo "[2/6] dex OFUSCADO via R8 (só DoomNative + DoomView; GamePayload fica no app)"
# R8 (embutido no d8.jar das build-tools) renomeia/inlina/encolhe tudo menos o
# que tools/glue-proguard.pro preserva (DoomView p/ reflexao, DoomNative p/ JNI).
# GamePayload vai no --classpath (resolvido, mas fora do dex: fica no APK).
java -cp "$BUILD_TOOLS/lib/d8.jar" com.android.tools.r8.R8 \
  --release --min-api 26 \
  --lib "$PLATFORM" \
  --classpath "$APP_CLASSES" \
  --pg-conf tools/glue-proguard.pro \
  --output out \
  out/classes/com/poc/dynload/DoomNative.class \
  out/classes/com/poc/dynload/DoomView*.class

echo "[3/6] empacotando glue.jar (zip com classes.dex)"
( cd out && zip -q glue.jar classes.dex )

echo "[4/6] coletando as .so por ABI"
for abi in arm64-v8a armeabi-v7a x86_64; do
  src="$NATIVE_LIBS/$abi/libdoomgeneric.so"
  [ -f "$src" ] && cp "$src" "out/libdoomgeneric-$abi.so" || echo "  (aviso: sem $src)"
done

echo "[5/6] zipando o payload"
( cd out && zip -q payload.zip glue.jar libdoomgeneric-*.so )

echo "[6/6] encriptando -> assets/payload.enc"
openssl enc -aes-256-cbc -nosalt -K "$KEY" -iv "$IV" \
  -in out/payload.zip -out app/src/main/assets/payload.enc

echo "OK -> app/src/main/assets/payload.enc"
