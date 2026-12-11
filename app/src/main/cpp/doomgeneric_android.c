// Camada de plataforma do doomgeneric para Android + ponte JNI.
// Implementa os callbacks DG_* e expõe os métodos nativos de DoomNative.java.

#include <jni.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
#include <stdint.h>
#include <unistd.h>
#include <time.h>
#include <pthread.h>
#include <android/log.h>

#include "doomgeneric/doomgeneric.h"
#include "doomgeneric/doomstat.h"   // players[], consoleplayer, readyweapon

// Logs desligados por padrao (release limpo, sem nada no logcat).
// Para depurar, compile com -DDOOM_LOG que religa LOG() e o stdio logger.
#ifdef DOOM_LOG
#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "doomgeneric", __VA_ARGS__)
#else
#define LOG(...) ((void) 0)
#endif

#define RESX DOOMGENERIC_RESX
#define RESY DOOMGENERIC_RESY

// Buffer de saída já no formato que o Bitmap ARGB_8888 espera (bytes R,G,B,A).
static uint32_t *s_staging = NULL;

// Fila simples de teclas (produtor: UI thread / consumidor: loop do jogo).
#define KQ 64
static volatile struct { int pressed; unsigned char key; } s_kq[KQ];
static volatile int s_khead = 0, s_ktail = 0;

static uint64_t now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint64_t) t.tv_sec * 1000ull + t.tv_nsec / 1000000ull;
}
static uint64_t s_start = 0;

// Redireciona stdout/stderr (printf do Doom, I_Error) para o logcat.
#ifdef DOOM_LOG
static int s_pfd[2];
static void *stdio_logger(void *arg) {
    (void) arg;
    char buf[512];
    ssize_t n;
    while ((n = read(s_pfd[0], buf, sizeof(buf) - 1)) > 0) {
        if (buf[n - 1] == '\n') n--;
        buf[n] = 0;
        __android_log_write(ANDROID_LOG_INFO, "doomstdio", buf);
    }
    return NULL;
}
static void start_stdio_logger(void) {
    setvbuf(stdout, NULL, _IOLBF, 0);
    setvbuf(stderr, NULL, _IONBF, 0);
    pipe(s_pfd);
    dup2(s_pfd[1], 1);
    dup2(s_pfd[1], 2);
    pthread_t t;
    pthread_create(&t, NULL, stdio_logger, NULL);
    pthread_detach(t);
}
#else
static void start_stdio_logger(void) {}   // no-op em release
#endif

// ------------------- callbacks exigidos pelo doomgeneric -------------------

void DG_Init(void) {
    if (!s_staging) s_staging = (uint32_t *) malloc((size_t) RESX * RESY * 4);
    s_start = now_ms();
}

void DG_DrawFrame(void) {
    // DG_ScreenBuffer: pixel 0x00RRGGBB (little-endian: B,G,R,0 na memória).
    // Bitmap ARGB_8888 quer R,G,B,A -> precisamos trocar canais e forçar alpha.
    const uint32_t *s = DG_ScreenBuffer;
    uint32_t *d = s_staging;
    int n = RESX * RESY;
    for (int i = 0; i < n; i++) {
        uint32_t p = s[i];
        uint32_t r = (p >> 16) & 0xff;
        uint32_t g = (p >> 8) & 0xff;
        uint32_t b = p & 0xff;
        d[i] = r | (g << 8) | (b << 16) | (0xFFu << 24);
    }
}

void DG_SleepMs(uint32_t ms) { usleep(ms * 1000u); }

uint32_t DG_GetTicksMs(void) { return (uint32_t) (now_ms() - s_start); }

int DG_GetKey(int *pressed, unsigned char *key) {
    if (s_khead == s_ktail) return 0;
    *pressed = s_kq[s_ktail].pressed;
    *key = s_kq[s_ktail].key;
    s_ktail = (s_ktail + 1) % KQ;
    return 1;
}

void DG_SetWindowTitle(const char *title) { (void) title; }

// ------------------------------- JNI -------------------------------

JNIEXPORT void JNICALL
Java_com_poc_dynload_DoomNative_nativeInit(JNIEnv *env, jclass clazz,
                                           jstring jwad, jstring jwork) {
    start_stdio_logger();
    const char *wad = (*env)->GetStringUTFChars(env, jwad, NULL);
    const char *work = (*env)->GetStringUTFChars(env, jwork, NULL);

    // Doom grava default.cfg / savegames no CWD e usa $HOME — aponta p/ dir gravável.
    chdir(work);
    setenv("HOME", work, 1);

    // IMPORTANTE: o Doom guarda myargv = argv por PONTEIRO e consulta depois
    // (M_CheckParm em ticks posteriores). Então argv e as strings PRECISAM
    // sobreviver ao retorno de nativeInit -> storage estático.
    static char s_wad[1024];
    static char *s_argv[4];
    strncpy(s_wad, wad, sizeof(s_wad) - 1);
    s_argv[0] = "doom";
    s_argv[1] = "-iwad";
    s_argv[2] = s_wad;
    s_argv[3] = NULL;
    doomgeneric_Create(3, s_argv);

    (*env)->ReleaseStringUTFChars(env, jwad, wad);
    (*env)->ReleaseStringUTFChars(env, jwork, work);
    LOG("doomgeneric_Create ok (%dx%d)", RESX, RESY);
}

JNIEXPORT void JNICALL
Java_com_poc_dynload_DoomNative_nativeTick(JNIEnv *env, jclass clazz) {
    doomgeneric_Tick();
}

JNIEXPORT jobject JNICALL
Java_com_poc_dynload_DoomNative_nativeGetFrameBuffer(JNIEnv *env, jclass clazz) {
    return (*env)->NewDirectByteBuffer(env, s_staging, (jlong) RESX * RESY * 4);
}

JNIEXPORT void JNICALL
Java_com_poc_dynload_DoomNative_nativeKey(JNIEnv *env, jclass clazz,
                                          jboolean down, jint key) {
    int nh = (s_khead + 1) % KQ;
    if (nh != s_ktail) {
        s_kq[s_khead].pressed = down ? 1 : 0;
        s_kq[s_khead].key = (unsigned char) key;
        s_khead = nh;
    }
}

// Arma empunhada no momento (weapontype_t: 0=punho,1=pistola,2=escopeta,
// 3=metralhadora,4=rocket,5=plasma,6=bfg,7=motosserra,8=super escopeta).
JNIEXPORT jint JNICALL
Java_com_poc_dynload_DoomNative_nativeGetWeapon(JNIEnv *env, jclass clazz) {
    return (jint) players[consoleplayer].readyweapon;
}

// Troca de arma direto no engine: pula para a PRÓXIMA (dir>0) ou ANTERIOR
// (dir<0) arma que o jogador POSSUI, setando pendingweapon. Evita o sistema
// de teclas (em que ']' acabava acionando o menu). dir: +1 ou -1.
JNIEXPORT void JNICALL
Java_com_poc_dynload_DoomNative_nativeWeaponCycle(JNIEnv *env, jclass clazz, jint dir) {
    player_t *p = &players[consoleplayer];
    int step = (dir >= 0) ? 1 : -1;
    int cur = (int) p->readyweapon;
    if (cur < 0 || cur >= NUMWEAPONS) cur = 0;
    for (int i = 0; i < NUMWEAPONS; i++) {
        cur = (cur + step + NUMWEAPONS) % NUMWEAPONS;
        if (p->weaponowned[cur]) {
            p->pendingweapon = (weapontype_t) cur;
            break;
        }
    }
}
