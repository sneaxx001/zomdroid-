package com.zomdroid;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.zomdroid.game.GameInstance;
import com.zomdroid.game.GameInstanceManager;
import com.zomdroid.game.InstallationPreset;
import com.zomdroid.game.PresetManager;
import com.zomdroid.gog.GogInstallerExtractor;
import com.zomdroid.gog.PrefixedZip;
import com.zomdroid.mods.Marketplace;
import com.zomdroid.mods.ModPack;
import com.zomdroid.perf.InstanceDefaults;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Type;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class InstallerService extends Service implements TaskProgressListener {
    private static final String LOG_TAG = InstallerService.class.getName();
    private static final String CHANNEL_ID = "com.zomdroid.InstallerService.NOTIFICATION_CHANNEL";
    private static final int NOTIFICATION_ID = 1;
    public static final String ACTION_STARTED = "com.zomdroid.InstallerService.ACTION_STARTED";
    public static final String EXTRA_COMMAND = "com.zomdroid.InstallerService.EXTRA_COMMAND";
    public static final String EXTRA_GAME_INSTANCE_NAME = "com.zomdroid.InstallerService.EXTRA_GAME_INSTANCE_NAME";
    public static final String EXTRA_ARCHIVE_URI = "com.zomdroid.InstallerService.EXTRA_ARCHIVE_URI";
    public static final String EXTRA_ARCHIVE_KIND = "com.zomdroid.InstallerService.EXTRA_ARCHIVE_KIND";
    public static final String EXTRA_DOWNLOAD_URL = "com.zomdroid.InstallerService.EXTRA_DOWNLOAD_URL";
    public static final String EXTRA_MODS_MASK = "com.zomdroid.InstallerService.EXTRA_MODS_MASK";
    public static final String EXTRA_MOD_ZIP_URI = "com.zomdroid.InstallerService.EXTRA_MOD_ZIP_URI";
    public static final String EXTRA_MARKET_MOD_ID = "com.zomdroid.InstallerService.EXTRA_MARKET_MOD_ID";
    private final IBinder binder = new LocalBinder();
    private static final ExecutorService executorService = Executors.newSingleThreadExecutor();
    private NotificationManagerCompat notificationManager;
    private NotificationCompat.Builder notificationBuilder;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private long lastProgressUpdateMs;
    private final MutableLiveData<TaskState> taskState = new MutableLiveData<>();
    private volatile boolean cancelRequested = false;

    /** Requests cooperative cancellation of the current download; the partial file is kept. */
    public void cancelCurrentDownload() {
        cancelRequested = true;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        cancelRequested = false;
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "GameInstallerServiceChannel", NotificationManager.IMPORTANCE_LOW);

        notificationManager = NotificationManagerCompat.from(this);
        notificationManager.createNotificationChannel(channel);

        Intent serviceStartedBroadcast = new Intent(ACTION_STARTED);
        LocalBroadcastManager.getInstance(this).sendBroadcast(serviceStartedBroadcast);

        Task task = Task.values()[intent.getIntExtra(EXTRA_COMMAND, 0)];
        switch (task) {
            case CREATE_GAME_INSTANCE: {
                doCreateGameInstance(intent);
                break;
            }
            case DOWNLOAD_GAME_INSTANCE: {
                doDownloadGameInstance(intent);
                break;
            }
            case INSTALL_MODS: {
                doInstallMods(intent);
                break;
            }
            case IMPORT_MOD_ZIP: {
                doImportModZip(intent);
                break;
            }
            case DOWNLOAD_MOD_URL: {
                doDownloadModUrl(intent);
                break;
            }
            case INSTALL_MARKET_MOD: {
                doInstallMarketMod(intent);
                break;
            }
            case DELETE_GAME_INSTANCE: {
                doDeleteGameInstance(intent);
                break;
            }
            case INSTALL_DEPENDENCIES: {
                doInstallDependencies(intent);
            }
        }

        return START_NOT_STICKY;
    }

    private void doCreateGameInstance(Intent intent) {
        String taskTitle = getString(R.string.dialog_title_creating_instance);

        startForeground(NOTIFICATION_ID, buildNotification(taskTitle));

        this.taskState.postValue(new TaskState(taskTitle, null, -1, 0, false, false));

        String gameInstanceName = intent.getStringExtra(EXTRA_GAME_INSTANCE_NAME);
        if (gameInstanceName == null) {
            finishWithError(getString(R.string.dialog_title_failed_to_create_instance),
                    "Game instance name intent extra is missing");
            return;
        }
        GameInstance gameInstance = GameInstanceManager.requireSingleton().getInstanceByName(gameInstanceName);
        if (gameInstance == null) {
            finishWithError(getString(R.string.dialog_title_failed_to_create_instance),
                    "Game instance with name " + gameInstanceName + " not found");
            return;
        }

        Uri gameFilesArchiveUri = intent.getParcelableExtra(EXTRA_ARCHIVE_URI);
        if (gameFilesArchiveUri == null) {
            finishWithError(getString(R.string.dialog_title_failed_to_create_instance),
                    "Game files archive URI intent extra is missing");
            return;
        }
        int modsMask = intent.getIntExtra(EXTRA_MODS_MASK, 0);
        String archiveKind = intent.getStringExtra(EXTRA_ARCHIVE_KIND);
        executorService.submit(() -> {
            try {
                installGameFiles(gameInstance, gameFilesArchiveUri, archiveKind);
                // Users and download sites often wrap the game in one or more
                // folders. Lift the real Project Zomboid root up to gamePath.
                flattenGameRootIfWrapped(new File(gameInstance.getGamePath()));
                // The preset picked before unpacking (e.g. for a GOG installer
                // hidden behind a shell script) is only a placeholder: the files
                // on disk have the last word.
                reconcilePresetWithGameFiles(gameInstance);
                // Build 42.20+ moved Linux libs under natives/ and Android libs
                // under natives/android/arm64-v8a/. Normalize to the layout the
                // launcher, box64 and linker already understand.
                normalizeNativeLayoutFor4220(gameInstance);
                // 42.12+: unpack projectzomboid.jar so individual classes can be
                // patched while the original jar stays on the class path.
                extractProjectZomboidJarSimple(gameInstance);
                applyPostInstallPatches(gameInstance);
                maybeDisableLibFor42(gameInstance);
                maybePatchShaderUnitCombine(gameInstance);
            } catch (Exception e) {
                finishWithError(getString(R.string.dialog_title_failed_to_create_instance), e.toString());
                return;
            }

            InstanceDefaults.applyDefaults(gameInstance, this);
            InstanceDefaults.seedOptionsIni(gameInstance);

            String modsWarning = installModsQuietly(gameInstance, modsMask);

            GameInstanceManager.requireSingleton().markInstallationFinished(gameInstance);

            finish(getString(R.string.dialog_title_instance_created), modsWarning);
        });
    }

    // Mods are an optional step after the game files: a failed mod download
    // must not block an otherwise usable instance, so it is reported as a
    // warning on the success message instead of failing the whole install.
    private String installModsQuietly(GameInstance gameInstance, int modsMask) {
        if (modsMask == 0) return null;
        try {
            ModPack.install(gameInstance, modsMask, this);
            return null;
        } catch (Exception e) {
            Log.e(LOG_TAG, "Mod install failed", e);
            String detail = ModPack.MODS_REQUIRE_B42_MARKER.equals(e.getMessage())
                    ? getString(R.string.mods_require_b42)
                    : e.toString();
            return getString(R.string.dialog_title_failed_to_install_mods) + ": " + detail;
        }
    }

    private void doDownloadGameInstance(Intent intent) {
        String taskTitle = getString(R.string.dialog_title_downloading_instance);

        startForeground(NOTIFICATION_ID, buildNotification(taskTitle));

        this.taskState.postValue(new TaskState(taskTitle, null, -1, 0, false, false));

        String gameInstanceName = intent.getStringExtra(EXTRA_GAME_INSTANCE_NAME);
        String downloadUrl = intent.getStringExtra(EXTRA_DOWNLOAD_URL);
        if (gameInstanceName == null || downloadUrl == null) {
            finishWithError(getString(R.string.dialog_title_failed_to_create_instance),
                    "Game instance name or download URL intent extra is missing");
            return;
        }
        GameInstance gameInstance = GameInstanceManager.requireSingleton().getInstanceByName(gameInstanceName);
        if (gameInstance == null) {
            finishWithError(getString(R.string.dialog_title_failed_to_create_instance),
                    "Game instance with name " + gameInstanceName + " not found");
            return;
        }

        int modsMask = intent.getIntExtra(EXTRA_MODS_MASK, 0);
        executorService.submit(() -> {
            File zipFile = new File(gameInstance.getHomePath() + "/downloads/game.zip");
            try {
                ensureDownloadAllowed();
                checkFreeSpaceForDownload(downloadUrl, zipFile);
                onProgressUpdate(getString(R.string.install_downloading), -1, 0);
                FileUtils.downloadToFile(downloadUrl, zipFile, this, () -> cancelRequested);
                extractDownloadedArchive(zipFile, gameInstance);
                // Free the space again; a failed download keeps its .part file
                // inside the downloads folder so it can be resumed on retry.
                if (zipFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    zipFile.delete();
                }
                flattenGameRootIfWrapped(new File(gameInstance.getGamePath()));
                reconcilePresetWithGameFiles(gameInstance);
                normalizeNativeLayoutFor4220(gameInstance);
                extractProjectZomboidJarSimple(gameInstance);
                applyPostInstallPatches(gameInstance);
                maybeDisableLibFor42(gameInstance);
                maybePatchShaderUnitCombine(gameInstance);
            } catch (Exception e) {
                if (e instanceof IOException
                        && FileUtils.CANCEL_MARKER.equals(e.getMessage())) {
                    finishWithError(getString(R.string.dialog_title_downloading_instance),
                            getString(R.string.download_paused_hint));
                } else {
                    finishWithError(getString(R.string.dialog_title_failed_to_create_instance), e.toString());
                }
                return;
            }

            InstanceDefaults.applyDefaults(gameInstance, this);
            InstanceDefaults.seedOptionsIni(gameInstance);

            String modsWarning = installModsQuietly(gameInstance, modsMask);

            GameInstanceManager.requireSingleton().markInstallationFinished(gameInstance);

            finish(getString(R.string.dialog_title_instance_created), modsWarning);
        });
    }

    /** Enforces the optional "unmetered/Wi-Fi only downloads" preference. */
    private void ensureDownloadAllowed() throws IOException {
        if (NetworkUtils.isWifiOnlyEnabled() && !NetworkUtils.isUnmetered(this)) {
            throw new IOException(getString(R.string.wifi_only_blocked));
        }
    }

    /**
     * Best-effort pre-download free-space check from the server's Content-Length.
     * Skipped when the server does not report a size (checked again during extraction).
     */
    private void checkFreeSpaceForDownload(String url, File destFile) throws IOException {
        long remoteLength = FileUtils.remoteContentLength(url);
        if (remoteLength <= 0) return;
        File parent = destFile.getParentFile();
        if (parent != null && !parent.isDirectory()) //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        File part = new File(destFile.getAbsolutePath() + ".part");
        long already = part.isFile() ? part.length() : 0;
        long remaining = Math.max(0, remoteLength - already);
        long free = (parent != null ? parent : destFile).getUsableSpace();
        if (free > 0 && remaining > free) {
            throw new IOException(getString(R.string.error_not_enough_space,
                    remaining >> 20, free >> 20));
        }
    }

    private void doInstallMods(Intent intent) {
        String taskTitle = getString(R.string.dialog_title_installing_mods);

        startForeground(NOTIFICATION_ID, buildNotification(taskTitle));

        this.taskState.postValue(new TaskState(taskTitle, null, -1, 0, false, false));

        String gameInstanceName = intent.getStringExtra(EXTRA_GAME_INSTANCE_NAME);
        GameInstance gameInstance = gameInstanceName == null ? null
                : GameInstanceManager.requireSingleton().getInstanceByName(gameInstanceName);
        if (gameInstance == null) {
            finishWithError(getString(R.string.dialog_title_failed_to_install_mods),
                    "Game instance not found: " + gameInstanceName);
            return;
        }

        int modsMask = intent.getIntExtra(EXTRA_MODS_MASK, 0);
        executorService.submit(() -> {
            try {
                ModPack.install(gameInstance, modsMask, this);
            } catch (Exception e) {
                String message = ModPack.MODS_REQUIRE_B42_MARKER.equals(e.getMessage())
                        ? getString(R.string.mods_require_b42)
                        : e.toString();
                finishWithError(getString(R.string.dialog_title_failed_to_install_mods), message);
                return;
            }

            finish(getString(R.string.dialog_title_mods_installed), null);
        });
    }

    private void doDownloadModUrl(Intent intent) {
        String taskTitle = getString(R.string.dialog_title_downloading_mod);
        startForeground(NOTIFICATION_ID, buildNotification(taskTitle));
        this.taskState.postValue(new TaskState(taskTitle, null, -1, 0, false, false));

        String gameInstanceName = intent.getStringExtra(EXTRA_GAME_INSTANCE_NAME);
        String modUrl = intent.getStringExtra(EXTRA_DOWNLOAD_URL);
        GameInstance gameInstance = gameInstanceName == null ? null
                : GameInstanceManager.requireSingleton().getInstanceByName(gameInstanceName);
        if (gameInstance == null || modUrl == null || modUrl.isEmpty()) {
            finishWithError(getString(R.string.dialog_title_failed_to_import_mod),
                    "Game instance or mod URL intent extra is missing");
            return;
        }
        executorService.submit(() -> {
            File file = new File(gameInstance.getHomePath() + "/downloads/mod-link.zip");
            try {
                ensureDownloadAllowed();
                checkFreeSpaceForDownload(modUrl, file);
                onProgressUpdate(getString(R.string.install_downloading), -1, 0);
                FileUtils.downloadToFile(modUrl, file, this, () -> cancelRequested);
                onProgressUpdate(getString(R.string.dialog_title_importing_mod), -1, 0);
                try (InputStream in = new FileInputStream(file)) {
                    ModPack.importModZip(gameInstance, in, this);
                }
            } catch (IOException e) {
                String message;
                if (FileUtils.CANCEL_MARKER.equals(e.getMessage())) {
                    message = getString(R.string.download_paused_hint);
                } else if (ModPack.NO_MOD_INFO_MARKER.equals(e.getMessage())) {
                    message = getString(R.string.mod_import_no_mod_found);
                } else {
                    message = e.toString();
                }
                finishWithError(getString(R.string.dialog_title_failed_to_import_mod), message);
                return;
            } catch (Exception e) {
                finishWithError(getString(R.string.dialog_title_failed_to_import_mod), e.toString());
                return;
            } finally {
                if (file.exists()) //noinspection ResultOfMethodCallIgnored
                    file.delete();
            }
            finish(getString(R.string.dialog_title_mod_imported), null);
        });
    }

    private void doInstallMarketMod(Intent intent) {
        String taskTitle = getString(R.string.dialog_title_marketplace_installing);
        startForeground(NOTIFICATION_ID, buildNotification(taskTitle));
        this.taskState.postValue(new TaskState(taskTitle, null, -1, 0, false, false));

        String gameInstanceName = intent.getStringExtra(EXTRA_GAME_INSTANCE_NAME);
        String marketModId = intent.getStringExtra(EXTRA_MARKET_MOD_ID);
        GameInstance gameInstance = gameInstanceName == null ? null
                : GameInstanceManager.requireSingleton().getInstanceByName(gameInstanceName);
        if (gameInstance == null || marketModId == null || marketModId.isEmpty()) {
            finishWithError(getString(R.string.dialog_title_marketplace_failed),
                    "Game instance or marketplace mod ID intent extra is missing");
            return;
        }
        executorService.submit(() -> {
            try {
                List<String> installed = Marketplace.install(this, gameInstance, marketModId,
                        this, () -> cancelRequested);
                String message = installed.isEmpty() ? null
                        : getString(R.string.marketplace_installed_summary,
                        String.join(", ", installed));
                finish(getString(R.string.dialog_title_marketplace_installed), message);
            } catch (IOException e) {
                String message;
                if (FileUtils.CANCEL_MARKER.equals(e.getMessage())) {
                    message = getString(R.string.download_paused_hint);
                } else if (ModPack.NO_MOD_INFO_MARKER.equals(e.getMessage())) {
                    message = getString(R.string.mod_import_no_mod_found);
                } else {
                    message = e.getMessage() == null || e.getMessage().isEmpty()
                            ? e.toString() : e.getMessage();
                }
                finishWithError(getString(R.string.dialog_title_marketplace_failed), message);
            } catch (Exception e) {
                finishWithError(getString(R.string.dialog_title_marketplace_failed), e.toString());
            }
        });
    }

    private void doImportModZip(Intent intent) {
        String taskTitle = getString(R.string.dialog_title_importing_mod);

        startForeground(NOTIFICATION_ID, buildNotification(taskTitle));

        this.taskState.postValue(new TaskState(taskTitle, null, -1, 0, false, false));

        String gameInstanceName = intent.getStringExtra(EXTRA_GAME_INSTANCE_NAME);
        Uri modZipUri = intent.getParcelableExtra(EXTRA_MOD_ZIP_URI);
        GameInstance gameInstance = gameInstanceName == null ? null
                : GameInstanceManager.requireSingleton().getInstanceByName(gameInstanceName);
        if (gameInstance == null || modZipUri == null) {
            finishWithError(getString(R.string.dialog_title_failed_to_import_mod),
                    "Game instance or mod zip URI intent extra is missing");
            return;
        }

        executorService.submit(() -> {
            try (InputStream zipIn = getContentResolver().openInputStream(modZipUri)) {
                if (zipIn == null) throw new IOException("Failed to open mod zip");
                ModPack.importModZip(gameInstance, zipIn, this);
            } catch (IOException e) {
                String message = ModPack.NO_MOD_INFO_MARKER.equals(e.getMessage())
                        ? getString(R.string.mod_import_no_mod_found)
                        : e.toString();
                finishWithError(getString(R.string.dialog_title_failed_to_import_mod), message);
                return;
            }

            finish(getString(R.string.dialog_title_mod_imported), null);
        });
    }

    private void doDeleteGameInstance(Intent intent) {
        String taskTitle = getString(R.string.dialog_title_deleting_game_instance);

        startForeground(NOTIFICATION_ID, buildNotification(taskTitle));

        this.taskState.postValue(new TaskState(taskTitle, null, -1, 0, false, false));

        String gameInstanceName = intent.getStringExtra(EXTRA_GAME_INSTANCE_NAME);
        if (gameInstanceName == null) {
            finishWithError(getString(R.string.dialog_title_failed_to_delete_instance),
                    "Game instance name intent extra is missing");
            return;
        }
        GameInstance gameInstance = GameInstanceManager.requireSingleton().getInstanceByName(gameInstanceName);
        if (gameInstance == null) {
            finishWithError(getString(R.string.dialog_title_failed_to_delete_instance),
                    "Game instance with name " + gameInstanceName + " not found");
            return;
        }

        executorService.submit(() -> {
            try {
                FileUtils.deleteDirectory(new File(gameInstance.getHomePath()));
            } catch (Exception e) {
                finishWithError(getString(R.string.dialog_title_failed_to_delete_instance), e.toString());
                return;
            }

            GameInstanceManager.requireSingleton().unregisterInstance(gameInstance);

            finish(getString(R.string.dialog_title_instance_deleted), null);
        });
    }

    private void doInstallDependencies(Intent intent) {
        String taskTitle = getString(R.string.dialog_title_installing_dependencies);

        startForeground(NOTIFICATION_ID, buildNotification(taskTitle));

        this.taskState.postValue(new TaskState(taskTitle, null, -1, 0, false, false));

        executorService.submit(() -> {
            SharedPreferences prefs = getSharedPreferences(C.shprefs.NAME, MODE_PRIVATE);
            Gson gson = new Gson();

            String bundlesJson = prefs.getString(C.shprefs.keys.INSTALLED_BUNDLES, "[]");

            Type mapType = new TypeToken<HashMap<String, Long>>() {
            }.getType();
            HashMap<String, Long> oldBundlesHashesMap = gson.fromJson(bundlesJson, mapType);

            HashMap<String, Long> newBundlesHashesMap = new HashMap<>();

            Long jreHashOld = oldBundlesHashesMap.get(C.assets.BUNDLES_JRE);
            try {
                Long jreHashNew = FileUtils.generateCRC32ForAsset(this, C.assets.BUNDLES_JRE);
                newBundlesHashesMap.put(C.assets.BUNDLES_JRE, jreHashNew);
                if (jreHashOld == null || !jreHashOld.equals(jreHashNew)) {
                    String jrePath = AppStorage.requireSingleton().getHomePath() + "/" + C.deps.JRE;
                    File jreDir = new File(jrePath);
                    if (jreDir.exists())
                        FileUtils.deleteDirectory(jreDir);
                    InputStream libsBundleInStream = getAssets().open(C.assets.BUNDLES_JRE);
                    FileUtils.extractTarXzToDisk(libsBundleInStream, jrePath, this, 0);
                }
            } catch (IOException e) {
                finishWithError(getString(R.string.dialog_title_failed_to_install_dependencies), e.toString());
                return;
            }

            Long jre25HashOld = oldBundlesHashesMap.get(C.assets.BUNDLES_JRE25);
            try {
                Long jre25HashNew = FileUtils.generateCRC32ForAsset(this, C.assets.BUNDLES_JRE25);
                newBundlesHashesMap.put(C.assets.BUNDLES_JRE25, jre25HashNew);
                if (jre25HashOld == null || !jre25HashOld.equals(jre25HashNew)) {
                    String jre25Path = AppStorage.requireSingleton().getHomePath() + "/" + C.deps.JRE_25;
                    File jre25Dir = new File(jre25Path);
                    if (jre25Dir.exists())
                        FileUtils.deleteDirectory(jre25Dir);
                    InputStream jre25BundleInStream = getAssets().open(C.assets.BUNDLES_JRE25);
                    FileUtils.extractTarXzToDisk(jre25BundleInStream, jre25Path, this, 0);
                }
            } catch (IOException e) {
                finishWithError(getString(R.string.dialog_title_failed_to_install_dependencies), e.toString());
                return;
            }

            Long jre21HashOld = oldBundlesHashesMap.get(C.assets.BUNDLES_JRE21);
            try {
                Long jre21HashNew = FileUtils.generateCRC32ForAsset(this, C.assets.BUNDLES_JRE21);
                newBundlesHashesMap.put(C.assets.BUNDLES_JRE21, jre21HashNew);
                if (jre21HashOld == null || !jre21HashOld.equals(jre21HashNew)) {
                    String jre21Path = AppStorage.requireSingleton().getHomePath() + "/" + C.deps.JRE_21;
                    File jre21Dir = new File(jre21Path);
                    if (jre21Dir.exists())
                        FileUtils.deleteDirectory(jre21Dir);
                    InputStream jre21BundleInStream = getAssets().open(C.assets.BUNDLES_JRE21);
                    FileUtils.extractTarXzToDisk(jre21BundleInStream, jre21Path, this, 0);
                }
            } catch (IOException e) {
                finishWithError(getString(R.string.dialog_title_failed_to_install_dependencies), e.toString());
                return;
            }

            Long libsHashOld = oldBundlesHashesMap.get(C.assets.BUNDLES_LIBS);
            try {
                Long libsHashNew = FileUtils.generateCRC32ForAsset(this, C.assets.BUNDLES_LIBS);
                newBundlesHashesMap.put(C.assets.BUNDLES_LIBS, libsHashNew);
                if (libsHashOld == null || !libsHashOld.equals(libsHashNew)) {
                    String libsPath = AppStorage.requireSingleton().getHomePath() + "/" + C.deps.LIBS;
                    File libsDir = new File(libsPath);
                    if (libsDir.exists())
                        FileUtils.deleteDirectory(libsDir);
                    InputStream libsBundleInStream = getAssets().open(C.assets.BUNDLES_LIBS);
                    FileUtils.extractTarXzToDisk(libsBundleInStream, libsPath, this, 0);
                }
            } catch (IOException e) {
                finishWithError(getString(R.string.dialog_title_failed_to_install_dependencies), e.toString());
                return;
            }

            Long jarsHashOld = oldBundlesHashesMap.get(C.assets.BUNDLES_JARS);
            try {
                Long jarsHashNew = FileUtils.generateCRC32ForAsset(this, C.assets.BUNDLES_JARS);
                newBundlesHashesMap.put(C.assets.BUNDLES_JARS, jarsHashNew);
                if (jarsHashOld == null || !jarsHashOld.equals(jarsHashNew)) {
                    String jarsPath = AppStorage.requireSingleton().getHomePath() + "/" + C.deps.JARS;
                    File jarsDir = new File(jarsPath);
                    if (jarsDir.exists())
                        FileUtils.deleteDirectory(jarsDir);
                    InputStream jarsBundleInStream = getAssets().open(C.assets.BUNDLES_JARS);
                    FileUtils.extractTarToDisk(jarsBundleInStream, jarsPath, this, 0);
                }
            } catch (IOException e) {
                finishWithError(getString(R.string.dialog_title_failed_to_install_dependencies), e.toString());
                return;
            }

            bundlesJson = gson.toJson(newBundlesHashesMap);
            prefs.edit()
                    .putString(C.shprefs.keys.INSTALLED_BUNDLES, bundlesJson)
                    .putBoolean(C.shprefs.keys.ARE_DEPENDENCIES_INSTALLED, true)
                    .apply();

            finish(getString(R.string.dialog_title_dependencies_installed), null);
        });
    }

    private void finish(String title, String message) {
        this.taskState.postValue(new TaskState(title, message, -1, 0, true, false));
    }

    private void finishWithError(String title, String error) {
        Log.e(LOG_TAG, error);
        this.taskState.postValue(new TaskState(title, error, -1, 0, false, true));
    }

    private void announceExtraction() {
        onProgressUpdate(getString(R.string.extracting), -1, 0);
    }

    /** Handles whatever a direct link downloaded: a GOG .sh installer, a ZIP with installers, or a game ZIP. */
    private void extractDownloadedArchive(File archive, GameInstance gameInstance) throws IOException {
        File gameDir = new File(gameInstance.getGamePath());
        if (GogInstallerExtractor.isMakeselfInstaller(archive)) {
            onProgressUpdate(getString(R.string.gog_extracting), -1, 0);
            GogInstallerExtractor.extractInstaller(archive, gameDir, this);
            return;
        }
        List<String> names = new ArrayList<>();
        try (org.apache.commons.compress.archivers.zip.ZipFile zf = PrefixedZip.open(archive)) {
            for (Enumeration<org.apache.commons.compress.archivers.zip.ZipArchiveEntry> en = zf.getEntries();
                 en.hasMoreElements(); ) {
                names.add(en.nextElement().getName());
            }
        }
        if (GogInstallerExtractor.isInstallerBundle(names)) {
            File cache = new File(getCacheDir(), "gog-install");
            try {
                onProgressUpdate(getString(R.string.gog_extracting), -1, 0);
                try (InputStream in = new FileInputStream(archive)) {
                    GogInstallerExtractor.extractBundle(in, archive.length(), gameDir, cache, this);
                }
            } finally {
                FileUtils.deleteDirectory(cache);
            }
        } else if (looksLikeGogPayload(names)) {
            onProgressUpdate(getString(R.string.gog_extracting), -1, 0);
            GogInstallerExtractor.extractInstaller(archive, gameDir, this);
        } else {
            announceExtraction();
            try (InputStream in = new FileInputStream(archive)) {
                FileUtils.extractZipToDisk(in, gameDir.getAbsolutePath(), this, archive.length());
            }
        }
    }

    private static boolean looksLikeGogPayload(List<String> names) {
        for (String name : names) {
            String n = name.replace('\\', '/');
            if (n.contains("/game/") && n.contains("data/noarch")) return true;
        }
        return false;
    }

    private void installGameFromZip(GameInstance gameInstance, Uri zipUri) throws IOException {
        ContentResolver contentResolver = getApplicationContext().getContentResolver();

        try (InputStream inputStream = contentResolver.openInputStream(zipUri)) {
            if (inputStream == null) throw new IOException("Cannot open the selected archive");
            long fileSize = archiveSize(zipUri);
            announceExtraction();
            FileUtils.extractZipToDisk(inputStream, gameInstance.getGamePath(), this, fileSize);
        }
    }

    // The game files come in four shapes: a normal ZIP of the Linux build,
    // GOG's Linux installer (a shell script with the game ZIP appended), a ZIP
    // wrapping such installers, or a plain game folder.
    private void installGameFiles(GameInstance gameInstance, Uri archiveUri, String kind) throws IOException {
        File gameDir = new File(gameInstance.getGamePath());
        File cache = new File(getCacheDir(), "gog-install");
        if (GogInstallerExtractor.KIND_FOLDER.equals(kind)) {
            if (!"file".equals(archiveUri.getScheme())) throw new IOException("Not a folder: " + archiveUri);
            copyGameFolder(new File(archiveUri.getPath()), gameDir);
        } else if (GogInstallerExtractor.KIND_INSTALLER.equals(kind)) {
            File installer = "file".equals(archiveUri.getScheme()) ? new File(archiveUri.getPath()) : null;
            File spooled = null;
            try {
                if (installer == null) {
                    // Prefer extracting straight from the provider's seekable
                    // file descriptor, avoiding a second 5 GB copy. Providers
                    // that only expose a pipe are spooled into cache instead.
                    if (!tryExtractInstallerFromChannel(archiveUri, gameDir)) {
                        if (!cache.isDirectory() && !cache.mkdirs()) throw new IOException("Failed to create " + cache);
                        spooled = new File(cache, "installer.sh");
                        onProgressUpdate(getString(R.string.gog_extracting), -1, 0);
                        try (InputStream in = getContentResolver().openInputStream(archiveUri)) {
                            if (in == null) throw new IOException("Cannot open the GOG installer");
                            GogInstallerExtractor.spool(in, archiveSize(archiveUri), spooled, this);
                        }
                        installer = spooled;
                        onProgressUpdate(getString(R.string.gog_extracting), -1, 0);
                        GogInstallerExtractor.extractInstaller(installer, gameDir, this);
                    }
                } else {
                    onProgressUpdate(getString(R.string.gog_extracting), -1, 0);
                    GogInstallerExtractor.extractInstaller(installer, gameDir, this);
                }
            } finally {
                if (spooled != null) FileUtils.deleteDirectory(cache);
            }
        } else if (GogInstallerExtractor.KIND_BUNDLE.equals(kind)) {
            try (InputStream in = getContentResolver().openInputStream(archiveUri)) {
                if (in == null) throw new IOException("Cannot open the selected archive");
                onProgressUpdate(getString(R.string.gog_extracting), -1, 0);
                GogInstallerExtractor.extractBundle(in, archiveSize(archiveUri), gameDir, cache, this);
            } finally {
                FileUtils.deleteDirectory(cache);
            }
        } else {
            installGameFromZip(gameInstance, archiveUri);
        }
    }


    private boolean tryExtractInstallerFromChannel(Uri archiveUri, File gameDir) throws IOException {
        ParcelFileDescriptor pfd;
        try {
            pfd = getContentResolver().openFileDescriptor(archiveUri, "r");
        } catch (Exception e) {
            return false;
        }
        if (pfd == null) return false;
        try (ParcelFileDescriptor.AutoCloseInputStream in =
                     new ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
            FileChannel ch = in.getChannel();
            try {
                ch.position(0);
            } catch (IOException | RuntimeException e) {
                return false;
            }
            onProgressUpdate(getString(R.string.gog_extracting), -1, 0);
            GogInstallerExtractor.extractInstaller(ch, "GOG installer", gameDir, this);
            return true;
        } catch (IOException | RuntimeException e) {
            Log.w(LOG_TAG, "Direct GOG extraction failed, falling back to spooling", e);
            return false;
        }
    }

    private void applyPostInstallPatches(GameInstance gameInstance) {
        // 42.20+ redundantly loads Android FMOD from the HotSpot VM. Zomdroid
        // has already loaded and initialized it on ART; keep only
        // fmodintegration64 here.
        com.zomdroid.patch.FmodLoadPatchApplier.applyIfNeeded(gameInstance);
        // Bink has no ARM64 library. Make getVideo() return the already
        // supported "unavailable" result instead of throwing every UI frame.
        com.zomdroid.patch.BinkVideoPatchApplier.applyIfNeeded(gameInstance);
        // Heal a leftover Lighting stub if the instance dir survived from an
        // older launcher version.
        com.zomdroid.patch.LightingTransmissionPatchApplier.restoreOriginalIfStubbed(gameInstance);
    }

    private void copyGameFolder(File src, File dst) throws IOException {
        if (!src.isDirectory()) throw new IOException("Game folder not found: " + src);
        onProgressUpdate(getString(R.string.copying_game_files), -1, 0);
        long total = folderSize(src);
        if (!dst.isDirectory() && !dst.mkdirs()) throw new IOException("Failed to create " + dst);
        long free = dst.getUsableSpace();
        if (total > 0 && free > 0 && free < total) {
            throw new IOException("Not enough free space: the game needs " + (total >> 20)
                    + " MB, " + (free >> 20) + " MB available");
        }
        copyGameFolder(src, dst, new long[]{0}, total);
    }

    private void copyGameFolder(File src, File dst, long[] copied, long total) throws IOException {
        File[] files = src.listFiles();
        if (files == null) throw new IOException("Cannot read " + src);
        if (!dst.isDirectory() && !dst.mkdirs()) throw new IOException("Failed to create " + dst);
        for (File f : files) {
            if (!isCopiedFromDownload(f)) continue;
            File target = new File(dst, f.getName());
            if (f.isDirectory()) {
                copyGameFolder(f, target, copied, total);
                continue;
            }
            try (InputStream is = new FileInputStream(f);
                 OutputStream os = new FileOutputStream(target)) {
                byte[] buf = new byte[256 * 1024];
                int r;
                while ((r = is.read(buf)) != -1) {
                    os.write(buf, 0, r);
                    copied[0] += r;
                    if (total > 0) onProgressUpdate(null, (int) (copied[0] * 100 / total), 100);
                }
            }
        }
    }

    private static long folderSize(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return 0;
        long size = 0;
        for (File f : files) {
            if (!isCopiedFromDownload(f)) continue;
            size += f.isDirectory() ? folderSize(f) : f.length();
        }
        return size;
    }

    private static boolean isCopiedFromDownload(File f) {
        return !Files.isSymbolicLink(f.toPath()) && !f.getName().startsWith(".zomdroid_complete_");
    }

    private long archiveSize(Uri uri) {
        if ("file".equals(uri.getScheme())) return new File(uri.getPath()).length();
        try {
            return FileUtils.queryFileSize(getContentResolver(), uri);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private void reconcilePresetWithGameFiles(GameInstance gameInstance) {
        InstallationPreset detected = PresetManager.detectFromGameDir(new File(gameInstance.getGamePath()));
        if (detected == null || detected.name.equals(gameInstance.getPresetName())) return;
        Log.i(LOG_TAG, "Game files are " + detected.name + ", instance was created as "
                + gameInstance.getPresetName() + " - switching preset");
        gameInstance.applyPreset(detected);
    }

    // Files/dirs that mark the real Project Zomboid install root, across all builds.
    private static final String[] GAME_ROOT_MARKERS = {
            "ProjectZomboid64.json", "ProjectZomboid64", "projectzomboid.jar", "zombie"
    };

    private boolean isGameRoot(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        File[] files = dir.listFiles();
        if (files == null) return false;
        for (File f : files) {
            for (String marker : GAME_ROOT_MARKERS) {
                if (f.getName().equalsIgnoreCase(marker)) return true;
            }
        }
        return false;
    }

    private File findGameRoot(File dir) {
        if (isGameRoot(dir)) return dir;
        File[] children = dir.listFiles(FileUtils::isWalkableDirectory);
        if (children == null) return null;
        for (File child : children) {
            File found = findGameRoot(child);
            if (found != null) return found;
        }
        return null;
    }

    private void flattenGameRootIfWrapped(File gameDir) throws IOException {
        if (isGameRoot(gameDir)) return;
        File root = findGameRoot(gameDir);
        if (root == null || root.equals(gameDir)) return;

        Log.i(LOG_TAG, "Game root nested at " + root + " - flattening into " + gameDir);

        File tmp = new File(gameDir.getParentFile(), gameDir.getName() + "__pzroot_tmp");
        if (tmp.exists()) FileUtils.deleteDirectory(tmp);

        if (!root.renameTo(tmp)) {
            copyDirectory(root, tmp);
        }
        FileUtils.deleteDirectory(gameDir);
        if (!tmp.renameTo(gameDir)) {
            copyDirectory(tmp, gameDir);
            FileUtils.deleteDirectory(tmp);
        }
    }

    private void copyDirectory(File src, File dst) throws IOException {
        dst.mkdirs();
        File[] files = src.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (Files.isSymbolicLink(f.toPath())) continue;
            File target = new File(dst, f.getName());
            if (f.isDirectory()) {
                copyDirectory(f, target);
            } else {
                copyFile(f, target);
            }
        }
    }

    private void copyFile(File src, File dst) throws IOException {
        try (InputStream is = new FileInputStream(src);
             OutputStream os = new FileOutputStream(dst)) {
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = is.read(buf)) != -1) os.write(buf, 0, r);
        }
    }

    // Build 42.20+ layout:
    //   game/natives/*.so                    (Linux x86_64)
    //   game/natives/android/arm64-v8a/*.so  (Android arm64)
    // Zomdroid's established layout:
    //   game/*.so
    //   game/android/arm64-v8a/*.so
    private void normalizeNativeLayoutFor4220(GameInstance gameInstance) throws IOException {
        File gameDir = new File(gameInstance.getGamePath());
        File newLinuxDir = new File(gameDir, "natives");
        File layoutMarker = new File(newLinuxDir, "libPZBullet64.so");
        if (!layoutMarker.isFile()) return;

        gameInstance.markBuild4220Plus();
        Log.i(LOG_TAG, "Detected Build 42.20+ native layout; normalizing for Zomdroid");

        File newAndroidDir = new File(newLinuxDir, "android/arm64-v8a");
        File oldAndroidDir = new File(gameDir, "android/arm64-v8a");

        moveSharedLibraries(newAndroidDir, oldAndroidDir);
        moveSharedLibraries(newLinuxDir, gameDir);

        deleteDirectoryIfEmpty(newAndroidDir);
        deleteDirectoryIfEmpty(new File(newLinuxDir, "android"));
        deleteDirectoryIfEmpty(newLinuxDir);
    }

    private void moveSharedLibraries(File sourceDir, File targetDir) throws IOException {
        File[] libraries = sourceDir.listFiles(
                file -> file.isFile() && file.getName().endsWith(".so"));
        if (libraries == null || libraries.length == 0) return;
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw new IOException("Failed to create native library directory "
                    + targetDir.getAbsolutePath());
        }

        for (File source : libraries) {
            File target = new File(targetDir, source.getName());
            try {
                Files.move(source.toPath(), target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException moveError) {
                copyFile(source, target);
                if (!source.delete()) {
                    throw new IOException("Copied but failed to remove "
                            + source.getAbsolutePath(), moveError);
                }
            }
            Log.i(LOG_TAG, "Normalized native library: " + source.getAbsolutePath()
                    + " -> " + target.getAbsolutePath());
        }
    }

    private void deleteDirectoryIfEmpty(File dir) {
        File[] children = dir.listFiles();
        if (children != null && children.length == 0 && !dir.delete()) {
            Log.w(LOG_TAG, "Failed to remove empty directory " + dir.getAbsolutePath());
        }
    }

    private void maybeDisableLibFor42(GameInstance gameInstance) {
        File gameDir = new File(gameInstance.getGamePath());
        File pzJar = new File(gameDir, "projectzomboid.jar");
        if (!pzJar.exists()) return;

        File soDir = new File(gameDir, "android/arm64-v8a");
        com.zomdroid.patch.NativeLibraryWorkarounds.disableIncompleteNativeLibraries(gameInstance);
        disableIncompleteNativeLibs(gameInstance, gameDir, soDir);
    }

    private void disableIncompleteNativeLibs(GameInstance gameInstance, File gameDir, File soDir) {
        File[] nativeLibs = soDir.listFiles((dir, name) -> name.endsWith(".so"));
        if (nativeLibs == null) return;

        for (File nativeLib : nativeLibs) {
            File linuxTwin = new File(gameDir, nativeLib.getName());
            if (!linuxTwin.exists()) continue;

            Set<String> expected = ElfSymbols.readExportedJniSymbols(linuxTwin);
            Set<String> present = ElfSymbols.readExportedJniSymbols(nativeLib);
            if (expected == null || present == null || expected.isEmpty()) continue;

            Set<String> missing = new TreeSet<>(expected);
            missing.removeAll(present);
            if (missing.isEmpty()) continue;

            Log.w(LOG_TAG, "Disabling " + nativeLib.getName() + ": the Android build is missing "
                    + missing.size() + " JNI method(s) exported by the Linux build, first: "
                    + missing.iterator().next());
            maybeDisableLib(soDir, nativeLib.getName());
        }
    }

    private void maybeDisableLib(File soDir, String libName) {
        File so = new File(soDir, libName);
        if (!so.exists()) return;

        File disabled = new File(soDir, libName + ".disabled");
        if (disabled.exists()) {
            //noinspection ResultOfMethodCallIgnored
            so.delete();
            return;
        }

        if (!so.renameTo(disabled)) {
            throw new RuntimeException("Failed to rename " + libName + ": " + so.getAbsolutePath());
        }

        Log.i(LOG_TAG, "Disabled incompatible ARM64 library " + libName + " -> " + disabled.getName());
    }

    private void maybePatchShaderUnitCombine(GameInstance gameInstance) {
        com.zomdroid.patch.ShaderUnitPatchApplier.applyIfNeeded(gameInstance);
    }

    private void extractProjectZomboidJarSimple(GameInstance gameInstance) throws IOException {
        File gameDir = new File(gameInstance.getGamePath());
        File jar = new File(gameDir, "projectzomboid.jar");
        if (!jar.exists()) return;

        Log.i(LOG_TAG, "42.13+: extracting projectzomboid.jar");
        try (InputStream is = new FileInputStream(jar)) {
            announceExtraction();
            FileUtils.extractZipToDisk(is, gameDir.getAbsolutePath(), this, jar.length());
        }
    }

    @Override
    public void onTimeout(int startId) {
        super.onTimeout(startId);
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onCreate() {
        super.onCreate();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
    }

    private Notification buildNotification(String title) {
        Intent notificationIntent = new Intent(this, LauncherActivity.class);
        notificationIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this,
                0,
                notificationIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );
        notificationBuilder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(title)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setOngoing(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setContentIntent(pendingIntent)
                .setSmallIcon(R.mipmap.ic_launcher_foreground)
                .setAutoCancel(false);
        return notificationBuilder.build();
    }

    @Override
    public void onProgressUpdate(String message, int progress, int progressMax) {
        if (System.currentTimeMillis() - lastProgressUpdateMs < 500) return;
        lastProgressUpdateMs = System.currentTimeMillis();

        TaskState currentState = this.taskState.getValue();
        this.taskState.postValue(new TaskState(currentState == null ? null : currentState.title,
                message, progress, progressMax, false, false));

        handler.post(() -> {
            if (ActivityCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                return;
            }
            if (message != null) {
                notificationBuilder.setContentText(message);
            }
            if (progress < 0)
                notificationBuilder.setProgress(0, 0, true);
            else
                notificationBuilder.setProgress(progressMax, progress, false);
            notificationManager.notify(NOTIFICATION_ID, notificationBuilder.build());
        });
    }


    public LiveData<TaskState> getTaskState() {
        return taskState;
    }

    public class LocalBinder extends Binder {
        public InstallerService getService() {
            return InstallerService.this;
        }
    }

    public enum Task {
        CREATE_GAME_INSTANCE,
        DELETE_GAME_INSTANCE,
        INSTALL_DEPENDENCIES,
        DOWNLOAD_GAME_INSTANCE,
        INSTALL_MODS,
        IMPORT_MOD_ZIP,
        DOWNLOAD_MOD_URL,
        INSTALL_MARKET_MOD
    }

    public static class TaskState {
        public final String title;
        public final String message;
        public final int progress;
        public final int progressMax;
        public final boolean isFinished;
        public final boolean isFinishedWithError;

        public TaskState(String title, String message, int progress, int progressMax, boolean isFinished, boolean isFinishedWithError) {
            this.title = title;
            this.message = message;
            this.progress = progress;
            this.progressMax = progressMax;
            this.isFinished = isFinished;
            this.isFinishedWithError = isFinishedWithError;
        }
    }
}
