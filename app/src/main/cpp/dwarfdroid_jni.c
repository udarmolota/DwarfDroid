#include <jni.h>
#include "dwarfdroid.h"
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <dlfcn.h>
#include <libgen.h>
#include <unistd.h>
#include <sys/wait.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include "logger.h"

#include <signal.h>
#include <stdatomic.h>

extern char** environ;

#define LOG_TAG "dwarfdroid-jni"

// The game process started by execStandaloneGame, 0 when there is none.
static atomic_int g_game_pid = 0;

// Launch the standalone box64+RimWorld binary (libdwarfdroid_exec.so) as a FRESH
// process via fork()+execve().  execve wipes the ART heap → clean address space
// (RimWorld's fixed 0x021a9000 is free → box64 needs NO internal fork) and the
// new process gets a FRESH binder ProcessState → GPU context can be created+used
// without fork (fixes the GPU-after-fork crash).  execve inherits `environ`,
// which already has all the Os.setenv() box64/renderer vars from GameLauncher.
// The binary lives next to libdwarfdroid.so in nativeLibraryDir (resolved via
// dladdr; requires android:extractNativeLibs="true" so it's on disk + exec'able).
JNIEXPORT jint JNICALL
Java_com_dwarfdroid_GameLauncher_execStandaloneGame(
        JNIEnv* env, jobject clazz,
        jstring j_game_dir, jstring j_lib_dir, jstring j_extra_arg)
{
    const char* game_dir = (*env)->GetStringUTFChars(env, j_game_dir, NULL);
    const char* lib_dir  = (*env)->GetStringUTFChars(env, j_lib_dir, NULL);
    const char* extra    = j_extra_arg ? (*env)->GetStringUTFChars(env, j_extra_arg, NULL) : NULL;

    // Resolve nativeLibraryDir from our own .so path.
    char self_copy[4096] = {0};
    Dl_info info;
    if (dladdr((void*)&Java_com_dwarfdroid_GameLauncher_execStandaloneGame, &info) && info.dli_fname) {
        strncpy(self_copy, info.dli_fname, sizeof(self_copy) - 1);
    }
    char* native_lib_dir = dirname(self_copy);   // mutates self_copy, returns dir
    char bin[4096];
    snprintf(bin, sizeof(bin), "%s/libdwarfdroid_exec.so", native_lib_dir);

    LOGI("execStandaloneGame: bin=%s game=%s lib=%s extra=%s LD=%s",
         bin, game_dir, lib_dir, extra ? extra : "(none)", native_lib_dir);

    // The game process has no Surface. It writes its frames into shared memory
    // (dwarfdroid_shared.h) and a thread here shows them. Created before the fork so
    // that the child inherits the descriptor and DWARFDROID_SHM_FD.
    if (dwarfdroid_shared_create() >= 0)
        dwarfdroid_presenter_start();
    else
        LOGE("execStandaloneGame: no shared frame memory - the game will run without a picture");

    jint code = -1;
    pid_t pid = fork();
    if (pid == 0) {
        // child → execve immediately (no binder/GPU touched before exec)
        setenv("LD_LIBRARY_PATH", native_lib_dir, 1);
        char* argv[6];
        int n = 0;
        argv[n++] = bin;
        argv[n++] = (char*)game_dir;
        argv[n++] = (char*)lib_dir;
        if (extra) argv[n++] = (char*)extra;
        argv[n] = NULL;
        execve(bin, argv, environ);
        _exit(127);   // execve failed
    } else if (pid > 0) {
        int status = 0;
        atomic_store(&g_game_pid, (int)pid);
        waitpid(pid, &status, 0);
        atomic_store(&g_game_pid, 0);
        if (WIFEXITED(status)) {
            code = WEXITSTATUS(status);
            LOGI("execStandaloneGame: child pid=%d exited code=%d", (int)pid, code);
        } else if (WIFSIGNALED(status)) {
            LOGI("execStandaloneGame: child pid=%d killed by signal %d", (int)pid, WTERMSIG(status));
        }
    } else {
        LOGE("execStandaloneGame: fork failed: %s", strerror(errno));
    }

    dwarfdroid_presenter_stop();
    dwarfdroid_shared_destroy();

    (*env)->ReleaseStringUTFChars(env, j_game_dir, game_dir);
    (*env)->ReleaseStringUTFChars(env, j_lib_dir, lib_dir);
    if (extra) (*env)->ReleaseStringUTFChars(env, j_extra_arg, extra);
    return code;
}

// Stop the game process, if one is running. Called when the game screen goes away:
// the game is a process of its own and would otherwise go on without a screen.
// SIGKILL, because the game ignores SIGTERM.
JNIEXPORT void JNICALL
Java_com_dwarfdroid_GameLauncher_killStandaloneGame(JNIEnv* env, jclass clazz)
{
    int pid = atomic_load(&g_game_pid);
    if (pid > 0) {
        LOGI("killStandaloneGame: stopping game process %d", pid);
        kill((pid_t)pid, SIGKILL);
    }
}

// Freeze (SIGSTOP) or resume (SIGCONT) the game process, if one is running. Called when the game
// screen leaves or comes back to view: without it the game goes on simulating and drawing in the
// background, heating the phone for nothing. waitpid() in execStandaloneGame is not woken by a
// stop (no WUNTRACED), and SIGKILL from killStandaloneGame still ends a stopped process.
JNIEXPORT void JNICALL
Java_com_dwarfdroid_GameLauncher_setStandaloneGamePaused(JNIEnv* env, jclass clazz, jboolean paused)
{
    int pid = atomic_load(&g_game_pid);
    if (pid <= 0) return;
    if (kill((pid_t)pid, paused ? SIGSTOP : SIGCONT) == 0)
        LOGI("setStandaloneGamePaused: game process %d %s", pid, paused ? "paused" : "resumed");
    else
        LOGE("setStandaloneGamePaused: signal to %d failed: %s", pid, strerror(errno));
}

JNIEXPORT void JNICALL
Java_com_dwarfdroid_GameLauncher_startGame(
        JNIEnv* env, jobject clazz,
        jstring j_game_dir_path,
        jstring j_library_dir_path,
        jobjectArray j_args)
{
    const char* game_dir_path    = (*env)->GetStringUTFChars(env, j_game_dir_path, NULL);
    const char* library_dir_path = (*env)->GetStringUTFChars(env, j_library_dir_path, NULL);

    int argc = (*env)->GetArrayLength(env, j_args);
    char** argv = NULL;
    if (argc > 0) {
        argv = malloc(argc * sizeof(char*));
        for (int i = 0; i < argc; i++) {
            jstring arg_string = (*env)->GetObjectArrayElement(env, j_args, i);
            const char* arg = (*env)->GetStringUTFChars(env, arg_string, NULL);
            argv[i] = strdup(arg);
            (*env)->ReleaseStringUTFChars(env, arg_string, arg);
        }
    }

    dwarfdroid_start_game(game_dir_path, library_dir_path, argc, (const char**)argv);

    (*env)->ReleaseStringUTFChars(env, j_game_dir_path, game_dir_path);
    (*env)->ReleaseStringUTFChars(env, j_library_dir_path, library_dir_path);

    if (argv) {
        for (int i = 0; i < argc; i++) free(argv[i]);
        free(argv);
    }
}

JNIEXPORT jint JNICALL
Java_com_dwarfdroid_GameLauncher_initDwarfDroidWindow(JNIEnv* env, jobject clazz) {
    return dwarfdroid_init();
}

JNIEXPORT void JNICALL
Java_com_dwarfdroid_GameLauncher_destroyDwarfDroidWindow(JNIEnv* env, jobject clazz) {
    dwarfdroid_deinit();
}

JNIEXPORT jint JNICALL
Java_com_dwarfdroid_GameLauncher_setSurface(
        JNIEnv* env, jobject clazz,
        jobject surface, jint width, jint height)
{
    ANativeWindow* wnd = ANativeWindow_fromSurface(env, surface);
    dwarfdroid_surface_init(wnd, width, height);
    return 1;
}

JNIEXPORT void JNICALL
Java_com_dwarfdroid_GameLauncher_destroySurface(JNIEnv* env, jobject clazz) {
    dwarfdroid_surface_deinit();
}

JNIEXPORT jint JNICALL
Java_com_dwarfdroid_GameLauncher_nativeOsmesaSmokeTest(JNIEnv* env, jclass clazz, jstring jpath) {
    const char* path = jpath ? (*env)->GetStringUTFChars(env, jpath, NULL) : NULL;
    int rc = dwarfdroid_osmesa_smoketest(path);
    if (path) (*env)->ReleaseStringUTFChars(env, jpath, path);
    return rc;
}

// --- Phase A input injection (touch → SDL mouse); rd_input_* declared in dwarfdroid.h ---
// action: 0 = move, 1 = down, 2 = up. x,y are game-window pixels (already scaled).
JNIEXPORT void JNICALL
Java_com_dwarfdroid_GameActivity_nativeTouch(JNIEnv* env, jclass clazz,
                                           jint action, jint x, jint y) {
    if (action == 1) {            // DOWN: move there, then press left button
        rd_input_mouse_motion(x, y);
        rd_input_mouse_button(1 /*SDL_BUTTON_LEFT*/, 1, x, y);
    } else if (action == 2) {     // UP: release left button
        rd_input_mouse_button(1, 0, x, y);
    } else {                      // MOVE
        rd_input_mouse_motion(x, y);
    }
}

// Generic button (1=L,2=M,3=R), down=1/0, at (x,y). Moves cursor there first.
JNIEXPORT void JNICALL
Java_com_dwarfdroid_GameActivity_nativeButton(JNIEnv* env, jclass clazz,
                                            jint button, jint down, jint x, jint y) {
    rd_input_mouse_motion(x, y);
    rd_input_mouse_button(button, down, x, y);
}

// Mouse wheel (zoom). Positions the cursor at (x,y) first so RimWorld zooms there.
JNIEXPORT void JNICALL
Java_com_dwarfdroid_GameActivity_nativeScroll(JNIEnv* env, jclass clazz,
                                            jint x, jint y, jint dy) {
    rd_input_mouse_motion(x, y);
    rd_input_mouse_scroll(dy);
}

// Keyboard key (SDL scancode + keycode), down=1/0. For camera pan (WASD) etc.
JNIEXPORT void JNICALL
Java_com_dwarfdroid_GameActivity_nativeKey(JNIEnv* env, jclass clazz,
                                         jint scancode, jint keycode, jint down) {
    rd_input_key(scancode, keycode, down);
}

// Text input (typing) — UTF-8 string from the Android IME keyboard.
JNIEXPORT void JNICALL
Java_com_dwarfdroid_GameActivity_nativeText(JNIEnv* env, jclass clazz, jstring jtext) {
    if (!jtext) return;
    const char* s = (*env)->GetStringUTFChars(env, jtext, NULL);
    if (s) { rd_input_text(s); (*env)->ReleaseStringUTFChars(env, jtext, s); }
}

// FPS overlay: total presented frames so far. The Java overlay reads this once a
// second and shows the delta = true presented FPS.
JNIEXPORT jlong JNICALL
Java_com_dwarfdroid_GameActivity_nativeGetFrameCount(JNIEnv* env, jclass clazz) {
    return (jlong)g_dwarfdroid_frame_count;
}

// Frame-rate cap: 0 = uncapped, else limit presents to this many FPS (pacing in
// dwarfdroid_frame_tick). CPU-bound RimWorld benefits — steadier delivery + CPU
// freed for the tick loop.
extern volatile uint64_t g_dwarfdroid_frame_min_ns;
JNIEXPORT void JNICALL
Java_com_dwarfdroid_GameActivity_nativeSetFpsCap(JNIEnv* env, jclass clazz, jint fps) {
    g_dwarfdroid_frame_min_ns = (fps > 0) ? (1000000000ull / (uint64_t)fps) : 0;
}
