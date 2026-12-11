//
// Android OPL backend public hook. Called by the AAudio mix callback to
// mix OPL music into the output buffer (stereo interleaved int16).
//

#ifndef OPL_ANDROID_H
#define OPL_ANDROID_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// Mix OPL music into `stream` (stereo int16, already holding SFX) for
// `nframes` frames. Safe to call before the OPL module is initialized
// (it does nothing then).
void OPL_Android_FillBuffer(int16_t *stream, int nframes);

#ifdef __cplusplus
}
#endif

#endif /* OPL_ANDROID_H */
