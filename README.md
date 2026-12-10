# poc-dynamic-loading — Doom (Fase 1)

> ✅ **Verificado**: compila (NDK 26.1, cmake 3.22.1) e roda no emulador
> (Pixel API 34 x86_64) com Freedoom Phase 1. Correções que o build real exigiu:
> som mudo sem SDL/Allegro (`i_dummysound.c`), `argv` em storage estático
> (o Doom guarda `myargv` por ponteiro), e stdout/stderr → logcat.

PoC: demonstrar que código executável pode entrar **depois** da assinatura do APK.
O Doom é o payload "visível" que prova a tese sem coletar dado de ninguém.

## As 3 fases (o glue e a .so NÃO mudam entre elas)

| Fase | De onde vêm os bytes | Mecanismo de carga |
|------|----------------------|--------------------|
| **1** (esta) | `jniLibs` + `assets/` do APK | normal (`System.loadLibrary`) |
| **2** | ZIP encriptado extraído p/ dados do app | `DexClassLoader` + `System.load` |
| **3** | sua CDN | download → decripta → `System.load` |

A única coisa que muda é o *provider* dos bytes. `DoomView`/`DoomNative`/`libdoomgeneric.so`
permanecem idênticos — por isso dá pra isolar "o jogo funciona?" de "a carga funciona?".

## Pré-requisitos (2 arquivos que você precisa colocar)

### 1. Fontes do doomgeneric
```powershell
git clone https://github.com/ozkl/doomgeneric C:\temp\doomgeneric
```
Copie a pasta **interna** `doomgeneric/doomgeneric` para:
```
app/src/main/cpp/doomgeneric/      <-- aqui ficam os *.c e *.h do motor
```
(o `CMakeLists.txt` compila `doomgeneric/*.c` e exclui os `doomgeneric_<plataforma>.c`,
porque a nossa camada é o `doomgeneric_android.c`.)

### 2. WAD shareware (redistribuível)
Coloque `doom1.wad` (episódio 1 shareware) em:
```
app/src/main/assets/doom1.wad
```

## Build / run (Fase 1, emulador)

1. Abra a pasta no Android Studio (ou `gradlew :app:assembleDebug`).
2. Emulador no Windows = imagem **x86_64** (o `abiFilters` já cobre).
3. Rode. Deve subir a tela inicial do Doom; toque em **OK** p/ passar do menu.

Controles de toque (mínimos, demo):
- Esquerda: d-pad (▲ anda, ◄►gira).
- Direita: **FIRE** / **USE**.
- Topo-direito: **OK** (Enter) / **ESC** — pra navegar menus.

## ABIs

`abiFilters 'arm64-v8a', 'armeabi-v7a', 'x86_64'`:
- **arm64-v8a** → S26+ (alvo final).
- **x86_64** → emulador no Windows.
- **armeabi-v7a** → alvo 32-bit (device velho / maquininha).

⚠️ O S26+ pode ser **64-bit only** → `Build.SUPPORTED_ABIS` talvez nem liste v7a,
e a .so 32-bit não carrega nele. v7a é pros *outros* alvos.

## Notas para as próximas fases

- **.so não carrega da memória** (precisa de `mmap PROT_EXEC` de arquivo real).
  Extraia p/ `getCodeCacheDir()` e use `System.load(caminhoAbsoluto)`.
- Desde API 29 há **W^X**: carregar executável de local gravável pode ser barrado
  pelo SELinux em devices endurecidos. Se falhar no S26, é a própria PoC provando o
  ponto — guarde o log de SELinux.
- No payload da fase 2/3, nomeie as libs por ABI
  (`libdoomgeneric-arm64-v8a.so`, `...-armeabi-v7a.so`, `...-x86_64.so`) e escolha
  via `Build.SUPPORTED_ABIS[0]` — o split automático do APK não ajuda quando a .so
  é asset/download.

## Status / avisos

- Código **não testado** aqui (sem SDK/NDK neste ambiente). Espere ajustar defines no
  `CMakeLists.txt` (`-DNORMALUNIX -DLINUX`) se aparecer símbolo/caminho faltando.
- A fila de teclas (`s_kq`) é lida/escrita por threads diferentes sem lock — ok p/ PoC.
