cmake_minimum_required(VERSION 3.22.1)
project(doomgeneric C)

# Você clona o doomgeneric para cá (veja o README):
#   app/src/main/cpp/doomgeneric/*.c   (as fontes do motor)
set(DG ${CMAKE_SOURCE_DIR}/doomgeneric)

file(GLOB DG_SRC ${DG}/*.c)

# Remove os "mains" de plataforma que o repo traz (doomgeneric_sdl.c,
# doomgeneric_xlib.c, doomgeneric_allegro.c, ...). Nós fornecemos a nossa
# camada DG_* + JNI em doomgeneric_android.c.
list(FILTER DG_SRC EXCLUDE REGEX ".*/doomgeneric_[a-z]+\\.c$")

add_library(doomgeneric SHARED
    ${DG_SRC}
    ${CMAKE_SOURCE_DIR}/doomgeneric_android.c)

target_include_directories(doomgeneric PRIVATE ${DG})

# Fonte do Doom é de 1993 — silencia warnings e usa caminhos POSIX.
target_compile_options(doomgeneric PRIVATE -w -O2 -DNORMALUNIX -DLINUX)

target_link_libraries(doomgeneric log android m)
