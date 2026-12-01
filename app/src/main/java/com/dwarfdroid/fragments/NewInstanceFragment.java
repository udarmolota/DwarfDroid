package com.dwarfdroid.fragments;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.fragment.app.Fragment;
import androidx.navigation.Navigation;

import com.dwarfdroid.InstallerService;
import com.dwarfdroid.R;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

public class NewInstanceFragment extends Fragment {

    // The instance name is a directory name inside the built-in X server's Unix-socket path
    // (<home>/instances/<name>/tmp/.X11-unix/X0). Android's sun_path is only 108 bytes and our
    // native binder silently truncates an over-long path, so a long name makes the X server fail
    // to bind and the whole launch crashes with "Failed to allocate XConnectorEpoll" — the game
    // never starts (seen on a Mi 10T Pro, 2026-07-23, whose name was auto-filled from a long zip
    // filename). Cap the name well under the byte budget: the fixed prefix+suffix take ~59 bytes,
    // leaving ~48; 40 keeps a margin for work-profile/cloned-app user dirs (/data/user/<n>/...).
    private static final int MAX_NAME_LEN = 40;

    private EditText etInstanceName;
    private Button   btnPickZip;
    private Button   btnInstall;
    private TextView tvSelectedZip;

    private Uri selectedZipUri;
    private String lastInstanceName;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    /** The install dialog (Zomdroid-style): the current step and a progress bar. */
    @androidx.annotation.Nullable private androidx.appcompat.app.AlertDialog progressDialog;
    @androidx.annotation.Nullable private TextView progressStep;
    @androidx.annotation.Nullable private com.google.android.material.progressindicator.LinearProgressIndicator progressBar;

    private void showProgress(String step, int percent) {
        if (!isAdded()) return;
        if (progressDialog == null) {
            View box = getLayoutInflater().inflate(R.layout.dialog_install_progress, null);
            progressStep = box.findViewById(R.id.tv_install_step);
            progressBar = box.findViewById(R.id.lpi_install);
            progressDialog = new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.install_progress_title)
                    .setView(box)
                    .setCancelable(false)
                    .show();
        }
        if (progressStep != null) progressStep.setText(step);
        if (progressBar != null) {
            boolean wantIndeterminate = percent < 0;
            if (progressBar.isIndeterminate() != wantIndeterminate) {
                progressBar.setVisibility(View.INVISIBLE);   // switching mode needs it hidden
                progressBar.setIndeterminate(wantIndeterminate);
                progressBar.setVisibility(View.VISIBLE);
            }
            if (!wantIndeterminate) progressBar.setProgressCompat(percent, true);
        }
    }

    private void hideProgress() {
        if (progressDialog != null) progressDialog.dismiss();
        progressDialog = null;
        progressStep = null;
        progressBar = null;
    }

    private final BroadcastReceiver installerReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            String action = intent.getAction();
            if (InstallerService.BROADCAST_PROGRESS.equals(action)) {
                if (!intent.getBooleanExtra(InstallerService.EXTRA_STEP, false)) return;   // log-only line
                String step = intent.getStringExtra(InstallerService.EXTRA_MESSAGE);
                int pct = intent.getIntExtra(InstallerService.EXTRA_PERCENT, -1);
                mainHandler.post(() -> showProgress(step, pct));
            } else if (InstallerService.BROADCAST_DONE.equals(action)) {
                mainHandler.post(NewInstanceFragment.this::hideProgress);
                adviseDriverThenLeave();
            } else if (InstallerService.BROADCAST_ERROR.equals(action)) {
                mainHandler.post(() -> {
                    hideProgress();
                    btnInstall.setEnabled(true);
                    btnInstall.setText(R.string.install);
                    String msg = intent.getStringExtra(InstallerService.EXTRA_MESSAGE);
                    if (!isAdded()) return;
                    // A dialog the player closes, not a toast or a field hint that vanishes: the
                    // reason (e.g. "this is the Windows version") has to be read.
                    new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.install_failed_title)
                            .setMessage(msg != null ? msg : getString(R.string.error_name_required))
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                });
            }
        }
    };

    private final ActivityResultLauncher<String[]> zipPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri == null) return;
                selectedZipUri = uri;
                tvSelectedZip.setText(uri.getLastPathSegment());
                // Deliberately do NOT auto-fill the name from the zip filename: repack zips carry
                // very long names that blow the X-socket path budget (see MAX_NAME_LEN). The field
                // is pre-filled with a short free default in onViewCreated; the user can still edit
                // it, and startInstall enforces the length + collision checks.
                if (etInstanceName.getText().toString().trim().isEmpty()) {
                    etInstanceName.setText(freeDefaultName());
                }
                btnInstall.setEnabled(true);
            });

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_new_instance, container, false);
    }

    @Override
    public void onViewCreated(View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        etInstanceName = view.findViewById(R.id.et_instance_name);
        btnPickZip     = view.findViewById(R.id.btn_pick_zip);
        btnInstall     = view.findViewById(R.id.btn_install);
        tvSelectedZip  = view.findViewById(R.id.tv_selected_zip);

        btnInstall.setEnabled(false);

        // Pre-fill a short, always-fits default so most users just tap Install and never hit the
        // name-length limit; the field stays editable for anyone who wants a custom name.
        if (etInstanceName.getText().toString().trim().isEmpty()) {
            etInstanceName.setText(freeDefaultName());
        }

        // A .zip of the game's Linux folder (dwarfort somewhere inside).
        btnPickZip.setOnClickListener(v -> zipPicker.launch(com.dwarfdroid.C.mime.GAME_ARCHIVE));

        btnInstall.setOnClickListener(v -> startInstall());

        IntentFilter f = new IntentFilter();
        f.addAction(InstallerService.BROADCAST_PROGRESS);
        f.addAction(InstallerService.BROADCAST_DONE);
        f.addAction(InstallerService.BROADCAST_ERROR);
        requireContext().registerReceiver(installerReceiver, f, Context.RECEIVER_NOT_EXPORTED);
    }

    /** The picked file's size from the document provider, or -1. */
    private long zipSize(Uri uri) {
        try (android.database.Cursor c = requireContext().getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (RuntimeException ignored) {}
        return -1;
    }

    @Override
    public void onDestroyView() {
        hideProgress();
        super.onDestroyView();
        requireContext().unregisterReceiver(installerReceiver);
    }

    /** On install success: back to the launcher. (PriDroid set a recommended GPU driver here;
     *  Dwarf Fortress draws on the CPU.) */
    private void adviseDriverThenLeave() {
        mainHandler.post(() -> {
            if (isAdded() && getView() != null) Navigation.findNavController(requireView()).popBackStack();
        });
    }

    /** "RimWorld", or "RimWorld-2"/"-3"/... — the first name with no existing instance directory.
     *  Lives in AppStorage so the Steam download screen pre-fills the same default. */
    private static String freeDefaultName() {
        return com.dwarfdroid.AppStorage.freeDefaultInstanceName();
    }

    private void startInstall() {
        if (selectedZipUri == null) return;
        String rawName = etInstanceName.getText().toString().trim();
        // Instance name = directory name = part of every game path. RimWorld 1.6 loads mod audio
        // via UnityWebRequest/curl "file://" URLs WITHOUT escaping, so a space (or other URL-hostile
        // char) in the path silently kills all mod sounds ("Curl error 3: URL rejected", found
        // 2026-07-11). Sanitize to a URL/path-safe name up front.
        final String instanceName = rawName.replaceAll("[^A-Za-z0-9._-]+", "-")
                                           .replaceAll("^-+|-+$", "");
        if (instanceName.isEmpty()) {
            etInstanceName.setError(getString(R.string.error_name_required));
            return;
        }
        // Cap the length so the X-socket path can't overflow sun_path (see MAX_NAME_LEN).
        if (instanceName.length() > MAX_NAME_LEN) {
            etInstanceName.setError(getString(R.string.error_name_too_long, MAX_NAME_LEN));
            return;
        }
        // Refuse a name whose instance directory already exists, so we never install over (or beside)
        // an existing instance. InstallerService double-checks, but catching it here gives a clear
        // field error instead of a late broadcast failure.
        if (com.dwarfdroid.AppStorage.requireSingleton().getInstanceDir(instanceName).exists()) {
            etInstanceName.setError(getString(R.string.error_name_exists));
            return;
        }

        lastInstanceName = instanceName;
        btnInstall.setEnabled(false);
        btnInstall.setText(R.string.installing);

        // Grab the context HERE, on the UI thread: copying the zip takes long enough for the user to
        // leave the screen, and requireContext()/requireActivity() from the worker then throw
        // IllegalStateException ("Fragment not attached") — an uncaught crash on a background thread,
        // seen in a tester's log. The application context outlives the fragment; UI touches go
        // through mainHandler behind an isAdded() check.
        final android.content.Context appCtx = requireContext().getApplicationContext();
        final String copying = getString(R.string.install_step_copy);
        final long size = zipSize(selectedZipUri);
        showProgress(copying, size > 0 ? 0 : -1);
        new Thread(() -> {
            try {
                File cacheZip = new File(appCtx.getCacheDir(), "instance.zip");
                try (InputStream in = appCtx.getContentResolver()
                        .openInputStream(selectedZipUri);
                     FileOutputStream out = new FileOutputStream(cacheZip)) {
                    byte[] buf = new byte[65536];
                    int len;
                    long done = 0;
                    int shown = 0;
                    while ((len = in.read(buf)) != -1) {
                        out.write(buf, 0, len);
                        done += len;
                        if (size > 0) {
                            int pct = (int) (done * 100 / size);
                            if (pct > shown) {
                                shown = pct;
                                final int p = pct;
                                mainHandler.post(() -> showProgress(copying, p));
                            }
                        }
                    }
                }
                InstallerService.startInstallInstance(
                        appCtx, cacheZip.getAbsolutePath(), instanceName);
            } catch (Exception e) {
                // A copy that broke off is of no use: do not leave it in the cache.
                //noinspection ResultOfMethodCallIgnored
                new File(appCtx.getCacheDir(), "instance.zip").delete();
                mainHandler.post(() -> {
                    hideProgress();
                    if (!isAdded() || getView() == null) return;
                    btnInstall.setEnabled(true);
                    btnInstall.setText(R.string.install);
                });
            }
        }).start();
    }
}
