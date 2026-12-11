// Stub vazio: o i_sound.c inclui <SDL_mixer.h> sob FEATURE_SOUND, mas nao usa
// nenhum simbolo SDL (a parte SDL vive no i_sdlsound.c, que e excluido do build).
// Este stub so satisfaz o #include; a saida de audio e feita via AAudio
// (i_androidsound.c).
