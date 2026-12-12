// JNI bridge for the Duke Nukem 3D (jfduke3d/jfbuild classic) Android port.
// Class: com.poc.dynload.DukeNative
//
//   nativeSetRenderSize(w,h)  - set desired internal resolution (before start)
//   nativeStart(grp, work)    - chdir(work), spawn the game thread (app_main)
//   nativeGetWidth/Height()   - actual engine resolution (0 until video is up)
//   nativeRenderInto(Bitmap)  - blit the latest frame into an ARGB_8888 bitmap;
//                               returns the frame sequence, or -1 if none yet
//   nativeKey(down, scan, ch) - push a DOS/Build scancode event into the ring
//
// The game loop lives entirely on the native thread; showframe() (androidlayer.c)
// fills g_argb, and the Java UI pulls it via nativeRenderInto on its own vsync.

#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <pthread.h>
#include <string.h>
#include <stdlib.h>
#include <unistd.h>
#include <stdio.h>
#include <stdint.h>

#define TAG "duke-native"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

// --- from the engine / androidlayer.c ---
extern int  app_main(int argc, char const * const argv[]);
extern int  baselayer_init(void);
extern int  xres, yres;

extern uint32_t       *g_argb;
extern pthread_mutex_t g_fbmx;
extern volatile int    g_frameSeq;
extern volatile int    g_videoReady;
extern int             g_reqw, g_reqh;
extern void            android_push_input(int scan, int down, int ascii);

static pthread_t s_gamethread;
static int       s_started = 0;
static char      s_workdir[1024];

static void *game_thread(void *arg)
{
    (void)arg;

    if (s_workdir[0]) {
        if (chdir(s_workdir) != 0)
            LOGE("chdir(%s) failed", s_workdir);
        setenv("HOME", s_workdir, 1);
        // Mark the cwd "portable" so config is written here, not in a HOME dir.
        FILE *f = fopen("user_profiles_disabled", "w");
        if (f) fclose(f);

        // Audio ainda nao implementado: forcamos "sem placa de som" via cfg.
        // Sem isso, FXDevice=0 (auto) e os voices do driver nosound nunca
        // "terminam", travando os loops while(issoundplaying(...)){handleevents();}
        // do engine (ex.: newgame espera o som da dificuldade acabar).
        // Com FXDevice/MusicDevice = -1, sound() vira no-op e issoundplaying()==0.
        FILE *cfg = fopen("duke3d.cfg", "w");
        if (cfg) {
            fputs("[Sound Setup]\n"
                  "FXDevice = -1\n"
                  "MusicDevice = -1\n"
                  "SoundToggle = 0\n"
                  "MusicToggle = 0\n",
                  cfg);
            fclose(cfg);
        }
    }

    static char a0[] = "duke3d";
    char *argv[] = { a0, NULL };
    int argc = 1;

    LOGI("baselayer_init + app_main (workdir=%s)", s_workdir);
    baselayer_init();
    int r = app_main(argc, (char const * const *)argv);
    LOGI("app_main returned %d", r);
    return NULL;
}

JNIEXPORT void JNICALL
Java_com_poc_dynload_DukeNative_nativeSetRenderSize(JNIEnv *env, jclass c, jint w, jint h)
{
    (void)env; (void)c;
    if (w > 0) g_reqw = w;
    if (h > 0) g_reqh = h;
    LOGI("render size requested %dx%d", g_reqw, g_reqh);
}

JNIEXPORT jboolean JNICALL
Java_com_poc_dynload_DukeNative_nativeStart(JNIEnv *env, jclass c, jstring grp, jstring work)
{
    (void)c; (void)grp;
    if (s_started) return JNI_TRUE;

    s_workdir[0] = 0;
    if (work) {
        const char *w = (*env)->GetStringUTFChars(env, work, NULL);
        if (w) { strncpy(s_workdir, w, sizeof(s_workdir) - 1); (*env)->ReleaseStringUTFChars(env, work, w); }
    }

    if (pthread_create(&s_gamethread, NULL, game_thread, NULL) != 0) {
        LOGE("pthread_create failed");
        return JNI_FALSE;
    }
    pthread_detach(s_gamethread);
    s_started = 1;
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_com_poc_dynload_DukeNative_nativeGetWidth(JNIEnv *env, jclass c)  { (void)env;(void)c; return xres > 0 ? xres : 0; }

JNIEXPORT jint JNICALL
Java_com_poc_dynload_DukeNative_nativeGetHeight(JNIEnv *env, jclass c) { (void)env;(void)c; return yres > 0 ? yres : 0; }

// 1 enquanto o jogo está num menu (ps[myconnectindex].gm & MODE_MENU).
// Deixa o botão FIRE confirmar (Enter) nos menus sem precisar de um OK dedicado.
extern int android_in_menu(void);
JNIEXPORT jboolean JNICALL
Java_com_poc_dynload_DukeNative_nativeInMenu(JNIEnv *env, jclass c)
{ (void)env;(void)c; return android_in_menu() ? JNI_TRUE : JNI_FALSE; }

JNIEXPORT jint JNICALL
Java_com_poc_dynload_DukeNative_nativeRenderInto(JNIEnv *env, jclass c, jobject bmp)
{
    (void)c;
    if (!g_videoReady || !bmp) return -1;

    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bmp, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return -1;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return -1;

    void *dst = NULL;
    if (AndroidBitmap_lockPixels(env, bmp, &dst) != ANDROID_BITMAP_RESULT_SUCCESS || !dst) return -1;

    int seq;
    pthread_mutex_lock(&g_fbmx);
    seq = g_frameSeq;
    if (g_argb && xres > 0 && yres > 0) {
        int dw = (int)info.width, dh = (int)info.height;
        if (dw == xres && dh == yres && (int)info.stride == xres * 4) {
            memcpy(dst, g_argb, (size_t)xres * yres * 4);
        } else {
            // Nearest-neighbour scale into the destination bitmap.
            for (int y = 0; y < dh; y++) {
                uint32_t *drow = (uint32_t *)((uint8_t *)dst + (size_t)y * info.stride);
                const uint32_t *srow = g_argb + (size_t)(y * yres / dh) * xres;
                for (int x = 0; x < dw; x++) drow[x] = srow[x * xres / dw];
            }
        }
    }
    pthread_mutex_unlock(&g_fbmx);

    AndroidBitmap_unlockPixels(env, bmp);
    return seq;
}

JNIEXPORT void JNICALL
Java_com_poc_dynload_DukeNative_nativeKey(JNIEnv *env, jclass c, jint down, jint scan, jint ch)
{
    (void)env; (void)c;
    android_push_input(scan, down, ch);
}
