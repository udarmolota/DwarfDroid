package com.dwarfdroid.fragments;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.system.ErrnoException;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.dwarfdroid.AppStorage;
import com.dwarfdroid.GameActivity;
import com.dwarfdroid.GameLauncher;
import com.dwarfdroid.InstallerService;
import com.dwarfdroid.LauncherPreferences;
import com.dwarfdroid.R;
import com.dwarfdroid.game.GameInstance;
import com.dwarfdroid.game.GameInstanceManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

public class LauncherFragment extends Fragment {

    private static final String TAG = "DwarfDroid/LauncherFrag";
    private static final int MAX_LOG_LINES = 500;

    private RecyclerView rvInstances;
    private View emptyCard;
    private volatile String pendingInstallName;   // ZIP instance being installed → GPU driver advisor
    private Button btnClearLog;
    private TextView tvLog;
    private ScrollView scrollLog;

    private final List<GameInstance> instances = new ArrayList<>();
    private RecyclerView.Adapter<RecyclerView.ViewHolder> instanceAdapter;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private int logLineCount = 0;
    private boolean receiverRegistered = false;

    private final ActivityResultLauncher<String[]> zipPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(),
                    uri -> { if (uri != null) onZipSelected(uri); });

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_launcher, container, false);
    }

    @Override
    public void onViewCreated(View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        rvInstances        = view.findViewById(R.id.rv_instances);
        emptyCard          = view.findViewById(R.id.launcher_empty_card);
        // The empty-state card: the wiki's quick start, and the Steam download (the bottom bar's
        // Game tab).
        view.findViewById(R.id.btn_empty_quick_start).setOnClickListener(v ->
                androidx.navigation.Navigation.findNavController(v).navigate(R.id.action_open_wiki,
                        com.dwarfdroid.fragments.WikiFragment.section("quick-start")));
        view.findViewById(R.id.btn_empty_pc).setOnClickListener(v ->
                androidx.navigation.Navigation.findNavController(v).navigate(R.id.action_open_wiki,
                        com.dwarfdroid.fragments.WikiFragment.section("pc-download")));
        // The Game tab is a bottom-bar screen: select its tab, as a tap on the bar would. Navigating
        // to it with an action stacked it on top of the home screen, and the bar's Home then did
        // not bring the home screen back.
        view.findViewById(R.id.btn_empty_steam).setOnClickListener(v -> {
            com.google.android.material.bottomnavigation.BottomNavigationView bar =
                    requireActivity().findViewById(R.id.bottom_nav);
            if (bar != null) bar.setSelectedItemId(R.id.game_download_fragment);
            else androidx.navigation.Navigation.findNavController(v).navigate(R.id.action_download_game);
        });
        btnClearLog        = view.findViewById(R.id.btn_clear_log);
        tvLog              = view.findViewById(R.id.tv_log);
        scrollLog          = view.findViewById(R.id.scroll_log);

        rvInstances.setLayoutManager(new LinearLayoutManager(requireContext()));
        instanceAdapter = buildInstanceAdapter();
        rvInstances.setAdapter(instanceAdapter);

        // ZIP install is now ONLY in the drawer's "Add Instance" (which lets you name the instance
        // and refuses to overwrite). The launcher's name-less install button was a redundant subset.
        btnClearLog.setOnClickListener(v -> clearLog());

        // Hook up the log callback from GameLauncher
        GameLauncher.setLogCallback(line -> appendLog(line));

        if (!LauncherPreferences.requireSingleton().areDependenciesInstalled()) {
            appendLog("Installing renderer libraries...");
            InstallerService.startInstallDeps(requireContext());
        }
        maybeShowReleaseNotes();
        showNews(view);
    }

    /**
     * "What's new", shown once per installed version - after an update AND after a fresh install,
     * as in ValDroid and Zomdroid: a clean install is a common way to update, and treating those
     * players as newcomers would hide the notes from exactly them. The text ships in strings.xml
     * instead of being fetched, so it does not depend on the network being up at that moment.
     */
    private void maybeShowReleaseNotes() {
        LauncherPreferences lp = LauncherPreferences.requireSingleton();
        String current = com.dwarfdroid.BuildConfig.VERSION_NAME;
        if (current.equals(lp.getReleaseNotesShownFor())) return;
        lp.setReleaseNotesShownFor(current);
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.release_notes_title, current))
                .setMessage(R.string.release_notes_body)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    @Override
    public void onResume() {
        super.onResume();
        // Re-register the installer receiver and re-read disk state every time the
        // fragment becomes visible. This is what makes the Launch button switch to
        // enabled right after an instance finishes installing — without it, the
        // button only refreshed in onViewCreated and stayed disabled until the app
        // was restarted (no onResume = no refresh on return from other screens).
        registerInstallerReceiver();
        refreshInstances();
    }

    @Override
    public void onPause() {
        super.onPause();
        unregisterInstallerReceiver();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        GameLauncher.setLogCallback(null);
        unregisterInstallerReceiver();
    }

    // ---- Instances ----------------------------------------------------------

    /** Fetched once per app start; later visits to the home screen show what is cached. */
    private static boolean newsFetched;

    /**
     * Dwarf Fortress news under the instances (from OxyDroid): the cached posts at once, then fresh
     * ones from Steam once per app start (SteamNews). A tap opens the post on Steam.
     */
    private void showNews(View view) {
        android.content.Context app = requireContext().getApplicationContext();
        fillNews(view, com.dwarfdroid.SteamNews.cached(app));
        if (newsFetched) return;
        newsFetched = true;
        new Thread(() -> {
            List<com.dwarfdroid.SteamNews.Item> fresh = com.dwarfdroid.SteamNews.fetch(app);
            if (fresh != null) mainHandler.post(() -> { if (isAdded() && getView() != null) fillNews(getView(), fresh); });
        }, "df-news").start();
    }

    private void fillNews(View view, List<com.dwarfdroid.SteamNews.Item> items) {
        ViewGroup list = view.findViewById(R.id.ll_news_items);
        list.removeAllViews();
        view.findViewById(R.id.ll_news).setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        android.content.Context app = requireContext().getApplicationContext();
        int width = getResources().getDisplayMetrics().widthPixels;
        java.text.DateFormat df = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM);
        for (com.dwarfdroid.SteamNews.Item item : items) {
            View card = LayoutInflater.from(requireContext()).inflate(R.layout.item_news, list, false);
            ((TextView) card.findViewById(R.id.tv_news_date)).setText(df.format(new java.util.Date(item.date * 1000)));
            ((TextView) card.findViewById(R.id.tv_news_title)).setText(item.title);
            TextView snippet = card.findViewById(R.id.tv_news_snippet);
            snippet.setText(item.snippet);
            snippet.setVisibility(item.snippet.isEmpty() ? View.GONE : View.VISIBLE);
            card.setOnClickListener(v -> {
                try {
                    startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(item.link)));
                } catch (Exception ignored) {}   // no browser
            });
            android.widget.ImageView image = card.findViewById(R.id.iv_news_image);
            new Thread(() -> {
                android.graphics.Bitmap bmp = com.dwarfdroid.SteamNews.image(app, item.imageUrl, width);
                if (bmp != null) mainHandler.post(() -> { image.setImageBitmap(bmp); image.setVisibility(View.VISIBLE); });
            }, "df-news-image").start();
            list.addView(card);
        }
    }

    private void refreshInstances() {
        GameInstanceManager.requireSingleton().reload();
        instances.clear();
        instances.addAll(GameInstanceManager.requireSingleton().getInstances());
        if (instanceAdapter != null) instanceAdapter.notifyDataSetChanged();
        if (emptyCard != null)
            emptyCard.setVisibility(instances.isEmpty() ? View.VISIBLE : View.GONE);
    }

    /** One card per instance: name + a settings (gear) button + a Launch button. */
    private RecyclerView.Adapter<RecyclerView.ViewHolder> buildInstanceAdapter() {
        return new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @NonNull
            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
                View v = LayoutInflater.from(parent.getContext())
                        .inflate(R.layout.game_instance_item, parent, false);
                return new RecyclerView.ViewHolder(v) {};
            }

            @Override
            public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
                GameInstance gi = instances.get(position);
                View v = holder.itemView;
                TextView name = v.findViewById(R.id.instance_item_name);
                ImageButton more = v.findViewById(R.id.instance_item_more);
                ImageButton settings = v.findViewById(R.id.instance_item_settings);
                ImageButton launch = v.findViewById(R.id.instance_item_launch);

                // Flag an incomplete game copy (missing Data/Core etc.) right in the list, so the user
                // sees it before tapping Launch. Cheap (a few File.isFile checks). launchInstance()
                // still explains what's missing if they tap it.
                name.setText(gi.isComplete() ? gi.getName() : gi.getName() + "  ⚠ incomplete");
                // The game's version under the name ("version 53.17"). Reading it from the program the first time
                // takes a moment, so that happens off the UI thread; after that it is cached.
                TextView version = v.findViewById(R.id.instance_item_version);
                version.setTag(gi.getName());
                String ver = gi.cachedDwarfFortressVersion();
                showVersion(version, ver);
                if (ver == null) {
                    new Thread(() -> {
                        String found = gi.getDwarfFortressVersion();
                        version.post(() -> {
                            if (gi.getName().equals(version.getTag())) showVersion(version, found);
                        });
                    }, "df-version").start();
                }

                launch.setOnClickListener(x -> launchInstance(gi));
                settings.setOnClickListener(x -> openInstanceSettings(gi));   // gear = straight to Settings
                more.setOnClickListener(x -> showInstanceMenu(more, gi));     // ⋮ = Manage storage / Delete
            }

            @Override
            public int getItemCount() { return instances.size(); }
        };
    }

    private static void showVersion(TextView tv, @androidx.annotation.Nullable String version) {
        tv.setVisibility(version != null ? View.VISIBLE : View.GONE);
        if (version != null) tv.setText(tv.getContext().getString(R.string.instance_version, version));
    }

    /** ⋮ button → a small menu: Manage storage / Delete instance. Settings now opens directly from
     *  the gear icon, so it's no longer in here. */
    private void showInstanceMenu(View anchor, GameInstance gi) {
        android.widget.PopupMenu pm = new android.widget.PopupMenu(requireContext(), anchor);
        pm.getMenuInflater().inflate(R.menu.menu_game_instance, pm.getMenu());
        pm.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.action_instance_storage)  { openInstanceStorage(gi); return true; }
            if (id == R.id.action_instance_delete)   { confirmDeleteInstance(gi); return true; }
            return false;
        });
        pm.show();
    }

    private void openInstanceSettings(GameInstance gi) {
        Bundle b = new Bundle();
        b.putString(SettingsFragment.ARG_INSTANCE, gi.getName());
        Navigation.findNavController(requireView()).navigate(R.id.action_settings, b);
    }

    /** Open the system Documents UI directly at this instance's folder — the only way in now that the
     *  drawer's global "Manage storage" is gone (it duplicated this, unscoped). Falls back to the
     *  storage root if a file manager doesn't honour a folder-level view. */
    private void openInstanceStorage(GameInstance gi) {
        String docId = AppStorage.requireSingleton().getInstanceDir(gi.getName()).getAbsolutePath();
        try {
            android.net.Uri uri = android.provider.DocumentsContract.buildDocumentUri(
                    com.dwarfdroid.C.STORAGE_PROVIDER_AUTHORITY, docId);
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW);
            i.setDataAndType(uri, "vnd.android.document/directory");
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            startActivity(i);
        } catch (Exception e) {
            try {   // fallback: open the storage root (like the drawer's Manage Storage)
                android.net.Uri root = android.provider.DocumentsContract.buildRootsUri(
                        com.dwarfdroid.C.STORAGE_PROVIDER_AUTHORITY);
                android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW);
                i.setDataAndType(root, "vnd.android.document/root");
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception ignore) {
                android.widget.Toast.makeText(requireContext(),
                        "No file manager to open storage", android.widget.Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void confirmDeleteInstance(GameInstance gi) {
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.delete_instance))
                .setMessage(getString(R.string.delete_instance_confirm, gi.getName()))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.delete_instance, (d, w) -> deleteInstance(gi))
                .show();
    }

    private void deleteInstance(GameInstance gi) {
        final String name = gi.getName();
        final java.io.File dir = AppStorage.requireSingleton().getInstanceDir(name);
        appendLog("Deleting instance: " + name + "…");
        new Thread(() -> {
            java.util.List<String> failed = new java.util.ArrayList<>();
            deleteRecursive(dir, failed);
            final boolean gone = !dir.exists();
            com.dwarfdroid.InstanceSettings.delete(name);   // drop its per-instance settings keys
            LauncherPreferences lp = LauncherPreferences.requireSingleton();
            if (name.equals(lp.getLastInstanceName())) lp.setLastInstanceName("");
            mainHandler.post(() -> {
                if (gone && failed.isEmpty()) {
                    appendLog("Deleted instance: " + name);
                } else {
                    appendLog("Deleted instance: " + name + " — WARNING: " + failed.size()
                            + " item(s) could not be removed (left in " + dir.getAbsolutePath() + ")");
                    int show = Math.min(failed.size(), 8);
                    for (int i = 0; i < show; i++) appendLog("  ! " + failed.get(i));
                    if (failed.size() > show) appendLog("  … and " + (failed.size() - show) + " more");
                }
                refreshInstances();
            });
        }, "rd-delete-instance").start();
    }

    /**
     * Recursively delete {@code f}, collecting paths that could not be removed into {@code failed}.
     * Symlinks are deleted as links (we never follow them into their target — RimWorld depots
     * contain symlinks, and following them both wastes work and could touch files outside the
     * instance). Read-only entries are force-made-writable first. We attempt EVERY entry even if
     * some fail, so one stubborn file no longer strands its whole parent subtree.
     */
    private static void deleteRecursive(java.io.File f, java.util.List<String> failed) {
        if (f == null) return;
        java.nio.file.Path p = f.toPath();
        boolean isLink = java.nio.file.Files.isSymbolicLink(p);
        if (!isLink && f.isDirectory()) {
            java.io.File[] kids = f.listFiles();
            if (kids != null) for (java.io.File k : kids) deleteRecursive(k, failed);
        }
        try {
            //noinspection ResultOfMethodCallIgnored
            f.setWritable(true);
        } catch (Exception ignored) { /* best effort */ }
        try {
            java.nio.file.Files.deleteIfExists(p);   // removes the link itself for symlinks
        } catch (Exception e) {
            failed.add(f.getAbsolutePath() + " (" + e.getClass().getSimpleName()
                    + ": " + e.getMessage() + ")");
        }
    }

    // ---- Launch -------------------------------------------------------------

    private void launchInstance(GameInstance gi) {
        if (gi == null) return;
        // Block launching a game copy that's missing base content (Data/Core etc.) — it would just
        // reach RimWorld's ModLister and crash to a black screen, looking like an app bug. Tell the
        // user it's their files. isInstalled() stays lenient so the instance still shows in the list.
        java.util.List<String> missing = gi.missingCoreFiles();
        if (!missing.isEmpty()) {
            new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.incomplete_game_title)
                    .setMessage(getString(R.string.incomplete_game_msg, String.join("\n", missing)))
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        LauncherPreferences.requireSingleton().setLastInstanceName(gi.getName());
        clearLog();

        android.content.Intent gameIntent = new android.content.Intent(requireContext(), GameActivity.class);
        gameIntent.putExtra(GameActivity.EXTRA_INSTANCE_NAME, gi.getName());   // per-instance scale + controls
        requireContext().startActivity(gameIntent);

        new Thread(() -> {
            try {
                GameLauncher.launch(gi);
            } catch (ErrnoException e) {
                Log.e(TAG, "Launch failed", e);
                appendLog("ERROR: " + e.getMessage());
            }
        }).start();
    }

    // ---- Install from ZIP ---------------------------------------------------

    private void onZipSelected(Uri uri) {
        new Thread(() -> {
            try {
                File cacheZip = new File(requireContext().getCacheDir(), "instance.zip");
                try (InputStream in = requireContext().getContentResolver().openInputStream(uri);
                     FileOutputStream out = new FileOutputStream(cacheZip)) {
                    byte[] buf = new byte[65536];
                    int len;
                    while ((len = in.read(buf)) > 0) out.write(buf, 0, len);
                }
                String instanceName = guessInstanceName(uri);
                pendingInstallName = instanceName;
                mainHandler.post(() -> appendLog("Installing: " + instanceName + "..."));
                InstallerService.startInstallInstance(requireContext(),
                        cacheZip.getAbsolutePath(), instanceName);
            } catch (Exception e) {
                Log.e(TAG, "Failed to copy zip", e);
                appendLog("ERROR: " + e.getMessage());
            }
        }).start();
    }

    private String guessInstanceName(Uri uri) {
        try (android.database.Cursor c = requireContext().getContentResolver().query(
                uri, new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null) {
                    if (name.toLowerCase().endsWith(".zip"))
                        name = name.substring(0, name.length() - 4);
                    return name;
                }
            }
        } catch (Exception ignored) {}
        return "rimworld";
    }

    /** After a ZIP install: nothing to advise. (PriDroid picked a GPU driver here; Dwarf Fortress
     *  draws on the CPU, so the driver does not matter.) */
    private void adviseDriverForPendingInstall() {
        pendingInstallName = null;
    }

    // ---- Installer broadcast ------------------------------------------------

    private final BroadcastReceiver installerReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            String msg = intent.getStringExtra(InstallerService.EXTRA_MESSAGE);
            String action = intent.getAction();
            if (InstallerService.BROADCAST_PROGRESS.equals(action)) {
                // Step lines (with percentages) are for the install dialog; the log keeps the details.
                if (!intent.getBooleanExtra(InstallerService.EXTRA_STEP, false)) appendLog(msg);
            } else if (InstallerService.BROADCAST_DONE.equals(action)) {
                appendLog(msg);
                refreshInstances();
                adviseDriverForPendingInstall();
            } else if (InstallerService.BROADCAST_ERROR.equals(action)) {
                appendLog("ERROR: " + msg);
            }
        }
    };

    private void registerInstallerReceiver() {
        if (receiverRegistered) return;
        IntentFilter f = new IntentFilter();
        f.addAction(InstallerService.BROADCAST_PROGRESS);
        f.addAction(InstallerService.BROADCAST_DONE);
        f.addAction(InstallerService.BROADCAST_ERROR);
        requireContext().registerReceiver(installerReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        receiverRegistered = true;
    }

    private void unregisterInstallerReceiver() {
        if (!receiverRegistered) return;
        try {
            requireContext().unregisterReceiver(installerReceiver);
        } catch (IllegalArgumentException ignored) {
            // Already unregistered — safe to ignore.
        }
        receiverRegistered = false;
    }

    // ---- Log ----------------------------------------------------------------

    public void appendLog(String line) {
        if (line == null) return;
        mainHandler.post(() -> {
            // Cap the number of lines so the UI doesn't slow down
            if (logLineCount >= MAX_LOG_LINES) {
                String current = tvLog.getText().toString();
                int newline = current.indexOf('\n');
                if (newline >= 0) {
                    tvLog.setText(current.substring(newline + 1));
                    logLineCount--;
                }
            }
            tvLog.append(line + "\n");
            logLineCount++;
            updateLogVisibility();
            scrollLog.post(() -> scrollLog.fullScroll(View.FOCUS_DOWN));
        });
    }

    private void clearLog() {
        mainHandler.post(() -> {
            tvLog.setText("");
            logLineCount = 0;
            updateLogVisibility();
        });
    }

    /** The log's header and box take room only while there is something in the log. */
    private void updateLogVisibility() {
        View root = getView();
        if (root == null || tvLog == null) return;
        int vis = tvLog.getText().length() > 0 ? View.VISIBLE : View.GONE;
        View header = root.findViewById(R.id.ll_log_header);
        if (header != null) header.setVisibility(vis);
        scrollLog.setVisibility(vis);
    }
}
