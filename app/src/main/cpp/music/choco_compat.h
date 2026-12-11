//
// Compat shim: os fontes de música vêm do chocolate-doom atual, mas o
// doomgeneric é uma base mais antiga cujos headers não trazem alguns
// utilitários que midifile.c / i_oplmusic.c esperam. Definimos aqui o
// mínimo necessário. Android é sempre little-endian (arm/arm64/x86_64).
//

#ifndef CHOCO_COMPAT_H
#define CHOCO_COMPAT_H

#include <stdlib.h>
#include <stdint.h>
#include <stdio.h>

// Macro de struct "packed" (chocolate atual). doomgeneric só define PACKEDATTR.
#ifndef PACKED_STRUCT
  #if defined(__GNUC__) || defined(__clang__)
    #define PACKED_STRUCT(definition) struct __attribute__((packed)) definition
  #else
    #define PACKED_STRUCT(definition) struct definition
  #endif
#endif

// SDL big-endian swaps usados pelo midifile.c (MIDI é big-endian).
// Host little-endian => basta trocar os bytes.
#ifndef SDL_SwapBE32
  #define SDL_SwapBE32(X) __builtin_bswap32((uint32_t)(X))
#endif
#ifndef SDL_SwapBE16
  #define SDL_SwapBE16(X) __builtin_bswap16((uint16_t)(X))
#endif

// I_Realloc do chocolate (aborta em falha); aqui um realloc simples basta.
static inline void *I_Realloc(void *ptr, size_t size)
{
    return realloc(ptr, size);
}

// M_fopen / M_remove do chocolate atual (wrappers UTF-8 no Windows). Usados
// só em caminhos de dump/arquivo temporário; no Android, fopen/remove bastam.
static inline FILE *M_fopen(const char *filename, const char *mode)
{
    return fopen(filename, mode);
}

static inline int M_remove(const char *path)
{
    return remove(path);
}

// Enum de versão do driver OPL (no chocolate atual vive no i_sound.h).
// doomgeneric não chama I_SetOPLDriverVer, então o default opl_doom_1_9
// permanece — comportamento igual ao Doom 1.9.
typedef enum
{
    opl_doom1_1_666,
    opl_doom2_1_666,
    opl_doom_1_9,
} opl_driver_ver_t;

void I_SetOPLDriverVer(opl_driver_ver_t ver);

#endif /* CHOCO_COMPAT_H */
