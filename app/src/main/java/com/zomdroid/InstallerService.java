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
import com.zomdroid.mods.ModPack;
import com.zomdroid.perf.InstanceDefaults;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.util.HashMap;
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
    public static final String EXTRA_DOWNLOAD_URL = "com.zomdroid.InstallerService.EXTRA_DOWNLOAD_URL";
    public static final String EXTRA_MODS_MASK = "com.zomdroid.InstallerService.EXTRA_MODS_MASK";
    public static final String EXTRA_MOD_ZIP_URI = "com.zomdroid.InstallerService.EXTRA_MOD_ZIP_URI";
    private final IBinder binder = new LocalBinder();
    private static final ExecutorService executorService = Executors.newSingleThreadExecutor();
    private NotificationManagerCompat notificationManager;
    private NotificationCompat.Builder notificationBuilder;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private long lastProgressUpdateMs;
    private final MutableLiveData<TaskState> taskState = new MutableLiveData<>();

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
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
        executorService.submit(() -> {
            try {
                installGameFromZip(gameInstance, gameFilesArchiveUri);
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
                onProgressUpdate(getString(R.string.install_downloading), -1, 0);
                FileUtils.downloadToFile(downloadUrl, zipFile, this);
                try (InputStream zipIn = new FileInputStream(zipFile)) {
                    FileUtils.extractZipToDisk(zipIn, gameInstance.getGamePath(), this, zipFile.length());
                }
                // Free the space again; a failed download keeps its .part file
                // inside the downloads folder so it can be resumed on retry.
                if (zipFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    zipFile.delete();
                }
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

    private void installGameFromZip(GameInstance gameInstance, Uri zipUri) throws IOException {
        ContentResolver contentResolver = getApplicationContext().getContentResolver();

        try (InputStream inputStream = contentResolver.openInputStream(zipUri)) {
            long fileSize = FileUtils.queryFileSize(contentResolver, zipUri);
            FileUtils.extractZipToDisk(inputStream, gameInstance.getGamePath(), this, fileSize);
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
        IMPORT_MOD_ZIP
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
