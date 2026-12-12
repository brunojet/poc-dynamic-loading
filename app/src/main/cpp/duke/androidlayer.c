// Build Engine base services layer for Android (classic 8-bit software renderer).
// Replaces sdlayer2.c / winlayer.c. No SDL, no GL. Output goes to an ARGB8888
// staging buffer that the JNI side (duke_jni.c) blits into an Android Bitmap.
//
// baselayer.c already defines all the shared globals (xres,yres,bpp,frameplace,
// keystatus,keyfifo,mousex,...). This file defines ONLY the platform functions
// that sdlayer2.c used to, plus `displaycnt` and the game-land startwin stubs.

#include "build.h"
#include "baselayer.h"
#include "cache1d.h"
#include "pragmas.h"
#include "osd.h"

extern void setvlinebpl(int dabpl);   // jfbuild/src/a-c.c

#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <stdarg.h>
#include <stdint.h>
#include <time.h>
#include <pthread.h>
#include <android/log.h>

#define DLOG_TAG "duke-native"
#define DLOGI(...) __android_log_print(ANDROID_LOG_INFO,  DLOG_TAG, __VA_ARGS__)
#define DLOGW(...) __android_log_print(ANDROID_LOG_WARN,  DLOG_TAG, __VA_ARGS__)

// ---------------------------------------------------------------------------
// Shared with duke_jni.c
// ---------------------------------------------------------------------------
int            displaycnt = 1;

uint32_t      *g_argb        = NULL;   // xres*yres ARGB8888 staging
pthread_mutex_t g_fbmx       = PTHREAD_MUTEX_INITIALIZER;
volatile int   g_frameSeq    = 0;      // bumped on every showframe()
volatile int   g_videoReady  = 0;      // set once setvideomode() succeeds

// Requested render size (set by nativeStart before the game thread runs).
int g_reqw = 854, g_reqh = 480;

static unsigned char *frame = NULL;    // engine's 8-bit framebuffer

// Input ring: Java pushes (build scancode, down, ascii); handleevents drains it.
#define INRING 512
typedef struct { int scan; int down; int ascii; } inevent_t;
static inevent_t in_ring[INRING];
static volatile int in_head = 0, in_tail = 0;
static pthread_mutex_t in_mx = PTHREAD_MUTEX_INITIALIZER;

// Minimum-hold: keep a pressed key in keystatus[] for at least this many
// handleevents() passes so a fast tap survives the game's per-frame poll.
#define MIN_HOLD_FRAMES 3
static int  g_holdframes[256];
static char g_pendingup[256];

void android_push_input(int scan, int down, int ascii)
{
    pthread_mutex_lock(&in_mx);
    int next = (in_head + 1) % INRING;
    if (next != in_tail) {               // drop if full
        in_ring[in_head].scan  = scan;
        in_ring[in_head].down  = down;
        in_ring[in_head].ascii = ascii;
        in_head = next;
    }
    pthread_mutex_unlock(&in_mx);
}

// startwin_* stubs come from jfbuild/src/startwin_stub.c (we build without
// HAVE_STARTWIN, so the start dialog is skipped and config defaults are used).

// ---------------------------------------------------------------------------
// wm_* dialogs
// ---------------------------------------------------------------------------
int wm_msgbox(const char *name, const char *fmt, ...)
{
    va_list va; char buf[1024];
    va_start(va, fmt); vsnprintf(buf, sizeof(buf), fmt, va); va_end(va);
    DLOGI("[msgbox] %s: %s", name ? name : "", buf);
    return 0;
}
int wm_ynbox(const char *name, const char *fmt, ...)
{
    va_list va; char buf[1024];
    va_start(va, fmt); vsnprintf(buf, sizeof(buf), fmt, va); va_end(va);
    DLOGI("[ynbox] %s: %s", name ? name : "", buf);
    return 0;   // default to "No"
}
int  wm_filechooser(const char *id, const char *ifn, const char *t, int fo, char **c)
{ (void)id;(void)ifn;(void)t;(void)fo; if (c) *c = NULL; return -1; }
int  wm_idle(void *v)                       { (void)v; return 0; }
void wm_setapptitle(const char *s)          { (void)s; }
void wm_setwindowtitle(const char *s)       { (void)s; }
void wm_allowbackgroundidle(int onf)        { (void)onf; }
void wm_allowtaskswitching(int onf)         { (void)onf; }

// ---------------------------------------------------------------------------
// System
// ---------------------------------------------------------------------------
int initsystem(void)
{
    DLOGI("Android base layer init");
    return 0;
}

void uninitsystem(void)
{
    uninitinput();
    uninitmouse();
    uninittimer();

    pthread_mutex_lock(&g_fbmx);
    if (frame)  { free(frame);  frame  = NULL; }
    if (g_argb) { free(g_argb); g_argb = NULL; }
    g_videoReady = 0;
    pthread_mutex_unlock(&g_fbmx);
}

void initputs(const char *str)      { if (str) DLOGI("%s", str); }

void debugprintf(const char *f, ...)
{
    va_list va; char buf[1024];
    va_start(va, f); vsnprintf(buf, sizeof(buf), f, va); va_end(va);
    DLOGI("%s", buf);
}

// ---------------------------------------------------------------------------
// Input
// ---------------------------------------------------------------------------
static char keynames[256][24];
static char moustat = 0, mouseacquired = 0;

int initinput(void)
{
    inputdevices = 1 | 2;   // keyboard + mouse
    mouseacquired = 0;
    memset(keynames, 0, sizeof(keynames));
    return 0;
}
void uninitinput(void)                 { }
const char *getkeyname(int num)        { return ((unsigned)num < 256) ? keynames[num] : NULL; }
const char *getjoyname(int what,int n) { (void)what;(void)n; return NULL; }

int  initmouse(void)                   { moustat = 1; return 0; }
void uninitmouse(void)                 { moustat = 0; mouseacquired = 0; }
void grabmouse(int a)                  { mouseacquired = a; mousex = mousey = 0; }
void readmousexy(int *x,int *y)        { *x = mousex; *y = mousey; mousex = mousey = 0; }
void readmousebstatus(int *b)          { *b = mouseb; mouseb &= ~(1<<4 | 1<<5); }
void releaseallbuttons(void)           { }

// ---------------------------------------------------------------------------
// Timer  (totalclock runs at `timerticspersec`, usually 120 Hz)
// ---------------------------------------------------------------------------
static int   timerticspersec = 0;
static void (*usertimercallback)(void) = NULL;
static uint64_t timerlastsample = 0;

static uint64_t now_usec(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000ull + (uint64_t)ts.tv_nsec / 1000ull;
}

int inittimer(int tickspersecond, void(*callback)(void))
{
    if (timerticspersec) return 0;
    timerticspersec   = tickspersecond;
    usertimercallback = callback;
    timerlastsample   = now_usec() * (uint64_t)timerticspersec / 1000000ull;
    return 0;
}
void uninittimer(void) { timerticspersec = 0; usertimercallback = NULL; }

void sampletimer(void)
{
    if (!timerticspersec) return;
    uint64_t sample = now_usec() * (uint64_t)timerticspersec / 1000000ull;
    int n = (int)(sample - timerlastsample);
    if (n > 0) {
        totalclock      += n;
        timerlastsample += n;
        if (usertimercallback) for (; n > 0; n--) usertimercallback();
    }
}

unsigned int getticks(void)     { return (unsigned int)(now_usec() / 1000ull); }
unsigned int getusecticks(void) { return (unsigned int)now_usec(); }
int gettimerfreq(void)          { return timerticspersec; }

// ---------------------------------------------------------------------------
// Video
// ---------------------------------------------------------------------------
void getvalidmodes(void)
{
    if (validmodecnt) return;
    // Offer the standard windowed modes up to the requested render size.
    addstandardvalidmodes(g_reqw, g_reqh, 8, 0, 0, 0, -1);
    sortvalidmodes();
}

const char *getdisplayname(int display) { (void)display; return "Android"; }

int setvideomode(int xdim, int ydim, int bitspp, int fullsc)
{
    int i, j, pitch, modenum;

    if ((fullsc == fullscreen) && (xdim == xres) && (ydim == yres) &&
        (bitspp == bpp) && g_videoReady) {
        OSD_ResizeDisplay(xres, yres);
        return 0;
    }

    modenum = checkvideomode(&xdim, &ydim, bitspp, fullsc, 0);
    if (modenum < 0) return -1;

    if (bitspp != 8) return -1;   // classic software renderer only

    if (baselayer_videomodewillchange) baselayer_videomodewillchange();

    pitch = (((xdim | 1) + 4) & ~3);    // round up to multiple of 4

    pthread_mutex_lock(&g_fbmx);
    if (frame)  free(frame);
    if (g_argb) free(g_argb);
    frame  = (unsigned char *) malloc((size_t)pitch * ydim);
    g_argb = (uint32_t *) malloc((size_t)xdim * ydim * 4);
    if (!frame || !g_argb) {
        if (frame)  { free(frame);  frame  = NULL; }
        if (g_argb) { free(g_argb); g_argb = NULL; }
        pthread_mutex_unlock(&g_fbmx);
        buildputs("Unable to allocate framebuffer\n");
        return -1;
    }
    memset(frame, 0, (size_t)pitch * ydim);
    memset(g_argb, 0, (size_t)xdim * ydim * 4);

    frameplace  = (intptr_t) frame;
    bytesperline = pitch;
    imageSize    = bytesperline * ydim;
    numpages     = 1;

    setvlinebpl(bytesperline);
    for (i = j = 0; i <= ydim; i++) { ylookup[i] = j; j += bytesperline; }

    xres = xdim; yres = ydim; bpp = bitspp; fullscreen = fullsc;
    g_videoReady = 1;
    pthread_mutex_unlock(&g_fbmx);

    DLOGI("setvideomode %dx%d %d-bit (pitch=%d)", xdim, ydim, bitspp, pitch);

    if (baselayer_videomodedidchange) baselayer_videomodedidchange();
    OSD_ResizeDisplay(xres, yres);
    setpalettefade(palfadergb.r, palfadergb.g, palfadergb.b, palfadedelta);
    return 0;
}

void showframe(void)
{
    pthread_mutex_lock(&g_fbmx);
    if (g_argb && frame && bpp == 8 && xres > 0 && yres > 0) {
        const palette_t *pal = curpalettefaded;
        for (int y = 0; y < yres; y++) {
            const unsigned char *in = frame + (size_t)y * bytesperline;
            uint32_t *out = g_argb + (size_t)y * xres;
            for (int x = 0; x < xres; x++) {
                palette_t c = pal[in[x]];
                // Android ARGB_8888 (RGBA in memory) little-endian:
                out[x] = 0xFF000000u | ((uint32_t)c.b << 16) |
                         ((uint32_t)c.g << 8) | (uint32_t)c.r;
            }
        }
        g_frameSeq++;
    }
    pthread_mutex_unlock(&g_fbmx);
}

int setpalette(int start, int num, unsigned char *dapal)
{
    // Engine maintains curpalettefaded[]; showframe reads it directly.
    (void)start; (void)num; (void)dapal;
    return 0;
}

int setsysgamma(float shadergamma, float sysgamma) { (void)shadergamma; (void)sysgamma; return 0; }

// GL stubs (USE_OPENGL==0, but these symbols may still be referenced).
int   loadgldriver(const char *soname) { (void)soname; return -1; }
int   unloadgldriver(void)             { return 0; }
void *getglprocaddress(const char *name, int ext) { (void)name; (void)ext; return NULL; }

// ---------------------------------------------------------------------------
// Event pump: drain the input ring into the engine's key FIFOs, advance timer.
// ---------------------------------------------------------------------------
int handleevents(void)
{
    pthread_mutex_lock(&in_mx);
    while (in_tail != in_head) {
        inevent_t e = in_ring[in_tail];
        in_tail = (in_tail + 1) % INRING;

        int code = e.scan & 0xff;
        if (e.down) {
            if (e.ascii && OSD_HandleChar((char)e.ascii)) {
                if (((keyasciififoend + 1) & (KEYFIFOSIZ - 1)) != keyasciififoplc) {
                    keyasciififo[keyasciififoend] = (unsigned char)e.ascii;
                    keyasciififoend = (keyasciififoend + 1) & (KEYFIFOSIZ - 1);
                }
            }
            if (code == OSD_CaptureKey(-1)) { OSD_ShowDisplay(-1); continue; }
            if (OSD_HandleKey(code, 1) == 0) continue;
            if (!keystatus[code]) {
                keystatus[code] = 1;
                keyfifo[keyfifoend] = code;
                keyfifo[(keyfifoend + 1) & (KEYFIFOSIZ - 1)] = 1;
                keyfifoend = (keyfifoend + 2) & (KEYFIFOSIZ - 1);
            }
            /* Guarantee the press stays visible to the game's per-frame
             * keystatus poll even for a very fast tap whose down+up both
             * arrive in the same drain pass. Hold for MIN_HOLD_FRAMES
             * handleevents() calls, then honor a deferred release. */
            g_holdframes[code] = MIN_HOLD_FRAMES;
            g_pendingup[code] = 0;
        } else {
            if (OSD_HandleKey(code, 0) == 0) continue;
            if (g_holdframes[code] > 0) {
                g_pendingup[code] = 1;      /* defer until min-hold expires */
            } else {
                keystatus[code] = 0;
                keyfifo[keyfifoend] = code;
                keyfifo[(keyfifoend + 1) & (KEYFIFOSIZ - 1)] = 0;
                keyfifoend = (keyfifoend + 2) & (KEYFIFOSIZ - 1);
            }
        }
    }
    pthread_mutex_unlock(&in_mx);

    /* Age out minimum-hold timers and apply any deferred releases. */
    for (int c = 0; c < 256; c++) {
        if (g_holdframes[c] > 0) {
            if (--g_holdframes[c] == 0 && g_pendingup[c]) {
                g_pendingup[c] = 0;
                keystatus[c] = 0;
                keyfifo[keyfifoend] = c;
                keyfifo[(keyfifoend + 1) & (KEYFIFOSIZ - 1)] = 0;
                keyfifoend = (keyfifoend + 2) & (KEYFIFOSIZ - 1);
            }
        }
    }

    sampletimer();
    return 0;
}
