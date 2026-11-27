#ifndef DWARFDROID_GLOBALS_H
#define DWARFDROID_GLOBALS_H

#include <android/native_window.h>
#include <stdatomic.h>
#include <pthread.h>
#include <stdbool.h>

typedef enum {
    RD_GL4ES,
    RD_ZINK_ZFA,
    RD_ZINK_OSMESA,
    RD_SOFTPIPE      // CPU software renderer: OSMesa + Mesa softpipe, no GPU/Vulkan
} DwarfDroidRenderer;

extern DwarfDroidRenderer g_dwarfdroid_renderer;
extern const char*      g_dwarfdroid_vulkan_driver_name;

typedef struct {
    ANativeWindow* native_window;
    int width;
    int height;
    bool is_dirty;
    bool is_used;
    pthread_mutex_t mutex;
    pthread_cond_t ready_for_destroy_cond;
} DwarfDroidSurface;

extern DwarfDroidSurface g_dwarfdroid_surface;

// Namespace used to load x86_64 libs via linkernsbypass
struct android_namespace_t;
extern struct android_namespace_t* dwarfdroid_ns;

#endif // DWARFDROID_GLOBALS_H
