#ifndef DWARFDROID_H
#define DWARFDROID_H

#include <stdint.h>
#include <android/native_window.h>

/* FPS overlay: presented-frame counter, bumped by dwarfdroid_frame_tick() from
 * box64's SDL_GL_SwapWindow (once per present). The Java overlay polls it. */
extern volatile uint64_t g_dwarfdroid_frame_count;
void dwarfdroid_frame_tick(void);

/**
 * Called from JNI before startGame.
 * Reads DWARFDROID_RENDERER env var, initialises surface state.
 */
int dwarfdroid_init();

/**
 * Called from JNI on activity destroy.
 */
void dwarfdroid_deinit();

/**
 * Main entry point: initialise box64 namespace, load linker hook,
 * then exec RimWorldLinux ELF via box64.
 *
 * @param game_dir_path      absolute path to RimWorld instance dir (cwd)
 * @param library_dir_path   colon-separated ARM64 native lib search paths
 * @param argc               count of extra args for RimWorldLinux
 * @param argv               extra args (usually NULL)
 */
void dwarfdroid_start_game(const char* game_dir_path,
                         const char* library_dir_path,
                         int argc,
                         const char** argv);

void dwarfdroid_surface_init(ANativeWindow* wnd, int width, int height);
void dwarfdroid_surface_deinit();

/**
 * Software-renderer smoke test (OSMesa + softpipe). Renders a test frame into a CPU
 * buffer via libOSMesa.so and blits it to the current surface. Proves the CPU GL path
 * works before the box64 SDL interception is wired. Returns 0 on success.
 * @param osmesa_lib_path absolute path to libOSMesa.so (in the deps dir)
 */
int dwarfdroid_osmesa_smoketest(const char* osmesa_lib_path);

/**
 * OSMesa (softpipe) PERSISTENT software-renderer path (Milestone 2). Wired into
 * the game: box64's my2_SDL_GL_* handlers drive these when RD_SOFTPIPE is active.
 * dwarfdroid_init_osmesa() loads libOSMesa + creates a CORE 3.3 context (call once
 * at launch). make_current binds the context + CPU buffer to the calling thread;
 * swap blits the buffer to the surface. The g_osmesa_context / g_osmesa_handle
 * globals are weak-referenced by box64 (wrappedsdl2.c) to select the softpipe path.
 */
int   dwarfdroid_init_osmesa(void);
int   dwarfdroid_osmesa_make_current(void);
int   dwarfdroid_osmesa_make_current_ctx(void* ctx);   // bind a specific (per-Unity) OSMesa context
void* dwarfdroid_osmesa_create_shared(void);           // extra context sharing with the primary
void  dwarfdroid_osmesa_swap(void);

/* Phase A input injection (defined in dwarfdroid.c). The Android touch handler
 * pushes mouse events; box64's my2_SDL_PollEvent drains them via rd_input_poll. */
void rd_input_mouse_motion(int x, int y);
void rd_input_mouse_button(int button, int down, int x, int y);
void rd_input_mouse_scroll(int dy);      /* SDL mouse wheel: +up / -down (zoom) */
void rd_input_key(int scancode, int keycode, int down);  /* SDL key down/up */
void rd_input_text(const char* utf8);    /* SDL text input (typing) */
int  rd_input_poll(unsigned char* out);  /* out >= 56 bytes; returns 1 if filled */
unsigned int rd_input_get_mouse(int* x, int* y);  /* current cursor + SDL button mask */

/* Frames from the game process to the app process (dwarfdroid_shared.h).
 * App process: create the shared region before starting the game process, run the
 * presenter thread while it lives, destroy the region afterwards.
 * Game process: box64's SDL_RenderPresent hook writes each frame between
 * dwarfdroid_frame_begin and dwarfdroid_frame_end. */
int   dwarfdroid_shared_create(void);
void  dwarfdroid_shared_destroy(void);
void  dwarfdroid_presenter_start(void);
void  dwarfdroid_presenter_stop(void);
void* dwarfdroid_frame_begin(int w, int h, int* pitch_out);
void  dwarfdroid_frame_end(void);

/**
 * NO-FORK entry point for the standalone exec'd binary (libdwarfdroid_exec.so).
 * Runs box64+RimWorld in a fresh process (clean address space, fresh binder) so
 * the GPU context can be created+used without fork.  See dwarfdroid.c for details.
 */
int dwarfdroid_run_standalone(const char* game_dir_path,
                            const char* library_dir_path,
                            int argc,
                            const char** argv);

#endif // DWARFDROID_H
