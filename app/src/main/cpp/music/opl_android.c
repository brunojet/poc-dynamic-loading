//
// OPL backend for Android: software Nuked-OPL3 emulation driven by the
// app's own AAudio mix callback (no SDL). Ported from chocolate-doom's
// opl_sdl.c (GPLv2), with SDL replaced by pthreads and the audio output
// replaced by OPL_Android_FillBuffer(), which the AAudio callback calls
// to mix OPL music into the output buffer already holding the SFX.
//

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <pthread.h>

#include "opl3.h"
#include "opl.h"
#include "opl_internal.h"
#include "opl_queue.h"
#include "opl_android.h"

#define MAX_SOUND_SLICE_TIME 100 /* ms */

typedef struct
{
    unsigned int rate;        // Number of times the timer is advanced per sec.
    unsigned int enabled;     // Non-zero if timer is enabled.
    unsigned int value;       // Last value that was set.
    uint64_t expire_time;     // Calculated time that timer will expire.
} opl_timer_t;

// When the callback mutex is locked using OPL_Lock, callback functions
// are not invoked.
static pthread_mutex_t callback_mutex = PTHREAD_MUTEX_INITIALIZER;

// Queue of callbacks waiting to be invoked.
static opl_callback_queue_t *callback_queue;

// Mutex used to control access to the callback queue.
static pthread_mutex_t callback_queue_mutex = PTHREAD_MUTEX_INITIALIZER;

// Current time, in us since startup:
static uint64_t current_time;

// If non-zero, playback is currently paused.
static int opl_android_paused;

// Time offset (in us) due to the fact that callbacks were previously paused.
static uint64_t pause_offset;

// OPL software emulator structure.
static opl3_chip opl_chip;
static int opl_opl3mode;

// Temporary mixing buffer used by the mixing callback.
static int16_t *mix_buffer = NULL;

// Register number that was written.
static int register_num = 0;

// Timers; DBOPL does not do timer stuff itself.
static opl_timer_t timer1 = { 12500, 0, 0, 0 };
static opl_timer_t timer2 = { 3125, 0, 0, 0 };

// Mixing parameters (software emulation only, always stereo S16).
static int mixing_freq;

static int android_initialized = 0;

// Advance time by the specified number of samples, invoking any
// callback functions as appropriate.
static void AdvanceTime(unsigned int nsamples)
{
    opl_callback_t callback;
    void *callback_data;
    uint64_t us;

    pthread_mutex_lock(&callback_queue_mutex);

    // Advance time.
    us = ((uint64_t) nsamples * OPL_SECOND) / mixing_freq;
    current_time += us;

    if (opl_android_paused)
    {
        pause_offset += us;
    }

    // Are there callbacks to invoke now?  Keep invoking them
    // until there are no more left.
    while (!OPL_Queue_IsEmpty(callback_queue)
        && current_time >= OPL_Queue_Peek(callback_queue) + pause_offset)
    {
        if (!OPL_Queue_Pop(callback_queue, &callback, &callback_data))
        {
            break;
        }

        // Must hold callback_mutex when invoking the callback (so the
        // control thread can use OPL_Lock to block callbacks), but must
        // NOT hold callback_queue_mutex (the callback may schedule more).
        pthread_mutex_unlock(&callback_queue_mutex);

        pthread_mutex_lock(&callback_mutex);
        callback(callback_data);
        pthread_mutex_unlock(&callback_mutex);

        pthread_mutex_lock(&callback_queue_mutex);
    }

    pthread_mutex_unlock(&callback_queue_mutex);
}

// Render OPL output for nsamples frames and ADD (clamped) into buffer.
static void FillBuffer(int16_t *buffer, unsigned int nsamples)
{
    unsigned int i, total;

    if (nsamples >= (unsigned int) mixing_freq)
    {
        nsamples = mixing_freq - 1;
    }

    // OPL output generated into temp buffer, then summed with clamping.
    OPL3_GenerateStream(&opl_chip, mix_buffer, nsamples);

    total = nsamples * 2; // stereo
    for (i = 0; i < total; ++i)
    {
        int v = (int) buffer[i] + (int) mix_buffer[i];
        if (v > 32767) v = 32767;
        else if (v < -32768) v = -32768;
        buffer[i] = (int16_t) v;
    }
}

// Called from the AAudio mix callback: mix OPL music into `stream`
// (stereo interleaved int16, already containing SFX) for nframes frames.
void OPL_Android_FillBuffer(int16_t *stream, int nframes)
{
    unsigned int filled, buffer_samples;

    if (!android_initialized || mix_buffer == NULL)
    {
        return;
    }

    filled = 0;
    buffer_samples = (unsigned int) nframes;

    while (filled < buffer_samples)
    {
        uint64_t next_callback_time;
        uint64_t nsamples;

        pthread_mutex_lock(&callback_queue_mutex);

        if (opl_android_paused || OPL_Queue_IsEmpty(callback_queue))
        {
            nsamples = buffer_samples - filled;
        }
        else
        {
            next_callback_time = OPL_Queue_Peek(callback_queue) + pause_offset;

            nsamples = (next_callback_time - current_time) * mixing_freq;
            nsamples = (nsamples + OPL_SECOND - 1) / OPL_SECOND;

            if (nsamples > buffer_samples - filled)
            {
                nsamples = buffer_samples - filled;
            }
        }

        pthread_mutex_unlock(&callback_queue_mutex);

        FillBuffer(stream + filled * 2, (unsigned int) nsamples);
        filled += nsamples;

        AdvanceTime((unsigned int) nsamples);
    }
}

static int OPL_Android_Init(unsigned int port_base)
{
    opl_android_paused = 0;
    pause_offset = 0;

    callback_queue = OPL_Queue_Create();
    current_time = 0;

    mixing_freq = (int) opl_sample_rate;
    if (mixing_freq <= 0)
    {
        mixing_freq = 44100;
    }

    // Mix buffer: one second, stereo 16-bit.
    mix_buffer = malloc((size_t) mixing_freq * 2 * sizeof(int16_t));
    if (mix_buffer == NULL)
    {
        OPL_Queue_Destroy(callback_queue);
        return 0;
    }

    OPL3_Reset(&opl_chip, mixing_freq);
    opl_opl3mode = 0;

    android_initialized = 1;

    return 1;
}

static void OPL_Android_Shutdown(void)
{
    android_initialized = 0;

    if (callback_queue != NULL)
    {
        OPL_Queue_Destroy(callback_queue);
        callback_queue = NULL;
    }
    if (mix_buffer != NULL)
    {
        free(mix_buffer);
        mix_buffer = NULL;
    }
}

static unsigned int OPL_Android_PortRead(opl_port_t port)
{
    unsigned int result = 0;

    if (port == OPL_REGISTER_PORT_OPL3)
    {
        return 0xff;
    }

    if (timer1.enabled && current_time > timer1.expire_time)
    {
        result |= 0x80;   // Either have expired
        result |= 0x40;   // Timer 1 has expired
    }

    if (timer2.enabled && current_time > timer2.expire_time)
    {
        result |= 0x80;   // Either have expired
        result |= 0x20;   // Timer 2 has expired
    }

    return result;
}

static void OPLTimer_CalculateEndTime(opl_timer_t *timer)
{
    int tics;

    if (timer->enabled)
    {
        tics = 0x100 - timer->value;
        timer->expire_time = current_time
                           + ((uint64_t) tics * OPL_SECOND) / timer->rate;
    }
}

static void WriteRegister(unsigned int reg_num, unsigned int value)
{
    switch (reg_num)
    {
        case OPL_REG_TIMER1:
            timer1.value = value;
            OPLTimer_CalculateEndTime(&timer1);
            break;

        case OPL_REG_TIMER2:
            timer2.value = value;
            OPLTimer_CalculateEndTime(&timer2);
            break;

        case OPL_REG_TIMER_CTRL:
            if (value & 0x80)
            {
                timer1.enabled = 0;
                timer2.enabled = 0;
            }
            else
            {
                if ((value & 0x40) == 0)
                {
                    timer1.enabled = (value & 0x01) != 0;
                    OPLTimer_CalculateEndTime(&timer1);
                }

                if ((value & 0x20) == 0)
                {
                    timer2.enabled = (value & 0x02) != 0;
                    OPLTimer_CalculateEndTime(&timer2);
                }
            }
            break;

        case OPL_REG_NEW:
            opl_opl3mode = value & 0x01;
            // fall through

        default:
            OPL3_WriteRegBuffered(&opl_chip, (uint16_t) reg_num,
                                  (uint8_t) value);
            break;
    }
}

static void OPL_Android_PortWrite(opl_port_t port, unsigned int value)
{
    if (port == OPL_REGISTER_PORT)
    {
        register_num = value;
    }
    else if (port == OPL_REGISTER_PORT_OPL3)
    {
        register_num = value | 0x100;
    }
    else if (port == OPL_DATA_PORT)
    {
        WriteRegister(register_num, value);
    }
}

static void OPL_Android_SetCallback(uint64_t us, opl_callback_t callback,
                                    void *data)
{
    pthread_mutex_lock(&callback_queue_mutex);
    OPL_Queue_Push(callback_queue, callback, data,
                   current_time - pause_offset + us);
    pthread_mutex_unlock(&callback_queue_mutex);
}

static void OPL_Android_ClearCallbacks(void)
{
    pthread_mutex_lock(&callback_queue_mutex);
    OPL_Queue_Clear(callback_queue);
    pthread_mutex_unlock(&callback_queue_mutex);
}

static void OPL_Android_Lock(void)
{
    pthread_mutex_lock(&callback_mutex);
}

static void OPL_Android_Unlock(void)
{
    pthread_mutex_unlock(&callback_mutex);
}

static void OPL_Android_SetPaused(int paused)
{
    opl_android_paused = paused;
}

static void OPL_Android_AdjustCallbacks(float factor)
{
    pthread_mutex_lock(&callback_queue_mutex);
    OPL_Queue_AdjustCallbacks(callback_queue, current_time, factor);
    pthread_mutex_unlock(&callback_queue_mutex);
}

opl_driver_t opl_android_driver =
{
    "Android",
    OPL_Android_Init,
    OPL_Android_Shutdown,
    OPL_Android_PortRead,
    OPL_Android_PortWrite,
    OPL_Android_SetCallback,
    OPL_Android_ClearCallbacks,
    OPL_Android_Lock,
    OPL_Android_Unlock,
    OPL_Android_SetPaused,
    OPL_Android_AdjustCallbacks,
};
