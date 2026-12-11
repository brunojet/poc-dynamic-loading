package com.poc.dynload;

import java.nio.ByteBuffer;

/**
 * Versão PAYLOAD do glue. Diferença única vs. a fase 1:
 * o bloco static NÃO chama System.loadLibrary — quem carrega a .so é o
 * PayloadLoader (System.load no caminho extraído), antes de instanciar o DoomView.
 *
 * Os símbolos JNI continuam Java_com_poc_dynload_DoomNative_* , então a .so
 * compilada na fase 1 é reaproveitada sem recompilar.
 */
final class DoomNative {

    static {
        // Carregada pelo PRÓPRIO classloader do payload (o DexClassLoader
        // recebeu o dir da lib como librarySearchPath). Precisa ser aqui,
        // e não no loader do app, senão os métodos nativos não resolvem
        // (lib e classe em classloaders diferentes -> UnsatisfiedLinkError).
        System.loadLibrary("doomgeneric");
    }

    static final int RESX = 640, RESY = 400;

    static final int KEY_RIGHT = 0xae, KEY_LEFT = 0xac, KEY_UP = 0xad, KEY_DOWN = 0xaf;
    static final int KEY_FIRE  = 0xa3, KEY_USE  = 0xa2, KEY_ENTER = 13, KEY_ESC = 27;

    static native void nativeInit(String wadPath, String workDir);
    static native void nativeTick();
    static native ByteBuffer nativeGetFrameBuffer();
    static native void nativeKey(boolean down, int doomKey);
    static native int nativeGetWeapon();        // weapontype_t da arma empunhada
    static native void nativeWeaponCycle(int dir); // troca arma no engine (+1/-1)
}
