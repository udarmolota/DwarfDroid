#ifndef DWARFDROID_SHARED_H
#define DWARFDROID_SHARED_H

/*
 * Memory shared between the app process and the game process.
 *
 * Dwarf Fortress cannot be loaded inside the app process: its image is linked at
 * 0x400000-0x2FBD000 and ART's heap starts at 0x2000000. So the game runs in a
 * process of its own (libdwarfdroid_exec.so), which has no Surface and gets no
 * input from Android.
 *
 * Frames go from the game to the app: the game draws with SDL's software renderer;
 * box64 copies each finished frame into this memory (dwarfdroid_frame_begin /
 * dwarfdroid_frame_end, called from the SDL_RenderPresent hook in box64's
 * elfloader.c), and a thread in the app process shows it on the Surface.
 *
 * Input goes from the app to the game: the touch controls build SDL events
 * (rd_input_* in dwarfdroid.c) and put them in the queue here; box64's
 * SDL_PollEvent and SDL_GetMouseState hooks take them out (rd_input_poll,
 * rd_input_get_mouse).
 *
 * The app creates the region before it starts the game process and passes the file
 * descriptor in the environment variable DWARFDROID_SHM_FD.
 */

#include <stdatomic.h>
#include <stdint.h>

#define DD_SHM_MAGIC    0x44574644u   /* "DFWD" */
#define DD_SHM_VERSION  2u
#define DD_SHM_ENV      "DWARFDROID_SHM_FD"

/* Largest frame the region can hold. Pages that are never written cost nothing. */
#define DD_FRAME_MAX_W  2560u
#define DD_FRAME_MAX_H  1600u
#define DD_PIXELS_OFFSET 16384u
#define DD_SHM_SIZE     (DD_PIXELS_OFFSET + DD_FRAME_MAX_W * DD_FRAME_MAX_H * 4u)

/* Input queue: SDL_Event records in the x86_64 layout, 56 bytes each. */
#define DD_IN_QCAP       256u
#define DD_SDL_EVENT_SZ  56u

typedef struct {
    uint32_t magic;
    uint32_t version;

    /* Frame, written by the game process. frame_seq is odd while a frame is being
     * written and goes up by two for every finished frame. Pixels are 4 bytes each
     * in the order R, G, B, A, rows top to bottom, frame_pitch bytes per row. */
    _Atomic uint32_t frame_seq;
    uint32_t frame_w;
    uint32_t frame_h;
    uint32_t frame_pitch;

    /* Input, written by the app process and read by the game process. One reader;
     * the writers take a lock of their own in the app process. in_head is the next
     * slot to write, in_tail the next to read; the queue is empty when they are
     * equal. The mouse position is in frame pixels. */
    _Atomic uint32_t in_head;
    _Atomic uint32_t in_tail;
    _Atomic int32_t  mouse_x;
    _Atomic int32_t  mouse_y;
    _Atomic uint32_t mouse_buttons;
    uint8_t in_events[DD_IN_QCAP][DD_SDL_EVENT_SZ];
} dd_shared_t;

_Static_assert(sizeof(dd_shared_t) <= DD_PIXELS_OFFSET, "the header must end before the pixels");

#endif // DWARFDROID_SHARED_H
