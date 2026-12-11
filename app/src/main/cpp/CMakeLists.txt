cmake_minimum_required(VERSION 3.22.1)
project(doomgeneric C)

# Você clona o doomgeneric para cá (veja o README):
#   app/src/main/cpp/doomgeneric/*.c   (as fontes do motor)
set(DG ${CMAKE_SOURCE_DIR}/doomgeneric)

file(GLOB DG_SRC ${DG}/*.c)

# Remove:
#  - os "mains" de plataforma (doomgeneric_sdl.c, _xlib.c, _allegro.c, ...)
#  - os backends de áudio SDL (i_sdlsound.c, i_sdlmusic.c) -> precisam de SDL.h
#  - os backends de áudio Allegro (i_allegrosound.c, i_allegromusic.c) -> dup. de DG_sound_module
# Nós fornecemos a camada DG_* + JNI (doomgeneric_android.c) e som mudo (i_dummysound.c).
list(FILTER DG_SRC EXCLUDE REGEX ".*/(doomgeneric_[a-z]+|i_sdl[a-z]*|i_allegro[a-z]*)\\.c$")

# Música OPL3 autêntica (portada do chocolate-doom, ver music/): emulador
# Nuked-OPL3 (opl3.c), lib opl (opl.c/opl_queue.c), driver sem SDL
# (opl_android.c), parser MIDI (midifile.c) e o player MUS/MIDI (i_oplmusic.c).
# mus2mid.c já vem no doomgeneric. i_sdlmusic/i_allegromusic ficam excluídos.
set(MUSIC ${CMAKE_SOURCE_DIR}/music)
set(MUSIC_SRC
    ${MUSIC}/opl3.c
    ${MUSIC}/opl.c
    ${MUSIC}/opl_queue.c
    ${MUSIC}/opl_android.c
    ${MUSIC}/midifile.c
    ${MUSIC}/i_oplmusic.c)

add_library(doomgeneric SHARED
    ${DG_SRC}
    ${MUSIC_SRC}
    ${CMAKE_SOURCE_DIR}/doomgeneric_android.c
    ${CMAKE_SOURCE_DIR}/i_androidsound.c)

# ${DG} = fontes do motor; compat/ = stub vazio de SDL_mixer.h; music/ = OPL.
target_include_directories(doomgeneric PRIVATE ${DG} ${CMAKE_SOURCE_DIR}/compat ${MUSIC})

# Fonte do Doom é de 1993 — silencia warnings e usa caminhos POSIX.
# FEATURE_SOUND liga o subsistema de SFX (senão o i_sound.c nem monta o
# sound_modules[] e o som fica off no compile). O backend é i_androidsound.c.
# OPL_WF_TABLE_RUNTIME: Nuked-OPL3 gera a tabela de forma de onda em runtime
# (dispensa o wf_rom.h, que não vendorizamos).
target_compile_options(doomgeneric PRIVATE -w -O2 -DNORMALUNIX -DLINUX -DFEATURE_SOUND -DOPL_WF_TABLE_RUNTIME)

# aaudio: saída de áudio nativa (API 26+). log/android/m já usados.
target_link_libraries(doomgeneric log android m aaudio)
