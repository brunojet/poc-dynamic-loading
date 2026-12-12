package com.poc.dynload;

import android.graphics.Bitmap;

/**
 * Glue nativo do Duke Nukem 3D (jfduke3d/jfbuild clássico). Igual ao DoomNative:
 * o bloco static carrega a .so pelo classloader DO PAYLOAD (o DexClassLoader
 * recebeu o dir da lib como librarySearchPath) — senão os métodos nativos não
 * resolvem (lib e classe em classloaders diferentes -> UnsatisfiedLinkError).
 *
 * Os símbolos JNI são Java_com_poc_dynload_DukeNative_* (casam com duke_jni.c).
 *
 * Modelo de execução difere do Doom: o engine roda a própria thread de jogo
 * (criada em nativeStart), então o Java NÃO dá "tick" — só puxa o último frame
 * via nativeRenderInto a cada vsync.
 */
final class DukeNative {

    static { System.loadLibrary("duke3d"); }

    // Scancodes DOS/Build (jfmact/keyboard.h) usados pelos controles.
    static final int SC_ESC   = 0x01, SC_ENTER = 0x1c, SC_SPACE = 0x39;
    static final int SC_CTRL  = 0x1d, SC_A     = 0x1e, SC_SHIFT = 0x2a;
    static final int SC_UP    = 0xc8, SC_DOWN  = 0xd0, SC_LEFT  = 0xcb, SC_RIGHT = 0xcd;
    // Mapeamento clássico (keydefaults[] CONFIG_DEFAULTS_CLASSIC):
    //   Move_Forward=Up  Move_Backward=Down  Turn_Left=Left  Turn_Right=Right
    //   Strafe_Left=","  Strafe_Right="."    Aim_Up=Home     Aim_Down=End
    static final int SC_STRAFE_L = 0x33, SC_STRAFE_R = 0x34; // vírgula / ponto
    static final int SC_AIM_UP   = 0xc7, SC_AIM_DN   = 0xcf; // Home / End

    /** Define a resolução interna desejada (chamar ANTES de nativeStart). */
    static native void nativeSetRenderSize(int w, int h);

    /** Dispara a thread do jogo: chdir(work) + baselayer_init + app_main. */
    static native boolean nativeStart(String grpPath, String workDir);

    /** Resolução real do engine (0 até o vídeo subir). */
    static native int nativeGetWidth();
    static native int nativeGetHeight();

    /** Copia o último frame (ARGB_8888) pro bitmap; retorna o nº de sequência. */
    static native int nativeRenderInto(Bitmap bmp);

    /** Injeta um evento de tecla (scancode Build + ascii opcional). */
    static native void nativeKey(int down, int scancode, int ascii);

    /** true enquanto o jogo está num menu (pro FIRE confirmar com Enter). */
    static native boolean nativeInMenu();
}
