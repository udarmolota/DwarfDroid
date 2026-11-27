// Standalone entry point for the exec'd box64+RimWorld process.
//
// Built as libdwarfdroid_exec.so (the "lib*.so" name is the Android packaging
// trick that gets a real ELF EXECUTABLE extracted into the app's
// nativeLibraryDir with exec permission).  The Java launcher exec()s this
// instead of doing the in-process fork — a fresh process gives box64 a clean
// address space (RimWorld's fixed 0x021a9000 is free, no ART heap → NO fork)
// AND a fresh binder ProcessState, so the GPU context can be created+used in
// one never-forked process (fixes the GPU-after-fork crash).
//
// Usage:  libdwarfdroid_exec.so <game_dir> <lib_dir> [extra RimWorld args...]
// Env (set by the launcher, inherited): BOX64_LD_LIBRARY_PATH, DWARFDROID_RENDERER,
//   GALLIUM_DRIVER, MESA_*, SDL_DYNAMIC_API, BOX64_LIBGL, etc.

#include <stdio.h>
#include <dlfcn.h>
#include "dwarfdroid.h"

int main(int argc, char** argv) {
    if (argc < 3) {
        fprintf(stderr, "usage: %s <game_dir> <lib_dir> [args...]\n",
                argc > 0 ? argv[0] : "dwarfdroid_exec");
        return 2;
    }
    const char* game_dir = argv[1];
    const char* lib_dir  = argv[2];
    int          gargc   = argc - 3;
    const char** gargv   = (const char**)(argv + 3);

    // In the JNI app, DwarfDroidApplication calls System.loadLibrary("dwarfdroidlinker"),
    // which puts libdwarfdroidlinker.so in the DEFAULT linker namespace so that
    // launch_rimworld_elf()'s dlopen(RTLD_NOLOAD) can find it (load_linker_hook
    // separately loads it into the isolated dwarfdroid_ns).  This exec'd process has
    // no Application, so do the default-namespace load here ourselves.
    void* linker = dlopen("libdwarfdroidlinker.so", RTLD_NOW | RTLD_GLOBAL);
    if (!linker) {
        fprintf(stderr, "dwarfdroid_exec: failed to load libdwarfdroidlinker.so: %s\n", dlerror());
        return 3;
    }

    // Sound: the game's FMOD outputs through ALSA, and libasoundshim.so is our ALSA on top of
    // AAudio (its soname is libasound.so.2). In the app process GameLauncher loads it with
    // System.loadLibrary; this process has to do it itself, and before box64's linker namespace
    // is created (dwarfdroid_run_standalone), because the namespace takes over the libraries
    // loaded so far - that is how box64's dlopen("libasound.so.2") finds it. Without it the
    // game runs silent.
    if (!dlopen("libasoundshim.so", RTLD_NOW | RTLD_GLOBAL))
        fprintf(stderr, "dwarfdroid_exec: no sound, libasoundshim.so did not load: %s\n", dlerror());

    return dwarfdroid_run_standalone(game_dir, lib_dir, gargc, gargv);
}
