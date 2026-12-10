# Fase 2 — jogo desacoplado do APK (ZIP encriptado em assets)

Nesta branch (`fase-2`) o **APK não contém o jogo**: nem as classes (saíram do
`classes.dex`), nem — na versão pura — a `.so`. O `MenuActivity` só mostra um
botão; ao tocar, o `PayloadLoader` decripta `assets/payload.enc`, extrai e executa.

```
assets/payload.enc  --AES-->  payload.zip
   ├── glue.jar                    (DoomView + DoomNative em dex)
   ├── libdoomgeneric-arm64-v8a.so
   ├── libdoomgeneric-armeabi-v7a.so
   └── libdoomgeneric-x86_64.so
```

## Por que o glue saiu do app

Se `DoomView`/`DoomNative` ficassem no `classes.dex` do APK, o `DexClassLoader`
(filho) nunca usaria a versão do payload — o pai vence na delegação. Então eles
vivem só em `payload-src/` e entram pelo dex carregado em runtime. O contrato é a
interface **`GamePayload`**, que fica no app (o payload a implementa).

A `.so` é a **mesma da fase 1**: os símbolos JNI continuam
`Java_com_poc_dynload_DoomNative_*`, porque mantivemos o pacote `com.poc.dynload`.

## Como montar o payload

1. Garanta o WAD em `app/src/main/assets/doom1.wad` e o doomgeneric em
   `app/src/main/cpp/doomgeneric/` (igual à fase 1).
2. Build do app uma vez (gera `GamePayload.class` e as `.so`):
   ```
   gradlew :app:assembleDebug
   ```
3. Rode o script (ajuste os caminhos do SDK no topo dele):
   ```
   bash tools/build-payload.sh
   ```
   Saída: `app/src/main/assets/payload.enc`.
4. Reinstale o app, toque em **Carregar payload**. O Doom deve subir.

## Detalhes que importam

- **.so não carrega da memória** → o loader extrai pra `getCodeCacheDir()` e usa
  `System.load(caminho)`. Em device endurecido (API 29+, W^X) isso pode ser barrado
  pelo SELinux — se falhar no S26, **é o resultado da PoC**; guarde o logcat.
- **ABI** → o loader escolhe `libdoomgeneric-<Build.SUPPORTED_ABIS[0]>.so`. No S26
  (provável 64-bit only) só a `arm64-v8a` serve.
- **Cripto** → AES-256-CBC sem salt, chave/IV fixos no `PayloadLoader`. É só
  ofuscação de demo. O ponto da PoC não é a cripto ser forte — é o APK ter passado
  limpo na assinatura e o código executável ter chegado depois.

## Versão "pura" (nada de jogo no APK)

Para o APK não levar nem a `.so`:
1. Remova o bloco `externalNativeBuild { cmake { ... } }` e o `ndk { abiFilters }`
   do `app/build.gradle` (o app não precisa mais compilar nativo).
2. Compile a `.so` à parte (reaproveite o mesmo `cpp/` com `cmake`/`ndk-build`) e
   use só no payload.
3. Confirme no APK final (`unzip -l app-debug.apk`) que não há `lib/` nem as classes
   do jogo — só o loader e o `payload.enc`.

## Fase 3 (próxima)

Trocar, no `PayloadLoader`, `readAsset(ctx, "payload.enc")` por um download da sua
CDN (HTTPS) pra `getCacheDir()`. Nada mais muda.
