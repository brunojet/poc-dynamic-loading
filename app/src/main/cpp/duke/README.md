# Duke Nukem 3D — camada nativa (porte Android)

Porte do **jfduke3d + jfbuild (JonoF)**, renderizador clássico 8-bit por software
(sem SDL, sem OpenGL). Produz `libduke3d-<abi>.so` — o "motor" que entra no payload
da CDN (ver `tools/build-duke-payload.sh`).

## Arquivos aqui (código nosso)

- **androidlayer.c** — camada de plataforma do Build (substitui `sdlayer2.c`).
  Implementa o *seam* de `baselayer.h`: vídeo (converte o framebuffer 8-bit +
  `curpalettefaded` → staging ARGB8888), timer (`clock_gettime`), input (ring →
  `keystatus`/`keyfifo`), e stubs de `wm_*`. Os globais compartilhados já vêm do
  `baselayer.c` do engine.
- **duke_jni.c** — ponte JNI `com.poc.dynload.DukeNative`: `nativeStart` sobe a
  thread do jogo (`baselayer_init` + `app_main`), `nativeRenderInto(Bitmap)` copia
  o último frame, `nativeKey` injeta scancodes, `nativeGetWidth/Height`.
- **build.sh** — cross-compila as 3 ABIs (arm64-v8a, x86_64, armeabi-v7a) com o
  NDK clang. **Não vendoriza o engine**: aponte `DUKE_ENGINE_ROOT` para um checkout
  do jfduke3d.

## Engine (clonar à parte)

```
git clone https://github.com/jonof/jfduke3d.git
cd jfduke3d
for m in jfbuild jfmact jfaudiolib; do git clone https://github.com/jonof/$m.git; done
```

Licença: o **Build engine** é do Ken Silverman (BUILDLIC, não-comercial); o código
do jogo **Duke3D é GPL-2.0+**. A `DUKE3D.GRP` shareware (v1.3d) é redistribuível.

## Compilar

```
DUKE_ENGINE_ROOT=/caminho/do/jfduke3d bash app/src/main/cpp/duke/build.sh
# saída: app/src/main/cpp/duke/out/libduke3d-<abi>.so
```

Flags-chave: `-DUSE_POLYMOST=0 -DUSE_OPENGL=0 -DUSE_ASM=0`. Áudio: só
`driver_nosound` (SFX via AAudio e música MIDI via softsynth vêm depois).

## Estado

Primeiro frame OK: o menu do Duke sobe e renderiza (tudo baixado da CDN). Falta
afinar o input (controles) e empilhar áudio.
