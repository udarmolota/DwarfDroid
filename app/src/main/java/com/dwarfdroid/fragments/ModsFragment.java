package com.dwarfdroid.fragments;

import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.dwarfdroid.GameActivity;
import com.dwarfdroid.ModImporter;
import com.dwarfdroid.R;
import com.dwarfdroid.game.DfMods;
import com.dwarfdroid.game.GameInstance;
import com.dwarfdroid.game.GameInstanceManager;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Mods of one instance, from the side menu (ported from Syxdroid, which took it from RimDroid).
 * One list: "On" then "Off", by name, with a search field. Each row has a switch and a delete
 * button; a tap shows the mod's details. Dwarf Fortress has no load order or list of enabled mods
 * of its own (they are chosen per world when it is created), so the switch moves the mod's folder
 * between mods/ and mods_disabled/ (see {@link DfMods}); Syxdroid's sorting, dragging and copying
 * are left out. While the game runs the list is read-only.
 */
public class ModsFragment extends Fragment {

    private Spinner spInstance;
    private TextView tvRunning, tvEmpty;
    private EditText etSearch;
    private RecyclerView rv;
    private final List<GameInstance> instances = new ArrayList<>();
    private final List<Object> rows = new ArrayList<>();   // String = section header, DfMods.Mod = a mod
    private boolean editable;
    private View btnEnableAll, btnDisableAll, btnInstall;
    private ActivityResultLauncher<String[]> pickZip;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // The picker opens in Download/DwarfDroid, where the Workshop downloader saves its zips.
        pickZip = registerForActivityResult(new ActivityResultContracts.OpenDocument() {
            @NonNull
            @Override
            public android.content.Intent createIntent(@NonNull android.content.Context context, @NonNull String[] input) {
                android.content.Intent i = super.createIntent(context, input);
                i.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                        android.provider.DocumentsContract.buildDocumentUri(
                                "com.android.externalstorage.documents", "primary:Download/DwarfDroid"));
                return i;
            }
        }, this::installZip);
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_mods, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View v, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(v, savedInstanceState);
        spInstance = v.findViewById(R.id.sp_mods_instance);
        tvRunning = v.findViewById(R.id.tv_mods_game_running);
        tvEmpty = v.findViewById(R.id.tv_mods_empty);
        etSearch = v.findViewById(R.id.et_mods_search);
        rv = v.findViewById(R.id.rv_mods);
        rv.setLayoutManager(new LinearLayoutManager(requireContext()));
        rv.setAdapter(adapter);

        GameInstanceManager.requireSingleton().reload();
        instances.clear();
        instances.addAll(GameInstanceManager.requireSingleton().getInstances());
        List<String> names = new ArrayList<>();
        if (instances.isEmpty()) names.add(getString(R.string.no_instances));
        // Several instances: none is picked for the player (changing the wrong one's mods is too
        // easy); a single one is picked at once.
        if (instances.size() > 1) names.add(getString(R.string.mods_choose_instance));
        for (GameInstance gi : instances) names.add(gi.getName());
        ArrayAdapter<String> a = new ArrayAdapter<>(requireContext(), R.layout.spinner_item, names);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spInstance.setAdapter(a);
        spInstance.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View view, int pos, long id) { refresh(); }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a1, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a1, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { refresh(); }
        });
        btnInstall = v.findViewById(R.id.btn_mods_install);
        btnInstall.setOnClickListener(x -> pickZip.launch(new String[]{"application/zip", "application/octet-stream", "*/*"}));
        btnEnableAll = v.findViewById(R.id.btn_mods_enable_all);
        btnDisableAll = v.findViewById(R.id.btn_mods_disable_all);
        btnEnableAll.setOnClickListener(x -> setAllShown(true));
        btnDisableAll.setOnClickListener(x -> setAllShown(false));
    }

    @Override
    public void onResume() {
        super.onResume();
        refresh();   // mods may have been installed or downloaded in the meantime
    }

    @Nullable
    private GameInstance current() {
        int i = spInstance == null ? -1 : spInstance.getSelectedItemPosition();
        if (instances.size() > 1) i--;   // the "choose an instance" line comes first
        return (i >= 0 && i < instances.size()) ? instances.get(i) : null;
    }

    private void refresh() {
        if (rv == null) return;
        rows.clear();
        GameInstance gi = current();
        boolean running = GameActivity.isGameRunning();
        tvRunning.setVisibility(running ? View.VISIBLE : View.GONE);
        editable = gi != null && !running;
        btnEnableAll.setEnabled(editable);
        btnDisableAll.setEnabled(editable);
        btnInstall.setEnabled(editable);
        if (gi == null) {
            tvEmpty.setVisibility(instances.isEmpty() ? View.VISIBLE : View.GONE);
            adapter.notifyDataSetChanged();
            return;
        }
        List<DfMods.Mod> mods = DfMods.installed(gi);
        String q = etSearch.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<DfMods.Mod> on = new ArrayList<>(), off = new ArrayList<>();
        for (DfMods.Mod m : mods) {
            if (!q.isEmpty() && !DfMods.searchText(m).contains(q)) continue;
            (m.active ? on : off).add(m);
        }
        rows.add(getString(R.string.mods_active, on.size()));
        rows.addAll(on);
        rows.add(getString(R.string.mods_inactive, off.size()));
        rows.addAll(off);
        tvEmpty.setVisibility(mods.isEmpty() ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
    }

    private void failed() {
        Toast.makeText(requireContext(), R.string.mods_switch_failed, Toast.LENGTH_SHORT).show();
    }

    private void toggle(DfMods.Mod m, boolean on) {
        GameInstance gi = current();
        if (gi == null) return;
        if (!DfMods.setActive(gi, m, on)) failed();
        refresh();
    }

    /** Every mod shown (the search applies) is switched on, or off. */
    private void setAllShown(boolean on) {
        GameInstance gi = current();
        if (gi == null || !editable) return;
        int n = 0;
        boolean bad = false;
        for (Object o : rows) {
            if (!(o instanceof DfMods.Mod) || ((DfMods.Mod) o).active == on) continue;
            if (DfMods.setActive(gi, (DfMods.Mod) o, on)) n++; else bad = true;
        }
        if (bad) failed();
        else if (n > 0) Toast.makeText(requireContext(),
                getString(on ? R.string.mods_enabled_n : R.string.mods_disabled_n, n), Toast.LENGTH_LONG).show();
        refresh();
    }

    // ---- install from a ZIP ----

    private void installZip(@Nullable Uri uri) {
        GameInstance gi = current();
        if (uri == null || gi == null) return;
        String zipName = displayName(uri);
        String fallback = zipName != null && zipName.toLowerCase(Locale.ROOT).endsWith(".zip")
                ? zipName.substring(0, zipName.length() - 4) : (zipName != null ? zipName : "mod");
        android.content.Context app = requireContext().getApplicationContext();
        androidx.appcompat.app.AlertDialog wait = new MaterialAlertDialogBuilder(requireContext())
                .setMessage(R.string.mods_installing)
                .setCancelable(false)
                .show();
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        new Thread(() -> {
            String message;
            File cache = new File(app.getCacheDir(), "mods_screen_import.zip");
            try {
                try (InputStream in = app.getContentResolver().openInputStream(uri);
                     FileOutputStream out = new FileOutputStream(cache)) {
                    if (in == null) throw new java.io.IOException("cannot open the file");
                    byte[] b = new byte[65536];
                    int n;
                    while ((n = in.read(b)) != -1) out.write(b, 0, n);
                }
                ModImporter.Result r = ModImporter.importZip(cache, DfMods.modsDir(gi), fallback);
                message = r.imported.isEmpty()
                        ? app.getString(R.string.mods_install_failed, String.join("; ", r.errors))
                        : app.getString(R.string.mods_installed, String.join(", ", r.imported));
            } catch (Exception e) {
                message = app.getString(R.string.mods_install_failed, String.valueOf(e.getMessage()));
            } finally {
                //noinspection ResultOfMethodCallIgnored
                cache.delete();
            }
            String m = message;
            main.post(() -> {
                wait.dismiss();
                if (!isAdded()) { Toast.makeText(app, m, Toast.LENGTH_LONG).show(); return; }
                new MaterialAlertDialogBuilder(requireContext())
                        .setMessage(m)
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
                refresh();
            });
        }, "df-mod-import").start();
    }

    @Nullable
    private String displayName(Uri uri) {
        try (android.database.Cursor c = requireContext().getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (RuntimeException ignored) {
            // the file name is only a fallback for the mod's folder name
        }
        return null;
    }

    private void confirmDelete(DfMods.Mod m) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.mod_delete_title, m.name))
                .setMessage(R.string.mod_delete_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.mod_delete_confirm, (d, w) -> {
                    if (!DfMods.delete(m)) failed();
                    refresh();
                })
                .show();
    }

    private void showDetails(DfMods.Mod m) {
        StringBuilder sb = new StringBuilder();
        if (!m.author.isEmpty()) sb.append(getString(R.string.mods_author, m.author)).append('\n');
        if (!m.version.isEmpty()) sb.append(getString(R.string.mods_mod_version, m.version)).append('\n');
        if (m.workshopId > 0) sb.append(getString(R.string.mods_workshop_item, m.workshopId)).append('\n');
        sb.append(getString(R.string.mods_folder, m.folder.getName()));
        if (!m.description.isEmpty()) {
            String d = m.description.trim();
            if (d.length() > 600) d = d.substring(0, 600) + "…";
            sb.append("\n\n").append(d);
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(m.name)
                .setMessage(sb.toString())
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private final RecyclerView.Adapter<RecyclerView.ViewHolder> adapter = new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        @NonNull @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_mod, parent, false);
            return new RecyclerView.ViewHolder(v) {};
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int pos) {
            View v = h.itemView;
            Object item = rows.get(pos);
            TextView header = v.findViewById(R.id.tv_mod_header);
            View row = v.findViewById(R.id.row_mod);
            if (item instanceof String) {
                header.setVisibility(View.VISIBLE);
                header.setText((String) item);
                row.setVisibility(View.GONE);
                return;
            }
            header.setVisibility(View.GONE);
            row.setVisibility(View.VISIBLE);
            DfMods.Mod m = (DfMods.Mod) item;
            TextView name = v.findViewById(R.id.tv_mod_name), sub = v.findViewById(R.id.tv_mod_sub);
            MaterialSwitch sw = v.findViewById(R.id.sw_mod);
            ImageButton del = v.findViewById(R.id.btn_mod_delete);

            name.setText(m.name);
            StringBuilder s = new StringBuilder();
            if (!m.version.isEmpty()) s.append(m.version);
            if (!m.author.isEmpty()) s.append(s.length() > 0 ? " · " : "").append(m.author);
            sub.setText(s);
            sub.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);

            sw.setOnCheckedChangeListener(null);
            sw.setChecked(m.active);
            sw.setEnabled(editable);
            sw.setOnCheckedChangeListener((b, on) -> toggle(m, on));

            del.setEnabled(editable);
            del.setOnClickListener(x -> confirmDelete(m));
            row.setOnClickListener(x -> showDetails(m));
        }

        @Override public int getItemCount() { return rows.size(); }
    };
}
