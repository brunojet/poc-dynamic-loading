// Módulo de SOM (efeitos) para Android via AAudio, SEM SDL. Substitui o
// i_dummysound.c: implementa DG_sound_module com mixagem própria de 16 canais
// e saída por AAudio. A MÚSICA (DG_music_module) é um no-op SEGURO (fica muda)
// — MIDI/OPL é follow-up. Requer -DFEATURE_SOUND (senão o i_sound.c nem monta
// o sound_modules[]) e -laaudio.
//
// Carga do lump DMX (igual ao i_sdlsound.c): header 8 bytes
//   [0]=0x03 [1]=0x00  [2..3]=samplerate LE16  [4..7]=length LE32
// o DMX ainda pula 16 bytes no início e no fim do bloco de amostras.
// Amostras: 8-bit unsigned mono -> convertidas p/ 16-bit signed no rate do
// device (mixer_freq) com reamostragem linear simples.

#include <aaudio/AAudio.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>

#include "doomtype.h"
#include "i_sound.h"
#include "w_wad.h"
#include "z_zone.h"
#include "deh_str.h"
#include "m_misc.h"

#define LOGS(...) __android_log_print(ANDROID_LOG_INFO, "doomsnd", __VA_ARGS__)
#define NUM_CHANNELS 16

typedef struct { int16_t *data; int len; } cached_sfx_t;

typedef struct {
    const int16_t *data;
    int len;
    int pos;
    int left;   // ganho 0..255
    int right;  // ganho 0..255
    int active;
} chan_t;

// Config vars que viviam no i_sdlsound.c (excluído). O i_sound.c as liga via
// M_BindVariable sob FEATURE_SOUND. Não usamos libsamplerate (reamostragem é
// linear aqui), mas os símbolos precisam existir p/ o link.
int use_libsamplerate = 0;
float libsamplerate_scale = 0.65f;

static boolean use_sfx_prefix;
static boolean sound_initialized = false;
static int mixer_freq = 44100;

static AAudioStream *stream = NULL;
static chan_t chans[NUM_CHANNELS];
static pthread_mutex_t snd_lock = PTHREAD_MUTEX_INITIALIZER;

// ------- callback de mixagem (roda na thread de áudio do AAudio) -------
static aaudio_data_callback_result_t mix_cb(AAudioStream *s, void *ud,
                                            void *audioData, int32_t numFrames) {
    (void) s; (void) ud;
    int16_t *out = (int16_t *) audioData;
    pthread_mutex_lock(&snd_lock);
    for (int f = 0; f < numFrames; ++f) {
        int l = 0, r = 0;
        for (int c = 0; c < NUM_CHANNELS; ++c) {
            chan_t *ch = &chans[c];
            if (!ch->active) continue;
            int sample = ch->data[ch->pos];
            l += (sample * ch->left) / 255;
            r += (sample * ch->right) / 255;
            if (++ch->pos >= ch->len) ch->active = 0;
        }
        if (l > 32767) l = 32767; else if (l < -32768) l = -32768;
        if (r > 32767) r = 32767; else if (r < -32768) r = -32768;
        out[f * 2]     = (int16_t) l;
        out[f * 2 + 1] = (int16_t) r;
    }
    pthread_mutex_unlock(&snd_lock);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

// ------- helpers -------
static void set_pan(int vol, int sep, int *left, int *right) {
    int l = ((254 - sep) * vol) / 127;
    int r = ((sep) * vol) / 127;
    if (l < 0) l = 0; else if (l > 255) l = 255;
    if (r < 0) r = 0; else if (r > 255) r = 255;
    *left = l; *right = r;
}

static void GetSfxLumpName(sfxinfo_t *sfx, char *buf, size_t n) {
    if (sfx->link != NULL) sfx = sfx->link;
    if (use_sfx_prefix) M_snprintf(buf, n, "ds%s", DEH_String(sfx->name));
    else M_StringCopy(buf, DEH_String(sfx->name), n);
}

// Carrega e converte o lump; guarda em sfxinfo->driver_data (carga preguiçosa).
static cached_sfx_t *cache_sfx(sfxinfo_t *sfxinfo) {
    if (sfxinfo->driver_data) return (cached_sfx_t *) sfxinfo->driver_data;

    int lumpnum = sfxinfo->lumpnum;
    if (lumpnum < 0) return NULL;

    byte *lump = W_CacheLumpNum(lumpnum, PU_STATIC);
    unsigned int lumplen = W_LumpLength(lumpnum);
    if (lumplen < 8 || lump[0] != 0x03 || lump[1] != 0x00) {
        W_ReleaseLumpNum(lumpnum);
        return NULL;
    }
    int samplerate = (lump[3] << 8) | lump[2];
    unsigned int length = ((unsigned) lump[7] << 24) | ((unsigned) lump[6] << 16)
                        | ((unsigned) lump[5] << 8) | (unsigned) lump[4];
    if (length > lumplen - 8 || length <= 48) {
        W_ReleaseLumpNum(lumpnum);
        return NULL;
    }
    // DMX pula 16 bytes no início e no fim do bloco de amostras.
    byte *samples = lump + 8 + 16;
    length -= 32;
    if (samplerate <= 0) samplerate = 11025;

    uint32_t outlen = (uint32_t) (((uint64_t) length * mixer_freq) / samplerate);
    if (outlen == 0) { W_ReleaseLumpNum(lumpnum); return NULL; }

    int16_t *out = (int16_t *) malloc((size_t) outlen * sizeof(int16_t));
    if (!out) { W_ReleaseLumpNum(lumpnum); return NULL; }

    int ratio = (int) (((uint64_t) length << 8) / outlen);
    for (uint32_t i = 0; i < outlen; ++i) {
        int src = (int) ((i * (uint64_t) ratio) >> 8);
        if (src >= (int) length) src = (int) length - 1;
        int s = (samples[src] * 257) - 32768;  // 8-bit unsigned -> 16-bit signed
        out[i] = (int16_t) s;
    }
    W_ReleaseLumpNum(lumpnum);

    cached_sfx_t *c = (cached_sfx_t *) malloc(sizeof(cached_sfx_t));
    c->data = out;
    c->len = (int) outlen;
    sfxinfo->driver_data = c;
    return c;
}

// ------- callbacks do sound_module_t -------
static boolean I_AND_Init(boolean sfx_prefix) {
    use_sfx_prefix = sfx_prefix;
    memset(chans, 0, sizeof(chans));

    AAudioStreamBuilder *b = NULL;
    if (AAudio_createStreamBuilder(&b) != AAUDIO_OK || !b) return false;
    AAudioStreamBuilder_setDirection(b, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setFormat(b, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setChannelCount(b, 2);
    AAudioStreamBuilder_setSampleRate(b, 44100);
    AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setDataCallback(b, mix_cb, NULL);

    aaudio_result_t res = AAudioStreamBuilder_openStream(b, &stream);
    AAudioStreamBuilder_delete(b);
    if (res != AAUDIO_OK || !stream) { LOGS("AAudio open falhou: %d", res); return false; }

    mixer_freq = AAudioStream_getSampleRate(stream);
    if (mixer_freq <= 0) mixer_freq = 44100;
    AAudioStream_requestStart(stream);
    sound_initialized = true;
    LOGS("AAudio ok, rate=%d ch=2 i16", mixer_freq);
    return true;
}

static void I_AND_Shutdown(void) {
    if (stream) {
        AAudioStream_requestStop(stream);
        AAudioStream_close(stream);
        stream = NULL;
    }
    sound_initialized = false;
}

static int I_AND_GetSfxLumpNum(sfxinfo_t *sfx) {
    char buf[9];
    GetSfxLumpName(sfx, buf, sizeof(buf));
    return W_GetNumForName(buf);
}

static void I_AND_Update(void) {}

static void I_AND_UpdateSoundParams(int channel, int vol, int sep) {
    if (!sound_initialized || channel < 0 || channel >= NUM_CHANNELS) return;
    int l, r; set_pan(vol, sep, &l, &r);
    pthread_mutex_lock(&snd_lock);
    chans[channel].left = l;
    chans[channel].right = r;
    pthread_mutex_unlock(&snd_lock);
}

static int I_AND_StartSound(sfxinfo_t *sfxinfo, int channel, int vol, int sep) {
    if (!sound_initialized || channel < 0 || channel >= NUM_CHANNELS) return -1;
    cached_sfx_t *c = cache_sfx(sfxinfo);
    if (!c) return -1;
    int l, r; set_pan(vol, sep, &l, &r);
    pthread_mutex_lock(&snd_lock);
    chans[channel].data = c->data;
    chans[channel].len = c->len;
    chans[channel].pos = 0;
    chans[channel].left = l;
    chans[channel].right = r;
    chans[channel].active = 1;
    pthread_mutex_unlock(&snd_lock);
    return channel;
}

static void I_AND_StopSound(int channel) {
    if (channel < 0 || channel >= NUM_CHANNELS) return;
    pthread_mutex_lock(&snd_lock);
    chans[channel].active = 0;
    pthread_mutex_unlock(&snd_lock);
}

static boolean I_AND_SoundIsPlaying(int channel) {
    if (channel < 0 || channel >= NUM_CHANNELS) return false;
    return chans[channel].active ? true : false;
}

static void I_AND_CacheSounds(sfxinfo_t *sounds, int num) {
    (void) sounds; (void) num;  // carga preguiçosa no StartSound já resolve
}

static snddevice_t sfx_devices[] = {
    SNDDEVICE_SB, SNDDEVICE_PAS, SNDDEVICE_GUS,
    SNDDEVICE_WAVEBLASTER, SNDDEVICE_SOUNDCANVAS, SNDDEVICE_AWE32,
};

sound_module_t DG_sound_module = {
    sfx_devices,
    sizeof(sfx_devices) / sizeof(*sfx_devices),
    I_AND_Init,
    I_AND_Shutdown,
    I_AND_GetSfxLumpNum,
    I_AND_Update,
    I_AND_UpdateSoundParams,
    I_AND_StartSound,
    I_AND_StopSound,
    I_AND_SoundIsPlaying,
    I_AND_CacheSounds,
};

// ------- música: no-op SEGURO (fica muda). Todas as funções existem para
// não haver chamada a ponteiro nulo em I_InitMusic/I_SetMusicVolume/etc. -------
static boolean Mus_Init(void) { return true; }
static void Mus_Shutdown(void) {}
static void Mus_SetVolume(int v) { (void) v; }
static void Mus_Pause(void) {}
static void Mus_Resume(void) {}
static void *Mus_Register(void *d, int l) { (void) d; (void) l; return NULL; }
static void Mus_Unregister(void *h) { (void) h; }
static void Mus_Play(void *h, boolean loop) { (void) h; (void) loop; }
static void Mus_Stop(void) {}
static boolean Mus_Playing(void) { return false; }

music_module_t DG_music_module = {
    NULL, 0,
    Mus_Init,
    Mus_Shutdown,
    Mus_SetVolume,
    Mus_Pause,
    Mus_Resume,
    Mus_Register,
    Mus_Unregister,
    Mus_Play,
    Mus_Stop,
    Mus_Playing,
    NULL,  // Poll (é null-checked no i_sound.c)
};
