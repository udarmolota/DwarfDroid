package com.dwarfdroid;

import android.content.SharedPreferences;

import com.dwarfdroid.LauncherPreferences.Renderer;
import com.dwarfdroid.LauncherPreferences.VulkanDriverOption;

import java.util.List;

/**
 * Per-instance launch settings: renderer, Vulkan driver, debug, interpreter mode. Each instance
 * keeps its own (e.g. one instance on the System driver, another on Turnip; debug only on a test
 * instance). Stored in the shared prefs under an {@code inst:<name>:} prefix.
 *
 * Defaults fall back to the corresponding GLOBAL {@link LauncherPreferences} value, so existing
 * single-instance users keep their current setup on first run after the per-instance migration, and
 * brand-new instances start from the same sane defaults (ZINK_ZFA + System driver + debug off).
 *
 * Render scale and the on-screen controls layout remain GLOBAL (read by GameActivity / the controls
 * editor, which aren't instance-scoped) — by design.
 */
public class InstanceSettings {

    private final SharedPreferences p;
    private final String pfx;
    private final LauncherPreferences global;

    public InstanceSettings(String instanceName) {
        global = LauncherPreferences.requireSingleton();
        p = global.getSharedPrefs();
        pfx = "inst:" + instanceName + ":";
    }

    // --- Renderer ---
    public Renderer getRenderer() {
        String def = global.getRenderer().name();
        try { return Renderer.valueOf(p.getString(pfx + "renderer", def)); }
        catch (Exception e) { return Renderer.ZINK_ZFA; }
    }

    public void setRenderer(Renderer r) {
        p.edit().putString(pfx + "renderer", r.name()).apply();
    }

    // --- Vulkan driver (.so file name; "" = System / phone driver) ---
    public String getVulkanDriverSo() {
        return p.getString(pfx + "driver_so", global.getVulkanDriverSo());
    }

    public void setVulkanDriverSo(String soName) {
        p.edit().putString(pfx + "driver_so", soName).apply();
    }

    /** True if this instance has its OWN driver choice stored (vs. inheriting the global default). */
    public boolean hasExplicitDriver() {
        return p.contains(pfx + "driver_so");
    }

    /** Index of the selected driver in {@link LauncherPreferences#VULKAN_DRIVERS} (0 if unknown). */
    public int getVulkanDriverIndex() {
        String so = getVulkanDriverSo();
        List<VulkanDriverOption> drivers = LauncherPreferences.VULKAN_DRIVERS;
        for (int i = 0; i < drivers.size(); i++) {
            if (drivers.get(i).soName.equals(so)) return i;
        }
        return 0;
    }

    // --- Debug ---
    // Debug is a throwaway diagnostic (extra box64 logging), NOT something to inherit: new
    // instances always start with it OFF, regardless of the (now-vestigial) global debug flag.
    // Inheriting global.isDebug() used to turn debug ON for every new instance when the global
    // flag was left enabled from the old global-settings design — which slowed launches.
    public boolean isDebug() {
        return p.getBoolean(pfx + "debug", false);
    }

    public void setDebug(boolean v) {
        p.edit().putBoolean(pfx + "debug", v).apply();
    }

    // --- Drag-to-pan (move the camera by dragging the map with a finger). Default OFF (changed
    // 2026-07-23): with it on, a stray drag on the bare map moves the camera when the user meant to
    // tap; opt-in for those who want it. ---
    public boolean isDragPan() {
        return p.getBoolean(pfx + "drag_pan", false);
    }

    public void setDragPan(boolean v) {
        p.edit().putBoolean(pfx + "drag_pan", v).apply();
    }

    // --- Mirrored (180°-rotated) landscape. Still a FIXED orientation, just the opposite one:
    // a USB-C gamepad cradle holds the phone in one physical pose, which may be the reverse of ours,
    // making the game unplayable for those users. Deliberately NOT sensor-based — free rotation
    // re-exposes the flip-induced resolution drift (each flip fires surfaceChanged and could leave
    // the game stuck in a stretched menu), which is why GameActivity pins a single landscape. ---
    public boolean isReverseLandscape() {
        return p.getBoolean(pfx + "reverse_landscape", false);
    }

    public void setReverseLandscape(boolean v) {
        p.edit().putBoolean(pfx + "reverse_landscape", v).apply();
    }

    // --- A fixed monitor resolution instead of filling the screen, letterboxed with black margins.
    // Asked for by players coming from PC emulators, who wanted 720p specifically. Both modes keep
    // 720 lines (our readability floor) and differ only in shape: 16:9 suits ordinary phones, 4:3
    // suits near-square foldables, where 16:9 would waste a third of the screen. Fewer pixels than
    // any device-relative preset, and the margins give the on-screen buttons somewhere to sit that
    // isn't on top of the map. Overrides the render-scale setting while on. Default OFF. ---
    public static final int FIXED_NONE = 0, FIXED_720_16_9 = 1, FIXED_720_4_3 = 2;

    // Dwarf Fortress draws a 16:9 frame, 1280x720 (GameLauncher.DF_FRAME_W/H), which the launcher
    // shows as it is, so the default is the 16:9 box with black margins: filling a phone screen
    // would stretch the picture sideways. The box shape is a constant here; if the game's frame
    // size becomes a setting, take the shape from the frame instead.
    public int getFixedResMode() {
        return p.getInt(pfx + "fixed_res", FIXED_720_16_9);
    }

    public void setFixedResMode(int mode) {
        p.edit().putInt(pfx + "fixed_res", mode).apply();
    }

    // --- Frame-rate cap (0 = uncapped, else 30/60/120…). Prison Architect otherwise submits
    // frames as fast as the emulated CPU can run (200+ swaps/s on a flagship), far beyond the
    // display refresh rate. Default 30 (her setting, 2026-11-29): enough for Dwarf Fortress, cooler. ---
    public int getFpsCap() {
        return p.getInt(pfx + "fps_cap", 30);
    }

    public void setFpsCap(int fps) {
        p.edit().putInt(pfx + "fps_cap", fps).apply();
    }

    // --- Dwarf Fortress simulation limit: world steps per second ([FPS_CAP] in prefs/init.txt).
    // 100 is the game's normal speed; 50 and 30 slow game time down and, while the phone can do
    // more than the limit, let the CPU rest between steps (less heat and battery). ---
    public int getSimFpsCap() {
        return p.getInt(pfx + "sim_fps_cap", 100);
    }

    public void setSimFpsCap(int steps) {
        p.edit().putInt(pfx + "sim_fps_cap", steps).apply();
    }

    /** Apply device-specific defaults without replacing choices already saved for this instance. */
    public boolean applyPerformanceDefaultsIfUnset(int renderScalePercent, int fpsCap) {
        SharedPreferences.Editor edit = p.edit();
        boolean changed = false;
        if (!p.contains(pfx + "render_scale_pct")) {
            edit.putInt(pfx + "render_scale_pct",
                    Math.max(LauncherPreferences.RENDER_SCALE_ABS_MIN,
                            Math.min(100, renderScalePercent)));
            changed = true;
        }
        if (!p.contains(pfx + "fps_cap")) {
            edit.putInt(pfx + "fps_cap", fpsCap);
            changed = true;
        }
        if (changed) edit.apply();
        return changed;
    }

    // --- Prison Architect texture profile.
    // NONE = original desktop textures. LOW = the game's own -safemode, which scales oversized
    // images before GL upload — but it also drops the game to ~1024x768, which breaks the
    // image-to-touch coordinate mapping, so the launcher no longer offers it (the selector card
    // in fragment_settings.xml is hidden and launch() pins the tier to NONE). LOW/ULTRA are
    // retained only so old preferences deserialize safely. ---
    public static final int TEX_NONE = 0, TEX_LOW = 1, TEX_ULTRA = 2;

    public int getTexTier() {
        return p.getInt(pfx + "tex_tier", TEX_NONE);
    }

    public void setTexTier(int tier) {
        p.edit().putInt(pfx + "tex_tier", tier).apply();
    }

    // --- Interface scale, as a percent. For Dwarf Fortress the settings screen offers 100 / 112 /
    // 125 and GameLauncher.applyDwarfFortressPrefs writes it into the game's own settings file
    // before each start. (Prison Architect's launch path, still in GameLauncher, wrote it into that
    // game's UiScale preference.)
    public static final int UI_SCALE_MIN = 100, UI_SCALE_MAX = 200;

    public int getUiScalePercent() {
        return p.getInt(pfx + "ui_scale_pct", 125);   // her setting (2026-11-29): the 10x15 cell
    }

    public void setUiScalePercent(int pct) {
        p.edit().putInt(pfx + "ui_scale_pct", Math.max(UI_SCALE_MIN, Math.min(UI_SCALE_MAX, pct))).apply();
    }

    // --- Haptic feedback: light vibration tick on on-screen button presses. Default OFF. ---
    public boolean isHapticFeedback() {
        return p.getBoolean(pfx + "haptic", global.isHapticFeedback());
    }

    public void setHapticFeedback(boolean v) {
        p.edit().putBoolean(pfx + "haptic", v).apply();
    }

    // --- Interpreter mode (BOX64_DYNAREC=0 diagnostic; pref key kept for back-compat as "interpreter") ---
    public boolean isInterpreter() {
        return p.getBoolean(pfx + "interpreter", global.isStrictBarriers());
    }

    public void setInterpreter(boolean v) {
        p.edit().putBoolean(pfx + "interpreter", v).apply();
    }

    // --- Compatibility mode: box64 dynarec tuning that dodges the deep "won't launch past the loading
    // dots / black screen" bug on affected devices (Adreno 610/725, weak-Vulkan Mali). Discovered via a
    // tester: sets BOX64_DYNAREC_WEAKBARRIER=2 + BOX64_DYNAREC_X87DOUBLE=1 in GameLauncher (reshapes the
    // FP/barrier codegen so the bad pattern is avoided). Default OFF — devices that already launch keep the
    // safer/faster defaults; turn ON only if the game won't start. (A workaround, not the root fix.)
    public boolean isCompatibilityMode() {
        return p.getBoolean(pfx + "compat_mode", false);
    }

    public void setCompatibilityMode(boolean v) {
        p.edit().putBoolean(pfx + "compat_mode", v).apply();
    }

    // --- Extra env vars (KEY=VALUE, space-separated). Per-instance, falls back to the global value. ---
    // Power-user / diagnostic knob applied last in GameLauncher, so it can OVERRIDE the box64 defaults.
    // E.g. "BOX64_DYNAREC_ALIGNED_ATOMICS=1" (Mali/Cortex save-corruption test) or
    // "BOX64_DYNAREC_STRONGMEM=2" (FPS A/B). Lets us test box64 knobs without a rebuild per variant.
    public String getEnvVars() {
        return p.getString(pfx + "env_vars", global.getEnvVars());
    }

    public void setEnvVars(String v) {
        if (v == null || v.trim().isEmpty()) p.edit().remove(pfx + "env_vars").apply();
        else p.edit().putString(pfx + "env_vars", v.trim()).apply();
    }

    // --- Render scale (per-instance; the device floor stays a global static) ---
    public int getRenderScalePercent() {
        int v = p.getInt(pfx + "render_scale_pct", global.getRenderScalePercent());
        return Math.max(LauncherPreferences.RENDER_SCALE_ABS_MIN, Math.min(100, v));
    }

    public void setRenderScalePercent(int pct) {
        p.edit().putInt(pfx + "render_scale_pct",
                Math.max(LauncherPreferences.RENDER_SCALE_ABS_MIN, Math.min(100, pct))).apply();
    }

    /** Prison Architect render scale as a 0..1 fraction. Unlike RimWorld, PA remains usable below
     *  720 lines; lower full-screen buffers are useful specifically to enlarge its tiny desktop UI. */
    public float getEffectiveRenderScale(int surfaceW, int surfaceH) {
        return getRenderScalePercent() / 100f;
    }

    // The on-screen controls layout is a file in the instance's folder (controls/ControlsStorage).

    /** Remove all stored keys for an instance (call when the instance is deleted). */
    public static void delete(String instanceName) {
        SharedPreferences p = LauncherPreferences.requireSingleton().getSharedPrefs();
        String pfx = "inst:" + instanceName + ":";
        p.edit()
                .remove(pfx + "renderer")
                .remove(pfx + "driver_so")
                .remove(pfx + "debug")
                .remove(pfx + "drag_pan")
                .remove(pfx + "interpreter")
                .remove(pfx + "compat_mode")
                .remove(pfx + "env_vars")
                .remove(pfx + "haptic")
                .remove(pfx + "reverse_landscape")
                .remove(pfx + "fixed_res")
                .remove(pfx + "fps_cap")
                .remove(pfx + "sim_fps_cap")
                .remove(pfx + "tex_tier")
                .remove(pfx + "render_scale_pct")
                .remove(pfx + "controls")
                .apply();
    }
}
