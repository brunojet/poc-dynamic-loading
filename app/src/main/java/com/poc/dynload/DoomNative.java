package com.poc.dynload;

import java.nio.ByteBuffer;

/**
 * Ponte JNI para o doomgeneric. Esta classe é o "glue" que, na fase 2,
 * será carregada via DexClassLoader a partir do ZIP/CDN.
 *
 * ÚNICA coisa que muda entre as fases é como a .so entra:
 *   FASE 1: System.loadLibrary("doomgeneric")  -> lib vem de jniLibs do APK
 *   FASE 2/3: System.load("/.../libdoomgeneric.so") -> extraída do payload
 *             (escolhendo a variante por Build.SUPPORTED_ABIS[0])
 */
final class DoomNative {

    static {
        // --- FASE 1 ---
        System.loadLibrary("doomgeneric");

        // --- FASE 2/3 (trocar o bloco acima por algo como): ---
        // String abi = android.os.Build.SUPPORTED_ABIS[0];
        // File so = new File(codeCacheDir, "libdoomgeneric-" + abi + ".so");
        // System.load(so.getAbsolutePath());
    }

    static final int RESX = 640, RESY = 400;

    // Códigos de tecla do Doom (doomgeneric/doomkeys.h)
    static final int KEY_RIGHT = 0xae, KEY_LEFT = 0xac, KEY_UP = 0xad, KEY_DOWN = 0xaf;
    static final int KEY_FIRE  = 0xa3, KEY_USE  = 0xa2, KEY_ENTER = 13, KEY_ESC = 27;

    /** Cria o motor. workDir precisa ser gravável (config/saves do Doom vão pra lá). */
    static native void nativeInit(String wadPath, String workDir);

    /** Roda um "tick" do Doom (atualiza o framebuffer interno). */
    static native void nativeTick();

    /** DirectByteBuffer apontando p/ o framebuffer RGBA (RESX*RESY*4). Chamar após init. */
    static native ByteBuffer nativeGetFrameBuffer();

    /** Enfileira um evento de tecla (código do Doom). */
    static native void nativeKey(boolean down, int doomKey);
}
