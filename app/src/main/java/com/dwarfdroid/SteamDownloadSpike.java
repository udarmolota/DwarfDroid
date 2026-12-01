package com.dwarfdroid;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import in.dragonbra.javasteam.depotdownloader.DepotDownloader;
import in.dragonbra.javasteam.depotdownloader.IDownloadListener;
import in.dragonbra.javasteam.depotdownloader.data.AppItem;
import in.dragonbra.javasteam.depotdownloader.data.DownloadItem;
import in.dragonbra.javasteam.enums.EResult;
import in.dragonbra.javasteam.steam.authentication.AuthPollResult;
import in.dragonbra.javasteam.steam.authentication.AuthSessionDetails;
import in.dragonbra.javasteam.steam.authentication.CredentialsAuthSession;
import in.dragonbra.javasteam.steam.authentication.IAuthenticator;
import in.dragonbra.javasteam.steam.authentication.SteamAuthentication;
import in.dragonbra.javasteam.steam.handlers.steamapps.License;
import in.dragonbra.javasteam.steam.handlers.steamapps.callback.LicenseListCallback;
import in.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails;
import in.dragonbra.javasteam.steam.handlers.steamuser.SteamUser;
import in.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback;
import in.dragonbra.javasteam.steam.steamclient.SteamClient;
import in.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager;
import in.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback;
import in.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback;
import in.dragonbra.javasteam.util.log.DefaultLogListener;
import in.dragonbra.javasteam.util.log.LogManager;

import com.dwarfdroid.game.GameInstanceManager;

import java.io.File;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * In-app Steam download of Dwarf Fortress (the bottom bar's Game tab), on JavaSteam's high-level
 * {@link DepotDownloader}; inherited from RimDroid's downloader and reduced to the one game.
 *
 * Equivalent of {@code DepotDownloader -app 975370 -depot 975371 -depot 975373}: depot 975371 is the
 * data shared by every platform ({@code data/}, about 1.4 GB, mostly sound), 975373 the Linux x86_64
 * binaries ({@code dwarfort}, {@code libg_src_lib.so}, FMOD). 975372, the Windows binaries, is not
 * wanted. Both are taken at the newest build of the public branch. The game is paid, so the
 * account must own it: log in (credentials, then the Steam Mobile approval push or a Steam Guard
 * code), receive the account's licences, then download straight into instances/&lt;name&gt;.
 *
 * NO token storage: the refresh token is kept ONLY in memory (a field) for this run, never written
 * to disk. The in-memory copy lets us re-logon transparently after a transient CM disconnect
 * WITHOUT another Steam Mobile approval.
 *
 * Resilience: the CM websocket can drop (e.g. the app is briefly backgrounded for the Steam Mobile
 * approval), so we reconnect and retry the download up to {@link #MAX_DOWNLOAD_ATTEMPTS} times.
 * DepotDownloader's cache in the instance folder lets a retry, or a new run with the same instance
 * name, continue instead of starting again.
 *
 * Run on a BACKGROUND thread (blocks in a callback loop + awaitCompletion). Pure network client.
 */
public class SteamDownloadSpike implements Runnable, IDownloadListener, Cancellable {

    private static final String TAG = "DwarfDroid/SteamDL";

    /** Dwarf Fortress on Steam. */
    public static final int DF_APP_ID = 975370;
    /** Data shared by all platforms: data/ (art, init, sound, vanilla). */
    private static final int DF_DATA_DEPOT = 975371;
    /** Linux x86_64 binaries: dwarfort, libg_src_lib.so, libfmod*.so.14, libsteam_api.so. */
    private static final int DF_LINUX_DEPOT = 975373;

    private static final int MAX_DOWNLOAD_ATTEMPTS = 3;
    /** Re-tries of the INITIAL sign-in if the CM connection drops mid-approval (Steam-Mobile excursion). */
    private static final int MAX_AUTH_ATTEMPTS = 3;

    public interface Listener {
        /** Steam Guard code prompt (only if the account is not approved via the Steam Mobile push). */
        CompletableFuture<String> requestSteamGuardCode(boolean previousWrong, String email);
        /** Human-readable progress line for an on-screen status view (NOT a toast). */
        void onProgress(String message);
        /** Overall depot progress 0..100 (for a determinate progress bar). Default no-op so older
         *  listeners need not implement it. */
        default void onPercent(int percent) {}
        /** Terminal message (success or error). */
        void onDone(String message);
    }

    // Concurrency caps for DepotDownloader (library defaults are 8/8). JavaSteam's VZipUtil keeps an
    // 8 MB decompression buffer in a ThreadLocal, which lives as long as the pooled thread does — so
    // every additional worker thread permanently costs 8 MB of Java heap. On budget phones (256 MB
    // heap cap) the defaults walk into OutOfMemoryError partway through a depot download and leave an
    // unlaunchable half-copy of the game (reported twice in RimDroid, 2026-07-25). Fewer workers =
    // fewer live buffers; costs some download speed, which is a good trade for finishing at all.
    private static final int DL_MAX_DOWNLOADS  = 4;   // concurrent chunk downloads
    private static final int DL_MAX_DECOMPRESS = 2;   // concurrent chunk decompressions

    private final Context appCtx;          // for the x86_64 libraries in the APK assets
    private final String username, password;
    private final String instanceName;     // download lands in instances/<name>
    private final String installDir;       // ABSOLUTE path = AppStorage.getInstanceDir(name)
    private final boolean manifestOnly;
    private final Listener listener;

    private SteamClient steamClient;
    private CallbackManager manager;
    private SteamUser steamUser;
    private List<License> licenseList;

    // In-memory session (never persisted) — reused to re-logon after a reconnect without re-approval.
    private volatile String accountName;
    private volatile String refreshToken;

    private volatile boolean running;
    private volatile Thread workerThread;          // the depot-download thread (interrupted on cancel)
    private volatile boolean cancelled;            // user requested cancel
    private volatile boolean doneEmitted;          // ensure exactly one terminal onDone
    private volatile boolean downloadStarted;     // a download attempt is queued/running this connection
    private volatile boolean downloadInProgress;   // a DepotDownloader is actively running
    private volatile boolean downloadCompleted;    // succeeded — stop everything
    private volatile Throwable lastError;          // set by onDownloadFailed; checked after awaitCompletion
    private int downloadAttempts;
    private int authAttempts;                      // initial-sign-in attempts (drops during approval)

    /** Download Dwarf Fortress into instances/&lt;name&gt; and make it launchable. */
    public SteamDownloadSpike(Context context, String username, String password, String instanceName,
                              boolean manifestOnly, Listener listener) {
        this.appCtx = context.getApplicationContext();
        this.username = username;
        this.password = password;
        this.instanceName = instanceName;
        // Download straight into the instance's game dir; once dwarfort lands there,
        // GameInstance.isInstalled() is true and it becomes launchable.
        this.installDir = AppStorage.requireSingleton().getInstanceDir(instanceName).getAbsolutePath();
        this.manifestOnly = manifestOnly;
        this.listener = listener;
    }

    private void progress(String m) {
        Log.i(TAG, m);
        if (listener != null) listener.onProgress(m);
    }

    private void done(String m) {
        if (doneEmitted) return;     // exactly one terminal message (cancel + a late retry-finish can race)
        doneEmitted = true;
        Log.i(TAG, "DONE: " + m);
        if (listener != null) listener.onDone(m);
    }

    /** {@link Cancellable}: stop the running download — break the blocking await + the CM loop. */
    @Override
    public void cancel() {
        cancelled = true;
        running = false;
        downloadCompleted = true;            // prevent the disconnect handler from reconnecting/retrying
        Thread w = workerThread;
        if (w != null) w.interrupt();        // break DepotDownloader's awaitCompletion()
        try { if (steamClient != null) steamClient.disconnect(); } catch (Throwable ignored) {}
        done("Download cancelled.");
    }

    @Override
    public void run() {
        try {
            LogManager.addListener(new DefaultLogListener());

            // Default client. Depot CDN chunks are downloaded by DepotDownloader's own ktor client,
            // so no custom HTTP config is needed.
            steamClient = new SteamClient();
            manager = new CallbackManager(steamClient);
            steamUser = steamClient.getHandler(SteamUser.class);

            manager.subscribe(ConnectedCallback.class, this::onConnected);
            manager.subscribe(DisconnectedCallback.class, this::onDisconnected);
            manager.subscribe(LoggedOnCallback.class, this::onLoggedOn);
            manager.subscribe(LicenseListCallback.class, this::onLicenseList);

            running = true;
            progress("Tip: stay on ONE network (Wi-Fi or mobile) until the download finishes — "
                    + "switching mid-download can drop the sign-in.");
            progress("Connecting to Steam...");
            steamClient.connect();
            while (running) {
                manager.runWaitCallbacks(1000L);
            }
            Log.i(TAG, "Download loop ended");
            // Safety net: never leave the UI stuck in "downloading" if the loop ended without a
            // terminal result (e.g. a disconnect path that set running=false but did not call done()).
            if (!doneEmitted) done("Stopped before finishing — please try again.");
        } catch (Throwable t) {
            Log.e(TAG, "SteamDownloadSpike crashed", t);
            done("crash: " + t);
        } finally {
            // ALWAYS tear the connection down on the way out. Otherwise a failed/finished session
            // (e.g. auth cancelled when the device switched Wi-Fi↔mobile) leaves an ORPHANED
            // SteamClient whose background ktor/reader thread keeps running; when the network then
            // changes its socket dies and the coroutine throws an UNCAUGHT exception on its own
            // thread — which hard-crashes the whole app (not caught by any try/catch here, never
            // logged). Disconnecting here cancels those coroutines cleanly so nothing is left to die.
            try { if (steamClient != null) steamClient.disconnect(); } catch (Throwable ignored) {}
        }
    }

    private void onConnected(ConnectedCallback cb) {
        try {
            // Reconnect path: reuse the in-memory token, no second Steam Mobile approval.
            if (refreshToken != null) {
                progress("Reconnected. Logging on with cached session...");
                logOnWithToken();
                return;
            }

            progress("Connected. Authenticating '" + username + "'...");
            authAttempts++;
            AuthSessionDetails details = new AuthSessionDetails();
            details.username = username;
            details.password = password;
            details.persistentSession = false;          // do NOT persist — ephemeral token, no storage
            details.deviceFriendlyName = "DwarfDroid";
            details.authenticator = new PushAuthenticator();

            CredentialsAuthSession session =
                    new SteamAuthentication(steamClient).beginAuthSessionViaCredentials(details).get();
            progress("Approve the sign-in in your Steam Mobile app...");

            AuthPollResult poll = session.pollingWaitForResult().get();
            accountName = poll.getAccountName();
            refreshToken = poll.getRefreshToken();       // kept in memory only
            Log.i(TAG, "AUTH OK: account=" + accountName
                    + " tokenLen=" + (refreshToken == null ? 0 : refreshToken.length()));
            logOnWithToken();
        } catch (Throwable t) {
            Log.e(TAG, "Auth failed", t);
            // A CancellationException here = the CM connection DROPPED while we waited for the Steam
            // Mobile approval (e.g. the user briefly switched to the Steam app to approve), NOT a real
            // auth failure (wrong password / declined). Treat it as a transient drop: keep `running`
            // true so onDisconnected reconnects and re-runs the sign-in (a fresh approval push), up to
            // MAX_AUTH_ATTEMPTS. Only give up on a genuine failure or once attempts are exhausted.
            boolean connectionDropped =
                    (t instanceof java.util.concurrent.CancellationException)
                            || (t.getCause() instanceof java.util.concurrent.CancellationException);
            if (connectionDropped && !cancelled && authAttempts < MAX_AUTH_ATTEMPTS) {
                progress("Sign-in interrupted by a connection drop — reconnecting and asking you to "
                        + "approve again (attempt " + authAttempts + "/" + MAX_AUTH_ATTEMPTS + ")…");
                // running stays true → onDisconnected reconnects → onConnected re-runs the sign-in.
            } else {
                done("auth error: " + describe(t));
                running = false;
            }
        }
    }

    private void logOnWithToken() {
        LogOnDetails lod = new LogOnDetails();
        lod.setUsername(accountName);
        lod.setAccessToken(refreshToken);
        lod.setLoginID(149);
        progress("Logging in...");
        steamUser.logOn(lod);
    }

    private void onDisconnected(DisconnectedCallback cb) {
        Log.i(TAG, "Disconnected (userInitiated=" + cb.isUserInitiated() + ")");
        // Stop for good on a user-initiated disconnect, on success, or once retries are exhausted.
        if (cb.isUserInitiated() || downloadCompleted || downloadAttempts >= MAX_DOWNLOAD_ATTEMPTS
                || (refreshToken == null && authAttempts >= MAX_AUTH_ATTEMPTS)) {
            running = false;
            if (!downloadCompleted && !cb.isUserInitiated()) {
                done("connection lost; gave up after " + downloadAttempts + " attempt(s). "
                        + (lastError != null ? describe(lastError) : ""));
            }
            return;
        }
        // Transient drop mid-download — reconnect and let onLicenseList re-trigger the attempt.
        progress("Connection lost — reconnecting (attempt " + (downloadAttempts + 1) + ")...");
        downloadStarted = false;
        try { Thread.sleep(2000L); } catch (InterruptedException ignored) {}
        if (!running) return;   // cancelled while waiting to reconnect
        steamClient.connect();   // → onConnected reuses the cached token (no re-approval)
    }

    private void onLoggedOn(LoggedOnCallback cb) {
        if (cb.getResult() != EResult.OK) {
            done("logOn failed: " + cb.getResult());
            running = false;
            return;
        }
        progress("Logged on. Waiting for license list...");
        // The download starts in onLicenseList (DepotDownloader needs the account's licenses).
    }

    private void onLicenseList(LicenseListCallback cb) {
        if (cb.getResult() != EResult.OK) {
            done("license list failed: " + cb.getResult());
            running = false;
            return;
        }
        licenseList = cb.getLicenseList();
        progress("Got " + (licenseList == null ? 0 : licenseList.size()) + " licenses.");

        // Start exactly one download attempt per (re)connect; never while one is in flight or done.
        if (downloadStarted || downloadInProgress || downloadCompleted) return;
        downloadStarted = true;
        Thread t = new Thread(this::download, "rd-depot-dl");
        workerThread = t;            // tracked so cancel() can interrupt the blocking download
        t.start();
    }

    private void download() {
        downloadInProgress = true;
        downloadAttempts++;
        lastError = null;
        // RESUME-FRIENDLY: we deliberately do NOT wipe installDir/.DepotDownloader. DepotDownloader
        // uses that cache + the partial files to skip already-downloaded chunks, so re-tapping
        // "Download" for the SAME instance CONTINUES a half-finished download instead of restarting
        // from zero (start at home, finish later on another network).
        if (downloadAttempts == 1) {
            File state = new File(installDir, ".DepotDownloader");
            if (state.exists()) progress("Found partial download — resuming where it stopped…");
        }
        progress((manifestOnly ? "[manifest-only] " : "")
                + "[attempt " + downloadAttempts + "] Dwarf Fortress, latest build (depots "
                + DF_DATA_DEPOT + " + " + DF_LINUX_DEPOT + ") → " + installDir);
        try (DepotDownloader dd = new DepotDownloader(steamClient, licenseList, /* debug */ true,
                        /* useLanCache */ false, DL_MAX_DOWNLOADS, DL_MAX_DECOMPRESS)) {
            dd.addListener(this);

            AppItem game = new AppItem(
                    /* appId */ DF_APP_ID,
                    /* installToGameNameDirectory */ false,    // land directly in installDir
                    /* installDirectory */ installDir,          // ABSOLUTE — required on Android
                    /* branch */ "public",
                    /* branchPassword */ "",
                    /* downloadAllPlatforms */ false,
                    /* os */ "linux",
                    /* downloadAllArchs */ false,
                    /* osArch */ "64",
                    /* downloadAllLanguages */ false,
                    /* language */ "english",
                    /* lowViolence */ false,
                    /* depot */ List.of(DF_DATA_DEPOT, DF_LINUX_DEPOT),
                    /* manifest */ List.of(),                   // empty = newest build of each depot
                    /* verify */ false,
                    /* downloadManifestOnly */ manifestOnly);

            dd.add(game);
            dd.finishAdding();
            dd.awaitCompletion();           // blocks until the queue drains (or fails)
            dd.removeListener(this);

            if (lastError == null) {
                downloadCompleted = true;
                String problem = manifestOnly ? null : finalizeInstance();
                done(manifestOnly ? "Manifest fetched OK (no content downloaded)."
                        : problem == null
                                ? "Instance '" + instanceName + "' downloaded — ready to launch."
                                : "Instance '" + instanceName + "' downloaded, but " + problem);
                running = false;
                try { steamUser.logOff(); } catch (Throwable ignored) {}
            } else {
                // Failed — most likely the CM dropped. onDisconnected will reconnect + retry (until
                // MAX_DOWNLOAD_ATTEMPTS). If we're still connected (a non-disconnect error) and out
                // of attempts, give up cleanly.
                progress("attempt " + downloadAttempts + " failed: " + describe(lastError));
                if (downloadAttempts >= MAX_DOWNLOAD_ATTEMPTS) {
                    done("download FAILED after " + downloadAttempts + " attempts: " + describe(lastError));
                    running = false;
                    try { steamUser.logOff(); } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "Download attempt crashed", t);
            lastError = t;
            if (downloadAttempts >= MAX_DOWNLOAD_ATTEMPTS) {
                done("download error: " + describe(t));
                running = false;
                try { steamUser.logOff(); } catch (Throwable ignored) {}
            }
        } finally {
            downloadInProgress = false;
        }
    }

    // ---- IDownloadListener ----
    @Override public void onItemAdded(@NonNull DownloadItem item) { Log.i(TAG, "queued app " + item.getAppId()); }
    @Override public void onDownloadStarted(@NonNull DownloadItem item) { progress("Download started (app " + item.getAppId() + ")"); }
    @Override public void onDownloadCompleted(@NonNull DownloadItem item) { progress("Download completed (app " + item.getAppId() + ")"); }
    @Override public void onDownloadFailed(@NonNull DownloadItem item, @NonNull Throwable error) {
        Log.e(TAG, "download failed app " + item.getAppId(), error);
        lastError = error;
        progress("FAILED: " + describe(error));
    }
    @Override public void onStatusUpdate(@NonNull String message) { progress(message); }
    @Override public void onFileCompleted(int depotId, @NonNull String fileName, float depotPercentComplete) {
        progress(String.format("depot %d: %.1f%%  (%s)", depotId, depotPercentComplete * 100f, fileName));
    }
    @Override public void onChunkCompleted(int depotId, float depotPercentComplete, long compressedBytes, long uncompressedBytes) {
        progress(String.format("depot %d: %.1f%%  (%d MB)", depotId, depotPercentComplete * 100f,
                uncompressedBytes / (1024 * 1024)));
        if (listener != null) listener.onPercent(Math.round(depotPercentComplete * 100f));
    }
    @Override public void onDepotCompleted(int depotId, long compressedBytes, long uncompressedBytes) {
        progress("depot " + depotId + " done: " + uncompressedBytes + " bytes (" + compressedBytes + " compressed)");
    }

    /**
     * Make the freshly-downloaded instance launchable: mark the binary executable, add the x86_64
     * libraries Steam does not ship, set it as the active instance, and refresh the instance list.
     * Mirrors the tail of InstallerService.installInstance (minus the zip-flatten, which the depot
     * layout doesn't need). Returns null when all is well, else what went wrong.
     */
    private String finalizeInstance() {
        try {
            File dir = new File(installDir);
            File bin = new File(dir, C.files.GAME_BIN);
            if (bin.exists()) bin.setExecutable(true, false);
            DwarfFortressLibs.install(appCtx, dir, this::progress);
            LauncherPreferences.requireSingleton().setLastInstanceName(instanceName);
            GameInstanceManager.requireSingleton().reload();
            java.util.List<String> missing =
                    new com.dwarfdroid.game.GameInstance(instanceName).missingCoreFiles();
            if (!missing.isEmpty())
                return "these files are missing: " + String.join(", ", missing)
                        + ". Tap Download again with the same name to continue.";
            // Complete, so DepotDownloader's resume state is no longer needed either.
            DwarfFortressCleanup.removeUnneeded(dir, this::progress);
            progress("Instance '" + instanceName + "' is now installed (app " + DF_APP_ID + ").");
            saveZipCopy(dir);
            return null;
        } catch (Throwable t) {
            Log.e(TAG, "finalizeInstance failed", t);
            return "setting it up failed: " + describe(t);
        }
    }

    /**
     * A zip of the freshly installed game (nothing played yet: no saves, no mods) in the public
     * Download/DwarfDroid folder, which a file manager sees: to keep, to move to a PC or another
     * phone, or to install again with "Add game instance". The game itself lives in the app's
     * private folder. Written as .part and renamed when complete; a failure costs only the copy.
     */
    private void saveZipCopy(File dir) {
        if (!StorageAccess.hasAllFilesAccess()) {
            progress("Zip copy of the game skipped: it needs All-files access for Download/DwarfDroid.");
            return;
        }
        String date = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
        File out = new File(AppStorage.requireSingleton().getDownloadsDir(), "DwarfFortress-Steam-" + date + ".zip");
        File part = new File(out.getPath() + ".part");
        progress("Saving a zip copy of the game to " + out + " (about 1.4 GB)...");
        try {
            ZipUtil.zipDir(dir, part);
            if (out.exists() && !out.delete()) throw new java.io.IOException("cannot replace " + out);
            if (!part.renameTo(out)) throw new java.io.IOException("cannot rename " + part);
            SteamAnonModDownloader.publishDownload(out);
            progress("Zip copy saved: " + out.getName() + " (" + (out.length() >> 20) + " MB)");
        } catch (Throwable t) {
            Log.e(TAG, "zip copy failed", t);
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            progress("Zip copy of the game not saved: " + describe(t));
        }
    }

    /** Exception class + message + first useful cause/frame — getMessage() alone is often null. */
    private static String describe(Throwable t) {
        if (t == null) return "null";
        StringBuilder sb = new StringBuilder(t.getClass().getSimpleName());
        if (t.getMessage() != null) sb.append(": ").append(t.getMessage());
        Throwable c = t.getCause();
        if (c != null && c != t) {
            sb.append("  <- ").append(c.getClass().getSimpleName());
            if (c.getMessage() != null) sb.append(": ").append(c.getMessage());
        }
        StackTraceElement[] st = t.getStackTrace();
        if (st != null && st.length > 0) sb.append("  @ ").append(st[0]);
        return sb.toString();
    }

    /** Approves via Steam Mobile push when possible; otherwise asks the UI for a Steam Guard code. */
    private class PushAuthenticator implements IAuthenticator {
        @Override
        public CompletableFuture<Boolean> acceptDeviceConfirmation() {
            Log.i(TAG, "acceptDeviceConfirmation -> true (Steam Mobile approval push)");
            return CompletableFuture.completedFuture(Boolean.TRUE);
        }
        @Override
        public CompletableFuture<String> getDeviceCode(boolean previousCodeWasIncorrect) {
            return listener != null
                    ? listener.requestSteamGuardCode(previousCodeWasIncorrect, null)
                    : CompletableFuture.completedFuture("");
        }
        @Override
        public CompletableFuture<String> getEmailCode(String email, boolean previousCodeWasIncorrect) {
            return listener != null
                    ? listener.requestSteamGuardCode(previousCodeWasIncorrect, email)
                    : CompletableFuture.completedFuture("");
        }
    }
}
