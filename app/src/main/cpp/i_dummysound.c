// Módulo de som/música MUDO para o build Android (sem SDL/Allegro).
// Com num_sound_devices = 0, o i_sound.c nunca seleciona estes módulos,
// então todo o subsistema de áudio vira no-op. Zero dependências externas.

#include "doomtype.h"
#include "i_sound.h"

sound_module_t DG_sound_module = {0};
music_module_t DG_music_module = {0};
