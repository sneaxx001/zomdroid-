package com.zomdroid.tools;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;

import com.zomdroid.AppStorage;
import com.zomdroid.C;
import com.zomdroid.GameLauncher;
import com.zomdroid.InstallerService;
import com.zomdroid.LauncherPreferences;
import com.zomdroid.R;
import com.zomdroid.game.GameInstance;
import com.zomdroid.game.GameInstanceManager;
import com.zomdroid.game.InstallationPreset;
import com.zomdroid.game.PresetManager;
import com.zomdroid.perf.InstanceDefaults;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * In-place instance repair (re-apply runtime patches, re-detect the build preset,
 * verify game/dependency files) and the diagnostics report used for support.
 */
public final class InstanceTools {
    private InstanceTools() {
    }

    /**
     * Heals an instance using only the files already on disk. If core dependencies
     * are missing, queues the InstallerService dependency task and says so in the report.
     */
    public static String repair(Context context, GameInstance instance) {
        List<String> lines = new ArrayList<>();

        File gameDir = new File(instance.getGamePath());
        if (!gameDir.isDirectory()) {
            lines.add(context.getString(R.string.repair_game_dir_missing));
        }
        InstallationPreset detected = PresetManager.detectFromGameDir(gameDir);
        if (detected == null) {
            lines.add(context.getString(R.string.repair_build_unknown));
        } else if (!detected.name.equals(instance.getPresetName())) {
            instance.applyPreset(detected);
            lines.add(context.getString(R.string.repair_build_switched, detected.name));
        } else {
            lines.add(context.getString(R.string.repair_build_ok, detected.name));
        }

        try {
            GameLauncher.prepareInstance(instance);
            lines.add(context.getString(R.string.repair_patches_reapplied));
        } catch (RuntimeException e) {
            lines.add(context.getString(R.string.repair_patches_failed, e.toString()));
        }

        if (instance.hasGameFiles()) {
            lines.add(context.getString(R.string.repair_game_files_ok));
        } else {
            lines.add(context.getString(R.string.repair_game_files_missing));
        }
        if (instance.hasFilesForLinux()) {
            lines.add(context.getString(R.string.repair_linux_files_ok));
        } else {
            lines.add(context.getString(R.string.repair_linux_files_missing));
        }

        String home = AppStorage.requireSingleton().getHomePath();
        SharedPreferences prefs = context.getSharedPreferences(C.shprefs.NAME, Context.MODE_PRIVATE);
        boolean depsOk = prefs.getBoolean(C.shprefs.keys.ARE_DEPENDENCIES_INSTALLED, false);
        boolean jre21Ok = new File(home, C.deps.JRE_21 + "/lib/server/libjvm.so").isFile();
        boolean jre25Ok = new File(home, C.deps.JRE_25 + "/lib/server/libjvm.so").isFile();
        boolean libsOk = new File(home, C.deps.LIBS_ANDROID_ARM64_v8a).isDirectory();
        boolean jarsOk = new File(home, C.deps.JARS_ZOMDROID_AGENT).isFile();
        if (depsOk && jre21Ok && jre25Ok && libsOk && jarsOk) {
            lines.add(context.getString(R.string.repair_deps_ok));
        } else {
            lines.add(context.getString(R.string.repair_deps_missing));
            Intent intent = new Intent(context, InstallerService.class);
            intent.putExtra(InstallerService.EXTRA_COMMAND,
                    InstallerService.Task.INSTALL_DEPENDENCIES.ordinal());
            context.startForegroundService(intent);
            lines.add(context.getString(R.string.repair_deps_queued));
        }

        GameInstanceManager.requireSingleton().saveInstances();
        return String.join("\n", lines);
    }

    /** Builds a plain-text diagnostics report (device, storage, instance, runtimes). */
    public static String buildReport(Context context, GameInstance instance) {
        StringBuilder sb = new StringBuilder();
        try {
            PackageInfo pi = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            sb.append("Zomdroid- ").append(pi.versionName)
                    .append(" (").append(pi.getLongVersionCode()).append(")\n");
        } catch (Exception e) {
            sb.append("Zomdroid- (version unknown)\n");
        }
        sb.append("\n[Device]\n");
        sb.append("Brand/Model: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append("Android: ").append(Build.VERSION.RELEASE).append(" (API ")
                .append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("ABIs: ").append(Arrays.toString(Build.SUPPORTED_ABIS)).append('\n');
        sb.append("Hardware: ").append(Build.HARDWARE).append('\n');
        if (Build.VERSION.SDK_INT >= 31) {
            sb.append("SoC: ").append(Build.SOC_MANUFACTURER).append(' ')
                    .append(Build.SOC_MODEL).append('\n');
        }

        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            sb.append(String.format(Locale.US, "RAM: %.1f GB total, %.1f GB available%s\n",
                    mi.totalMem / 1073741824d, mi.availMem / 1073741824d,
                    mi.lowMemory ? " (low memory)" : ""));
        }
        try {
            File data = Environment.getDataDirectory();
            StatFs stat = new StatFs(data.getAbsolutePath());
            sb.append(String.format(Locale.US, "Storage: %.1f GB free of %.1f GB (data)\n",
                    stat.getAvailableBytes() / 1073741824d, stat.getTotalBytes() / 1073741824d));
        } catch (RuntimeException ignored) {
        }

        LauncherPreferences prefs = LauncherPreferences.getSingleton();
        sb.append("\n[Instance: ").append(instance.getName()).append("]\n");
        sb.append("Build: ").append(instance.getBuildVersion())
                .append(" / preset: ").append(instance.getPresetName()).append('\n');
        sb.append("Install finished: ").append(instance.isInstallationFinished())
                .append(", game files: ").append(instance.hasGameFiles())
                .append(", Linux files: ").append(instance.hasFilesForLinux())
                .append(", 42.20+ layout: ").append(instance.isBuild4220Plus()).append('\n');
        if (prefs != null) {
            sb.append("Renderer: ").append(InstanceDefaults.effectiveRenderer(instance, prefs))
                    .append(", driver: ").append(InstanceDefaults.effectiveVulkanDriver(instance, prefs))
                    .append('\n');
            sb.append("Render scale: ")
                    .append((int) (InstanceDefaults.effectiveRenderScale(instance, prefs) * 100))
                    .append("%, audio: ").append(InstanceDefaults.effectiveAudioAPI(instance, prefs))
                    .append(", FPS overlay: ").append(InstanceDefaults.effectiveShowPerfOverlay(instance, prefs))
                    .append('\n');
            sb.append("Performance profile: ").append(prefs.getPerformanceProfile()).append('\n');
        }
        String heap = instance.getHeapOverride();
        sb.append("Heap override: ").append(heap == null || heap.isEmpty() ? "(global)" : heap).append('\n');
        sb.append("Auto backup: ").append(instance.isAutoBackupEnabled()).append('\n');
        sb.append(String.format(Locale.US, "Saves: %.1f MB, backups: %.1f MB\n",
                dirSize(InstanceBackup.savesDir(instance)) / 1048576d,
                dirSize(InstanceBackup.backupsDir(instance)) / 1048576d));

        File modsDir = new File(instance.getModsPath());
        File[] modDirs = modsDir.listFiles(File::isDirectory);
        int enabled = 0, disabled = 0;
        if (modDirs != null) {
            for (File d : modDirs) {
                if (d.getName().equals(".import_tmp")) continue;
                if (d.getName().endsWith(".disabled")) disabled++;
                else enabled++;
            }
        }
        sb.append("Mods: ").append(enabled).append(" enabled, ").append(disabled).append(" disabled")
                .append(", ZombieBuddy jar: ").append(instance.hasZombieBuddy()).append('\n');

        String home = AppStorage.requireSingleton().getHomePath();
        sb.append("\n[Runtime]\n");
        SharedPreferences sp = context.getSharedPreferences(C.shprefs.NAME, Context.MODE_PRIVATE);
        sb.append("Dependencies installed flag: ")
                .append(sp.getBoolean(C.shprefs.keys.ARE_DEPENDENCIES_INSTALLED, false)).append('\n');
        sb.append("JRE21: ").append(new File(home, C.deps.JRE_21 + "/lib/server/libjvm.so").isFile())
                .append(", JRE25: ").append(new File(home, C.deps.JRE_25 + "/lib/server/libjvm.so").isFile())
                .append('\n');
        sb.append("Android arm64 libs: ").append(new File(home, C.deps.LIBS_ANDROID_ARM64_v8a).isDirectory())
                .append(", Linux x86_64 libs: ").append(new File(home, C.deps.LIBS_LINUX_X86_64).isDirectory())
                .append('\n');
        sb.append("projectzomboid.jar: ")
                .append(new File(instance.getGamePath(), "projectzomboid.jar").isFile()).append('\n');
        sb.append("Log files: ").append(home).append("/log.txt, lastlog.txt\n");
        return sb.toString();
    }

    public static long dirSize(File dir) {
        if (dir == null || !dir.exists()) return 0;
        if (dir.isFile()) return dir.length();
        File[] files = dir.listFiles();
        if (files == null) return 0;
        long size = 0;
        for (File file : files) {
            size += file.isDirectory() ? dirSize(file) : file.length();
        }
        return size;
    }
}
