package com.dwarfdroid.controls;

import android.util.Log;

import com.dwarfdroid.GameActivity;

/**
 * Where the on-screen controls deliver their input. Same static API as Zomdroid's
 * InputNativeInterface, so the ported elements call it unchanged, but implemented for DwarfDroid's
 * one sink: the SDL events GameActivity injects into the game process (keys, text, mouse).
 *
 * Key and button numbers coming in are GLFW's, as the elements store them; they are turned into
 * SDL scancodes and keycodes here. Dwarf Fortress binds most of its hotkeys to typed characters
 * ([KEY:a], [KEY:A]), not to key symbols, so every printable key press also sends the character
 * it types, with Shift applied.
 *
 * The game reads no gamepad: the gamepad calls are accepted and dropped, so a layout that has
 * gamepad elements does no harm.
 */
public final class InputSink {
    private static final String TAG = "DwarfDroid/InputSink";

    private InputSink() {}

    // DWARFDROID_DIAG=1 in the app's environment: the touchpad and mouse stick log every tap they
    // accept or reject, to follow a lost click from the finger to the game.
    private static Boolean diag;

    public static boolean isDiag() {
        if (diag == null) diag = "1".equals(System.getenv("DWARFDROID_DIAG"));
        return diag;
    }

    /** A tap decision of the touchpad or the mouse stick, under DWARFDROID_DIAG=1. */
    public static void logTap(String who, boolean accepted, float dist, long elapsedMs, long eventMs) {
        if (!isDiag()) return;
        Log.i(TAG, "tap " + (accepted ? "accepted" : "rejected") + " on " + who + ": moved " + (int) dist
                + " px, " + elapsedMs + " ms by the clock, " + eventMs + " ms by the touch times");
    }

    // ------------------------------------------------------------------ geometry

    // Zomdroid's elements send the cursor as "view px * render scale", because there the view WAS
    // the game surface. DwarfDroid's overlay covers the whole screen while the game sits in a
    // letterboxed rect, so the rect's offset is subtracted here, in the one place that knows it.
    private static float renderScale = 1f;
    private static int gameLeft, gameTop, gameW, gameH;   // screen px; gameW <= 0 = full view

    /** Called by InputControlsView whenever the render scale or the game rect changes. */
    static void setGeometry(float scale, int left, int top, int w, int h) {
        renderScale = scale > 0f ? scale : 1f;
        gameLeft = left; gameTop = top; gameW = w; gameH = h;
    }

    /** View px * renderScale (Zomdroid convention) -> game-buffer px, clamped to the buffer. */
    static int toGameX(double scaledViewX) {
        if (gameW <= 0) return (int) Math.round(scaledViewX);
        int max = Math.max(1, Math.round(gameW * renderScale)) - 1;
        int v = (int) Math.round(scaledViewX - gameLeft * renderScale);
        return v < 0 ? 0 : (v > max ? max : v);
    }

    static int toGameY(double scaledViewY) {
        if (gameH <= 0) return (int) Math.round(scaledViewY);
        int max = Math.max(1, Math.round(gameH * renderScale)) - 1;
        int v = (int) Math.round(scaledViewY - gameTop * renderScale);
        return v < 0 ? 0 : (v > max ? max : v);
    }

    // ------------------------------------------------------------------ keyboard

    private static final int MOD_SHIFT_L = 1, MOD_SHIFT_R = 2, MOD_CTRL_L = 4, MOD_CTRL_R = 8,
            MOD_ALT_L = 16, MOD_ALT_R = 32;
    private static int mods;   // modifier keys the on-screen controls hold right now

    private static int modBit(int glfwKey) {
        switch (glfwKey) {
            case 340: return MOD_SHIFT_L;
            case 344: return MOD_SHIFT_R;
            case 341: return MOD_CTRL_L;
            case 345: return MOD_CTRL_R;
            case 342: return MOD_ALT_L;
            case 346: return MOD_ALT_R;
            default:  return 0;
        }
    }

    public static void sendKeyboard(int key, boolean isPressed) {
        int scancode = sdlScancodeForGlfw(key);
        if (scancode == 0) {
            Log.w(TAG, "no SDL scancode for GLFW key " + key);
            return;
        }
        int bit = modBit(key);
        if (bit != 0) mods = isPressed ? (mods | bit) : (mods & ~bit);
        GameActivity.keyInput(scancode, sdlKeycode(key, scancode), isPressed ? 1 : 0);
        // The character the key types, as SDL would send it for a hardware keyboard: not while
        // Ctrl or Alt is held, and with Shift applied.
        if (isPressed && (mods & (MOD_CTRL_L | MOD_CTRL_R | MOD_ALT_L | MOD_ALT_R)) == 0) {
            int c = typedChar(key, (mods & (MOD_SHIFT_L | MOD_SHIFT_R)) != 0);
            if (c != 0) {
                try { GameActivity.nativeText(String.valueOf((char) c)); }
                catch (UnsatisfiedLinkError ignored) {}
            }
        }
    }

    /**
     * Deliberately a no-op. Zomdroid's elements send a separate character after a key press, but
     * only for letters, digits and four signs, and always unshifted; sendKeyboard above types the
     * character for every printable key itself, so sending it again here would type it twice.
     */
    public static void sendChar(int codepoint) {}

    // ------------------------------------------------------------------ mouse

    private static int curX = -1, curY = -1;   // the pointer in game-buffer px; -1 = not placed yet

    private static int bufferW() {
        return gameW > 0 ? Math.max(1, Math.round(gameW * renderScale)) : 0;
    }

    private static int bufferH() {
        return gameH > 0 ? Math.max(1, Math.round(gameH * renderScale)) : 0;
    }

    private static void placePointer() {
        if (curX >= 0) return;
        curX = bufferW() / 2;
        curY = bufferH() / 2;
    }

    /** The game never holds the mouse (no mouse look in Dwarf Fortress). */
    public static boolean isMouseLocked() {
        return false;
    }

    /** No mouse-lock signal exists here; callers then keep their floating zones on. */
    public static boolean hasMouseLockSignal() {
        return false;
    }

    /** The overlay's arrow is the one visible cursor: the game process has no pointer of its own. */
    public static boolean isGameCursorHidden() {
        return false;
    }

    /** Nothing moves the pointer behind the overlay's back. */
    static float[] pointerInView() {
        return null;
    }

    /** A pointer movement by a delta (view px * renderScale). There is no mouse look to feed, so
     *  it simply moves the pointer. */
    public static void sendCursorDelta(double dx, double dy) {
        placePointer();
        int w = bufferW(), h = bufferH();
        curX += (int) Math.round(dx);
        curY += (int) Math.round(dy);
        if (curX < 0) curX = 0;
        if (curY < 0) curY = 0;
        if (w > 0 && curX > w - 1) curX = w - 1;
        if (h > 0 && curY > h - 1) curY = h - 1;
        GameActivity.touchInput(0, curX, curY);
    }

    public static void sendCursorPos(double x, double y) {
        curX = toGameX(x);
        curY = toGameY(y);
        GameActivity.touchInput(0, curX, curY);
    }

    /** GLFW button 0/1/2 = left/right/middle, pressed where the pointer is. GLFW buttons 4-8 have
     *  no SDL event here. */
    public static void sendMouseButton(int button, boolean isPressed) {
        int sdlButton;
        switch (button) {
            case 0: sdlButton = 1; break;
            case 1: sdlButton = 3; break;
            case 2: sdlButton = 2; break;
            default: return;
        }
        placePointer();
        GameActivity.buttonInput(sdlButton, isPressed ? 1 : 0, curX, curY);
    }

    /** One wheel event of up to five notches, + = up. */
    public static void sendMouseScroll(double xoffset, double yoffset) {
        if (yoffset == 0) return;
        placePointer();
        int n = (int) Math.min(5, Math.max(1, Math.round(Math.abs(yoffset))));
        GameActivity.scrollInput(curX, curY, yoffset > 0 ? n : -n);
    }

    // ------------------------------------------------------------------ gamepad (dropped)

    public static void sendJoystickAxis(int axis, float state) {}

    public static void sendJoystickDpad(int dpad, char state) {}

    public static void sendJoystickButton(int button, boolean isPressed) {}

    public static void sendJoystickConnected() {}

    // ------------------------------------------------------------------ key tables

    /** GLFW key code -> SDL scancode (the USB keyboard usage numbers), 0 = none. */
    static int sdlScancodeForGlfw(int key) {
        if (key >= 65 && key <= 90) return 4 + (key - 65);           // A..Z
        if (key >= 49 && key <= 57) return 30 + (key - 49);          // 1..9
        if (key == 48) return 39;                                    // 0
        if (key >= 290 && key <= 301) return 58 + (key - 290);       // F1..F12
        if (key >= 321 && key <= 329) return 89 + (key - 321);       // KP_1..KP_9
        switch (key) {
            case 32:  return 44;    // space
            case 39:  return 52;    // apostrophe
            case 44:  return 54;    // comma
            case 45:  return 45;    // minus
            case 46:  return 55;    // period
            case 47:  return 56;    // slash
            case 59:  return 51;    // semicolon
            case 61:  return 46;    // equals
            case 91:  return 47;    // left bracket
            case 92:  return 49;    // backslash
            case 93:  return 48;    // right bracket
            case 96:  return 53;    // grave
            case 256: return 41;    // escape
            case 257: return 40;    // enter
            case 258: return 43;    // tab
            case 259: return 42;    // backspace
            case 260: return 73;    // insert
            case 261: return 76;    // delete
            case 262: return 79;    // right
            case 263: return 80;    // left
            case 264: return 81;    // down
            case 265: return 82;    // up
            case 266: return 75;    // page up
            case 267: return 78;    // page down
            case 268: return 74;    // home
            case 269: return 77;    // end
            case 123: return 77;    // GLFWBinding.KEYCODE_MOVE_END
            case 280: return 57;    // caps lock
            case 281: return 71;    // scroll lock
            case 282: return 83;    // num lock
            case 283: return 70;    // print screen
            case 284: return 72;    // pause
            case 320: return 98;    // KP_0
            case 330: return 99;    // KP_DECIMAL
            case 331: return 84;    // KP_DIVIDE
            case 332: return 85;    // KP_MULTIPLY
            case 333: return 86;    // KP_SUBTRACT
            case 334: return 87;    // KP_ADD
            case 335: return 88;    // KP_ENTER
            case 336: return 103;   // KP_EQUAL
            case 340: return 225;   // left shift
            case 341: return 224;   // left control
            case 342: return 226;   // left alt
            case 343: return 227;   // left super
            case 344: return 229;   // right shift
            case 345: return 228;   // right control
            case 346: return 230;   // right alt
            case 347: return 231;   // right super
            // The WORLD keys have no place on a US keyboard.
            default:  return 0;
        }
    }

    /** SDL keycode: the unshifted character for a printable key, SDL's own small numbers for a
     *  few control keys, and "scancode | 1 << 30" for the rest. */
    private static int sdlKeycode(int glfwKey, int scancode) {
        int c = typedChar(glfwKey, false);
        if (c != 0) return c;
        switch (glfwKey) {
            case 256: return 27;    // escape
            case 257: return 13;    // enter
            case 258: return 9;     // tab
            case 259: return 8;     // backspace
            case 261: return 127;   // delete
            default:  return scancode | 0x40000000;
        }
    }

    private static final String UNSHIFTED = "1234567890-=[]\\;',./`";
    private static final String SHIFTED   = "!@#$%^&*()_+{}|:\"<>?~";

    /** The character a key of the main block types on a US keyboard, 0 = none (keypad keys count
     *  as none: the game takes them as keys, for directions). */
    private static int typedChar(int glfwKey, boolean shift) {
        if (glfwKey >= 65 && glfwKey <= 90) return shift ? glfwKey : glfwKey + 32;
        if (glfwKey == 32) return ' ';
        // GLFW's numbers for the other printable keys are their unshifted ASCII characters.
        if (glfwKey > 32 && glfwKey < 127) {
            int i = UNSHIFTED.indexOf((char) glfwKey);
            if (i >= 0) return shift ? SHIFTED.charAt(i) : glfwKey;
        }
        return 0;
    }
}
