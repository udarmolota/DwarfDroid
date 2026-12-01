package com.dwarfdroid.fragments;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import androidx.fragment.app.Fragment;

import com.dwarfdroid.InstanceSettings;
import com.dwarfdroid.LauncherPreferences;
import com.dwarfdroid.LauncherPreferences.VulkanDriverOption;
import com.dwarfdroid.R;
import com.dwarfdroid.game.GameInstance;
import com.dwarfdroid.game.GameInstanceManager;

import java.util.List;

public class SettingsFragment extends Fragment {

    /** Pass the instance name via arguments so this page edits THAT instance's settings. */
    public static final String ARG_INSTANCE = "instance";

    private LauncherPreferences prefs;
    private InstanceSettings inst;   // per-instance: renderer / driver / debug / interpreter / scale / controls
    private String instanceName;     // the instance this page edits

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_settings, container, false);
    }

    @Override
    public void onViewCreated(View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        prefs = LauncherPreferences.requireSingleton();

        // Which instance are we editing? Argument (from the launcher card's gear) → last launched →
        // first installed → a "default" profile (degenerate case when no instances exist yet).
        String instName = getArguments() != null ? getArguments().getString(ARG_INSTANCE) : null;
        if (instName == null || instName.isEmpty()) instName = prefs.getLastInstanceName();
        if (instName == null || instName.isEmpty()) {
            List<GameInstance> all = GameInstanceManager.requireSingleton().getInstances();
            if (!all.isEmpty()) instName = all.get(0).getName();
        }
        if (instName == null || instName.isEmpty()) instName = "default";
        instanceName = instName;
        inst = new InstanceSettings(instName);
        requireActivity().setTitle(getString(R.string.nav_settings) + " — " + instName);

        Switch swDebug        = view.findViewById(R.id.sw_debug);
        Switch swStrict       = view.findViewById(R.id.sw_strict_barriers);
        Switch swDragPan      = view.findViewById(R.id.sw_drag_pan);
        Switch swReverse      = view.findViewById(R.id.sw_reverse_landscape);
        Switch swCompat       = view.findViewById(R.id.sw_compat_mode);
        Switch swHaptic       = view.findViewById(R.id.sw_haptic);
        android.widget.RadioGroup rgHud = view.findViewById(R.id.rg_hud);
        final android.widget.Button btnSmoke = view.findViewById(R.id.btn_smoketest);
        final android.widget.Button btnSteamDl = view.findViewById(R.id.btn_steam_dl);
        final TextView tvSteamDlStatus = view.findViewById(R.id.tv_steam_dl_status);

        // Renderer. Zink (ZFA compatibility context) is the default and the only path proven for
        // Prison Architect, but it is not universal - see the layout comment. MobileGlues is the
        // fallback for devices whose Vulkan driver breaks Zink. Any other value inherited from
        // older builds (GL4ES plumbing token, OSMesa, softpipe) collapses to the default.
        android.widget.RadioGroup rgRenderer = view.findViewById(R.id.rg_renderer);
        LauncherPreferences.Renderer curRenderer = inst.getRenderer();
        if (curRenderer != LauncherPreferences.Renderer.NG_GL4ES) {
            // MOBILEGLUES included: it runs but renders black (no gl_Color/gl_FrontColor in its
            // shader translator), so a stored value must not keep launching it invisibly.
            curRenderer = LauncherPreferences.Renderer.ZINK_ZFA;
            inst.setRenderer(curRenderer);
        }
        rgRenderer.check(curRenderer == LauncherPreferences.Renderer.NG_GL4ES
                ? R.id.rb_ng_gl4es : R.id.rb_zink_zfa);
        rgRenderer.setOnCheckedChangeListener((group, checkedId) -> inst.setRenderer(
                checkedId == R.id.rb_ng_gl4es
                        ? LauncherPreferences.Renderer.NG_GL4ES
                        : LauncherPreferences.Renderer.ZINK_ZFA));
        swDebug.setChecked(inst.isDebug());
        swStrict.setChecked(inst.isInterpreter());
        swDragPan.setChecked(inst.isDragPan());
        swDragPan.setOnCheckedChangeListener((btn, checked) -> inst.setDragPan(checked));
        // Mirrored landscape: opt-in for USB-C gamepad cradles that hold the phone the other way up.
        // Takes effect on the next launch (orientation is requested once in GameActivity.onCreate).
        swReverse.setChecked(inst.isReverseLandscape());
        swReverse.setOnCheckedChangeListener((btn, checked) -> inst.setReverseLandscape(checked));
        // Compatibility mode. Pinned off during the port on the grounds that its RimWorld rationale
        // was Mono-specific; the knobs it actually sets (WEAKBARRIER=2, X87DOUBLE=1) are generic
        // box64 dynarec-correctness levers, and crash reports arrived from devices that need one -
        // so it is a real setting again. Default stays off: it costs speed and most devices are fine.
        swCompat.setChecked(inst.isCompatibilityMode());
        swCompat.setOnCheckedChangeListener((btn, checked) -> inst.setCompatibilityMode(checked));
        swHaptic.setChecked(inst.isHapticFeedback());
        swHaptic.setOnCheckedChangeListener((btn, checked) -> inst.setHapticFeedback(checked));
        // In-game display — GLOBAL: off, the true presented FPS (top-left), or the full performance
        // bar (top-centre). Helps compare devices / render scales. Takes effect next game launch.
        switch (prefs.getHudMode()) {
            case LauncherPreferences.HUD_FULL: rgHud.check(R.id.rb_hud_full); break;
            case LauncherPreferences.HUD_FPS:  rgHud.check(R.id.rb_hud_fps);  break;
            default:                           rgHud.check(R.id.rb_hud_off);  break;
        }
        rgHud.setOnCheckedChangeListener((group, checkedId) -> prefs.setHudMode(
                checkedId == R.id.rb_hud_full ? LauncherPreferences.HUD_FULL
              : checkedId == R.id.rb_hud_fps  ? LauncherPreferences.HUD_FPS
              : LauncherPreferences.HUD_OFF));
        // Audio has no UI: it's always on. Raw Vorbis decodes clean since the box64 qsort_r fix, so the
        // launcher loads the libasound→AAudio shim on every launch (GameLauncher) — no toggle, no pack.

        // Advanced: per-instance extra env vars (KEY=VALUE, space-separated). Applied last in
        // GameLauncher so they override the box64 defaults. Diagnostic/perf knob (e.g.
        // BOX64_DYNAREC_ALIGNED_ATOMICS=1 for the Mali/Cortex save bug, or BOX64_DYNAREC_STRONGMEM=2).
        final android.widget.EditText etEnv = view.findViewById(R.id.et_env_vars);
        String envCur = inst.getEnvVars();
        etEnv.setText(envCur != null ? envCur : "");
        etEnv.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                inst.setEnvVars(s.toString().replace('\n', ' '));   // newlines → spaces (KEY=VALUE list)
            }
        });
        // The whole Advanced card is collapsed by default (power-user diagnostics — too many testers
        // wandered in). Tap the header to expand/collapse; the arrow flips to match.
        final TextView advHeader = view.findViewById(R.id.tv_advanced_header);
        final View advContent = view.findViewById(R.id.ll_advanced_content);
        advHeader.setOnClickListener(v -> {
            boolean show = advContent.getVisibility() != View.VISIBLE;
            advContent.setVisibility(show ? View.VISIBLE : View.GONE);
            advHeader.setCompoundDrawablesWithIntrinsicBounds(0, 0,
                    show ? android.R.drawable.arrow_up_float : android.R.drawable.arrow_down_float, 0);
        });
        // Interpreter mode (BOX64_DYNAREC=0) is FULLY HIDDEN: on a Mali/MediaTek device it took ~1.5h
        // just to load the APP (not even the menu) — impractical to test, so we don't expose it. The
        // code (toggle + InstanceSettings.interpreter + GameLauncher BOX64_DYNAREC=0) is KEPT for later.
        swStrict.setVisibility(View.GONE);
        // Software-renderer OSMesa smoke test — FULLY HIDDEN (software renderer not user-ready). Click logic kept.
        btnSmoke.setVisibility(View.GONE);
        btnSmoke.setOnClickListener(v -> {
            android.content.Intent i = new android.content.Intent(requireContext(),
                    com.dwarfdroid.GameActivity.class);
            i.putExtra(com.dwarfdroid.GameActivity.EXTRA_SMOKETEST, true);
            startActivity(i);
        });

        // (The old Steam auth-only spike + on-device sound-pack generator shared this button; both are
        //  gone now — Steam auth moved to the Download screen, and audio is always-on raw Vorbis.)

        // Anon-mod-download spike — REMOVED (the real anonymous downloader shipped). Button hidden.
        // Steam downloader SPIKE button (full game download) HIDDEN — superseded by the real
        // Steam download on the bottom bar's Game tab; its RimWorld click logic is removed.
        btnSteamDl.setVisibility(View.GONE);
        tvSteamDlStatus.setVisibility(View.GONE);

        // (Steam Cloud saves moved out of debug into its own screen: drawer -> "Steam Cloud saves"
        //  = CloudSavesFragment. The old debug spike button here was removed.)

        // "Upload your custom driver" link (under the driver picker) → the device-global import screen.
        View tvUpload = view.findViewById(R.id.tv_upload_driver);
        tvUpload.setOnClickListener(v ->
                androidx.navigation.Navigation.findNavController(v).navigate(R.id.action_open_custom_driver));

        swDebug.setOnCheckedChangeListener((btn, checked) -> {
            inst.setDebug(checked);   // per-instance debug
            // swStrict (Interpreter) stays fully hidden — impractical to test (1.5h app load on Mali).
            // btnSmoke (OSMesa smoke), rbSoftpipe (software renderer), and the Steam spike buttons
            // (btnSteamDl/btnSteamSpike — superseded by the Download screen) all stay fully hidden.
        });

        swStrict.setOnCheckedChangeListener((btn, checked) -> inst.setInterpreter(checked));

        // --- Vulkan driver picker ---
        Spinner spDriver = view.findViewById(R.id.spinner_vulkan_driver);
        // The "Custom driver (imported)" entry is only usable once a driver has been imported
        // (App settings → Import custom Vulkan driver). Until then it is shown greyed-out and
        // cannot be selected.
        final boolean customAvailable = com.dwarfdroid.CustomDriverInstaller.isInstalled();
        ArrayAdapter<VulkanDriverOption> driverAdapter = new ArrayAdapter<VulkanDriverOption>(
                requireContext(), android.R.layout.simple_spinner_item,
                LauncherPreferences.VULKAN_DRIVERS) {
            private boolean isCustom(int pos) {
                return com.dwarfdroid.C.deps.CUSTOM_DRIVER_FILENAME.equals(
                        LauncherPreferences.VULKAN_DRIVERS.get(pos).soName);
            }
            @Override public boolean areAllItemsEnabled() { return customAvailable; }
            @Override public boolean isEnabled(int pos) { return customAvailable || !isCustom(pos); }
            @Override public View getDropDownView(int pos, View convertView, android.view.ViewGroup parent) {
                View v = super.getDropDownView(pos, convertView, parent);
                boolean enabled = isEnabled(pos);
                if (v instanceof TextView) ((TextView) v).setEnabled(enabled);
                v.setEnabled(enabled);
                v.setAlpha(enabled ? 1f : 0.4f);
                return v;
            }
        };
        driverAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spDriver.setAdapter(driverAdapter);

        // If the saved choice was the custom driver but none is imported, fall back to System.
        int driverIdx = inst.getVulkanDriverIndex();
        if (!customAvailable && com.dwarfdroid.C.deps.CUSTOM_DRIVER_FILENAME.equals(
                LauncherPreferences.VULKAN_DRIVERS.get(driverIdx).soName)) {
            driverIdx = 0;
            inst.setVulkanDriverSo(LauncherPreferences.VULKAN_DRIVERS.get(0).soName);
        }
        spDriver.setSelection(driverIdx);
        spDriver.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View v, int pos, long id) {
                if (!customAvailable && com.dwarfdroid.C.deps.CUSTOM_DRIVER_FILENAME.equals(
                        LauncherPreferences.VULKAN_DRIVERS.get(pos).soName)) {
                    spDriver.setSelection(0);   // disabled entry — revert to System
                    return;
                }
                inst.setVulkanDriverSo(LauncherPreferences.VULKAN_DRIVERS.get(pos).soName);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        // --- Recommended driver: detect the GPU and pick the matching bundled driver ---
        View btnRecommend = view.findViewById(R.id.btn_recommend_driver);
        btnRecommend.setOnClickListener(v -> {
            btnRecommend.setEnabled(false);
            new Thread(() -> {
                com.dwarfdroid.GpuInfo gpu = com.dwarfdroid.GpuInfo.query();
                String so = gpu.recommendedDriverSo();
                int idx = 0;
                for (int i = 0; i < LauncherPreferences.VULKAN_DRIVERS.size(); i++) {
                    if (LauncherPreferences.VULKAN_DRIVERS.get(i).soName.equals(so)) { idx = i; break; }
                }
                final int fIdx = idx;
                final String label = LauncherPreferences.VULKAN_DRIVERS.get(idx).label;
                if (!isAdded()) return;
                requireActivity().runOnUiThread(() -> {
                    spDriver.setSelection(fIdx);   // fires onItemSelected → persists the choice
                    btnRecommend.setEnabled(true);
                    android.widget.Toast.makeText(requireContext(),
                            getString(R.string.driver_recommend_result, gpu.displayName(), label),
                            android.widget.Toast.LENGTH_LONG).show();
                });
            }, "rd-gpu-detect").start();
        });

        // The on-screen controls editor is in the launcher's left menu (it asks for the instance).

        // --- Render resolution: Dwarf Fortress always draws the launcher's one frame,
        // GameLauncher.DF_FRAME_W x DF_FRAME_H, shown in the 16:9 box (GameActivity). One entry,
        // nothing to choose.
        android.widget.RadioGroup rgRes = view.findViewById(R.id.rg_render_res);
        android.widget.RadioButton rbFixed = new android.widget.RadioButton(requireContext());
        rbFixed.setId(View.generateViewId());
        rbFixed.setText(com.dwarfdroid.GameLauncher.DF_FRAME_W + "×" + com.dwarfdroid.GameLauncher.DF_FRAME_H
                + " (16:9, " + getString(R.string.render_res_black_margins) + ")");
        rgRes.addView(rbFixed);
        rbFixed.setChecked(true);

        // Interface scale: Dwarf Fortress's own interface size, written into the game's settings
        // file before each start (GameLauncher.applyDwarfFortressPrefs). At the 1280x720 frame the
        // game has three sizes: these, as the player sees them (the font cell 8x12, 9x13, 10x15).
        android.widget.RadioGroup rgUiScale = view.findViewById(R.id.rg_uiscale);
        final int[] uiScalePcts = {100, 112, 125};
        final int storedUiScale = inst.getUiScalePercent();
        // A value stored by an older build (100-200 in quarters) shows as the step it gives.
        final int curUiScale = storedUiScale >= 125 ? 125 : (storedUiScale > 100 ? 112 : 100);
        for (int pct : uiScalePcts) {
            android.widget.RadioButton rb = new android.widget.RadioButton(requireContext());
            rb.setId(View.generateViewId());
            rb.setText(String.format(java.util.Locale.getDefault(), "%.2f\u00d7", pct / 100f)
                    .replace(".00", "").replace(",00", ""));
            rb.setTag(pct);
            rgUiScale.addView(rb);
            if (pct == curUiScale) rgUiScale.check(rb.getId());
        }
        rgUiScale.setOnCheckedChangeListener((group, checkedId) -> {
            View rb = group.findViewById(checkedId);
            if (rb == null || rb.getTag() == null) return;
            inst.setUiScalePercent((Integer) rb.getTag());
        });

        // Prison Architect texture profile: original desktop images or the game's own -safemode.
        // The old inherited three-tier glTexStorage2D shrinker does not see PA's legacy uploads.
        android.widget.RadioGroup rgTexq = view.findViewById(R.id.rg_texq);
        if (inst.getTexTier() == com.dwarfdroid.InstanceSettings.TEX_NONE)
            rgTexq.check(R.id.rb_texq_no);
        else
            rgTexq.check(R.id.rb_texq_low);   // old ULTRA preferences migrate to PA low-memory
        rgTexq.setOnCheckedChangeListener((group, checkedId) -> {
            int tier = checkedId == R.id.rb_texq_low
                    ? com.dwarfdroid.InstanceSettings.TEX_LOW
                    : com.dwarfdroid.InstanceSettings.TEX_NONE;
            inst.setTexTier(tier);
        });

        // FPS cap: 30 / 60 / 120, written into the game's own drawing limit ([G_FPS_CAP]) before
        // each start (GameLauncher.applyDwarfFortressPrefs). "No limit" is hidden: the game needs
        // a limit above 0. A stored 0 leaves the game's own value alone.
        android.widget.RadioGroup rgFps = view.findViewById(R.id.rg_fps_cap);
        int curCap = inst.getFpsCap();
        if (curCap == 30)      rgFps.check(R.id.rb_fps_30);
        else if (curCap == 60) rgFps.check(R.id.rb_fps_60);
        else if (curCap == 120) rgFps.check(R.id.rb_fps_120);
        else                   rgFps.check(R.id.rb_fps_off);
        rgFps.setOnCheckedChangeListener((group, checkedId) -> {
            int cap = (checkedId == R.id.rb_fps_30) ? 30
                    : (checkedId == R.id.rb_fps_60) ? 60
                    : (checkedId == R.id.rb_fps_120) ? 120 : 0;
            inst.setFpsCap(cap);
        });

        // Simulation limit: 100 / 50 / 30 world steps per second, written into the game's own
        // [FPS_CAP] before each start (GameLauncher.applyDwarfFortressPrefs).
        android.widget.RadioGroup rgSim = view.findViewById(R.id.rg_sim_cap);
        int curSim = inst.getSimFpsCap();
        if (curSim == 30)      rgSim.check(R.id.rb_sim_30);
        else if (curSim == 50) rgSim.check(R.id.rb_sim_50);
        else                   rgSim.check(R.id.rb_sim_100);
        rgSim.setOnCheckedChangeListener((group, checkedId) ->
                inst.setSimFpsCap(checkedId == R.id.rb_sim_30 ? 30
                        : checkedId == R.id.rb_sim_50 ? 50 : 100));
    }
}
