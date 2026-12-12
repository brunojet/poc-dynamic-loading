#!/usr/bin/env bash
# Cross-compile libduke3d.so for Android (classic software renderer), all ABIs.
# Usage: build.sh [abi ...]   (default: arm64-v8a x86_64 armeabi-v7a)
set -u

NDK="/c/Users/bruno/AppData/Local/Android/Sdk/ndk/26.1.10909125"
CC="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe"
API=26

# Aponte DUKE_ENGINE_ROOT para um checkout do jfduke3d (com os submódulos
# jfbuild, jfmact e jfaudiolib). O engine NÃO é versionado aqui (árvore grande,
# licença própria do Build/Ken Silverman); clona-se à parte.
ROOT="${DUKE_ENGINE_ROOT:?defina DUKE_ENGINE_ROOT para o checkout do jfduke3d}"
JFD="$ROOT/jfduke3d"
BUILD="$JFD/jfbuild"
MACT="$JFD/jfmact"
AUDIO="$JFD/jfaudiolib"
ANDROID="${DUKE_ANDROID_DIR:-$(cd "$(dirname "$0")" && pwd)}"

INC="-I$BUILD/include -I$AUDIO/include -I$MACT -I$JFD/src -I$ANDROID"
DEF="-DUSE_POLYMOST=0 -DUSE_OPENGL=0 -DUSE_ASM=0"

ENGINE="a-c asmprot baselayer cache1d compat crc32 defs engine kplib mmulti_null osd pragmas scriptfile textfont talltextfont smalltextfont version startwin_stub"
GAME="game actors gamedef global menues player premap sector rts config osdfuncs osdcmds grpscan sounds version"
MACTS="util_lib file_lib control keyboard mouse mathutil scriplib animlib"
AUD="drivers fx_man cd multivoc mix mixst pitch vorbis music midi driver_nosound asssys"

ABIS="${*:-arm64-v8a x86_64 armeabi-v7a}"
target_for() {
  case "$1" in
    arm64-v8a)   echo "aarch64-linux-android${API}";;
    x86_64)      echo "x86_64-linux-android${API}";;
    armeabi-v7a) echo "armv7a-linux-androideabi${API}";;
    x86)         echo "i686-linux-android${API}";;
  esac
}

overall=0
for abi in $ABIS; do
  TGT="$(target_for "$abi")"
  OBJ="$ANDROID/obj/$abi"; mkdir -p "$OBJ"
  CFLAGS="--target=$TGT -c -O2 -fPIC -fvisibility=hidden -Wno-everything $DEF $INC"
  echo "######## $abi ($TGT) ########"
  fail=0
  compile() { "$CC" $CFLAGS "$1" -o "$OBJ/$2.o" || { echo "FAIL: $1"; fail=$((fail+1)); }; }
  for f in $ENGINE; do compile "$BUILD/src/$f.c" "eng_$f"; done
  for f in $GAME;   do compile "$JFD/src/$f.c"    "game_$f"; done
  for f in $MACTS;  do compile "$MACT/$f.c"       "mact_$f"; done
  for f in $AUD;    do compile "$AUDIO/src/$f.c"  "aud_$f"; done
  compile "$ANDROID/androidlayer.c" "androidlayer"
  compile "$ANDROID/duke_jni.c"     "duke_jni"
  compile "$ANDROID/duke_menuflag.c" "duke_menuflag"
  if [ $fail -ne 0 ]; then echo "[$abi] $fail compile failures"; overall=$((overall+1)); continue; fi
  "$CC" --target=$TGT -shared -fPIC -o "$ANDROID/out/libduke3d-$abi.so" "$OBJ"/*.o -landroid -llog -ljnigraphics -lm
  rc=$?
  echo "[$abi] link rc=$rc"; [ $rc -ne 0 ] && overall=$((overall+1))
  ls -la "$ANDROID/out/libduke3d-$abi.so" 2>/dev/null
done
echo "######## ABIs with problems: $overall ########"
exit $overall
