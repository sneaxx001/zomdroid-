package com.zomdroid;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import android.view.Surface;

import com.zomdroid.input.InputNativeInterface;
import com.zomdroid.game.GameInstance;
import com.zomdroid.perf.InstanceDefaults;

import java.io.File;
import java.util.ArrayList;

public class GameLauncher {
    private static final String LOG_TAG = GameLauncher.class.getName();

    public static void launch(GameInstance gameInstance) throws ErrnoException {
        LauncherPreferences prefs = LauncherPreferences.requireSingleton();
        LauncherPreferences.Renderer renderer =
                InstanceDefaults.effectiveRenderer(gameInstance, prefs);
        LauncherPreferences.VulkanDriver vulkanDriver =
                InstanceDefaults.effectiveVulkanDriver(gameInstance, prefs);

        prepareInstance(gameInstance);

        Os.setenv("LIBGL_MIPMAP", "1", false);

        Os.setenv("BOX64_LOG", "1", false);
        Os.setenv("BOX64_SHOWBT", "1", false);

        Os.setenv("BOX64_LD_LIBRARY_PATH", gameInstance.getLdLibraryPathForEmulation(), false);
        // x86 emulation TSO barriers for the multithreaded Lighting library.
        Os.setenv("BOX64_DYNAREC_STRONGMEM", "3", false);
        Os.setenv("BOX64_DYNAREC_BIGBLOCK", "0", false);

        Os.setenv("GALLIUM_DRIVER", "zink", false);

        Os.setenv("ZOMDROID_CACHE_DIR", AppStorage.requireSingleton().getCachePath(), false);
        Os.setenv("ZOMDROID_RENDERER", renderer.name(), false);

        switch (renderer) {
            case ZINK_ZFA:
            case ZINK_OSMESA:
                String vulkanDriverName = vulkanDriver.libName;
                if (vulkanDriverName != null) {
                    Os.setenv("ZOMDROID_VULKAN_DRIVER_NAME", vulkanDriverName, false);
                }
                Os.setenv("ZOMDROID_GLES_MAJOR", "3", false);
                Os.setenv("ZOMDROID_GLES_MINOR", "1", false);
                break;
            default:
                Os.setenv("ZOMDROID_GLES_MAJOR", "2", false);
                Os.setenv("ZOMDROID_GLES_MINOR", "1", false);
                if (!gameInstance.isBuild42()) {
                    // GL4ES honours LIBGL_SHRINK; mode 7 shrinks only textures
                    // above 512px and keeps Build 41 startup within phone memory.
                    Os.setenv("LIBGL_SHRINK", "7", false);
                }
                break;
        }

        Os.setenv("ZOMDROID_AUDIO_API",
                InstanceDefaults.effectiveAudioAPI(gameInstance, prefs).name(), false);

        if (prefs.isDebug()) {
            Os.setenv("BOX64_LOG", "3", true);
            Os.setenv("MESA_DEBUG", "1", false);
        }

        // Apply user-defined environment variables
        String userEnvVars = prefs.getEnvVars();
        if (userEnvVars != null && !userEnvVars.isEmpty()) {
            for (String line : userEnvVars.split("\n")) {
                line = line.trim();
                int eq = line.indexOf('=');
                if (eq > 0) {
                    String key = line.substring(0, eq).trim();
                    String val = line.substring(eq + 1).trim();
                    if (!key.isEmpty()) {
                        Os.setenv(key, val, true);
                        Log.d(LOG_TAG, "User env: " + key + "=" + val);
                    }
                }
            }
        }

        initZomdroidWindow();
        InputNativeInterface.sendJoystickConnected();

        ArrayList<String> jvmArgs = gameInstance.getJvmArgsAsList();

        // Apply user-defined JVM arguments
        String userJvmArgs = prefs.getJvmArgs();
        if (userJvmArgs != null && !userJvmArgs.isEmpty()) {
            for (String arg : userJvmArgs.split("\n")) {
                arg = arg.trim();
                if (!arg.isEmpty()) {
                    jvmArgs.add(arg);
                }
            }
        }

        // Per-instance heap (set automatically at creation) wins over the
        // global profile heap because it is added later.
        String heapOverride = gameInstance.getHeapOverride();
        if (heapOverride != null && !heapOverride.isEmpty()) {
            for (String arg : heapOverride.split(" ")) {
                arg = arg.trim();
                if (!arg.isEmpty()) jvmArgs.add(arg);
            }
        }
        if (!gameInstance.isBuild42()) {
            // Build 41: enforce a phone-safe heap even for instances created by
            // older launcher versions (which could carry -Xmx4g/-Xmx5g) or
            // global profile args. GL4ES needs the rest of the process memory.
            jvmArgs.removeIf(arg -> arg.startsWith("-Xms") || arg.startsWith("-Xmx"));
            Context ctx = ZomdroidApplication.getCurrentActivity();
            String safeHeap = InstanceDefaults.build41HeapArgs(ctx);
            for (String arg : safeHeap.split(" ")) {
                arg = arg.trim();
                if (!arg.isEmpty()) jvmArgs.add(arg);
            }
        }

        jvmArgs.add("-Dorg.lwjgl.opengl.libname=" + renderer.libName);
        jvmArgs.add("-Dzomdroid.renderer=" + renderer.name());
        jvmArgs.add("-Dzomboid.steam=0");
        jvmArgs.add("-Dzomboid.znetlog=1");
        jvmArgs.add("-XX:ErrorFile=/dev/stdout");

        ArrayList<String> args = gameInstance.getArgsAsList();

        String homePath = AppStorage.requireSingleton().getHomePath();

        // Select JRE version: Build 41 with GL4ES uses JRE21; Build 42
        // (especially 42.12+) and newer renderers use JRE25.
        boolean preferJre21 = isLegacyRendererNeedingJre21(renderer) && !gameInstance.isBuild42();
        String jreFolder = selectJreFolder(homePath, preferJre21);
        String ldLibraryPath = AppStorage.requireSingleton().getLibraryPath() + ":/system/lib64:"
                + jreFolder + "/lib:" + jreFolder + "/lib/server:" + gameInstance.getJavaLibraryPath();
        GameLauncher.startGame(gameInstance.getGamePath(), ldLibraryPath, jvmArgs.toArray(new String[0]),
                gameInstance.getMainClassName(), args.toArray(new String[0]));
    }

    /**
     * Applies options seeding and runtime class/library repairs that an instance needs
     * before the game can start. Safe to run repeatedly; shared by launch and the
     * in-app "Repair" action so a broken/upgraded instance can be healed in place.
     */
    public static void prepareInstance(GameInstance gameInstance) {
        InstanceDefaults.seedOptionsIni(gameInstance);

        // Build 42 runtime class fixes. Instance creation already applies most of
        // these; running them at launch too covers instances upgraded from older
        // launcher versions and patches refreshed after an in-place game update.
        com.zomdroid.patch.ShaderUnitPatchApplier.applyIfNeeded(gameInstance);
        com.zomdroid.patch.FmodLoadPatchApplier.applyIfNeeded(gameInstance);
        com.zomdroid.patch.BinkVideoPatchApplier.applyIfNeeded(gameInstance);
        com.zomdroid.patch.LightingTransmissionPatchApplier.restoreOriginalIfStubbed(gameInstance);
        com.zomdroid.patch.ZNetStatisticsPatchApplier.applyIfNeeded(gameInstance);
        com.zomdroid.patch.MainScreenStatePatchApplier.applyIfNeeded(gameInstance);
        com.zomdroid.patch.ControllerTileCursorFix.applyIfNeeded(gameInstance);
        com.zomdroid.patch.CoreFromGameJar.apply(gameInstance);
        com.zomdroid.patch.NativeLibraryWorkarounds.disableIncompleteNativeLibraries(gameInstance);
        com.zomdroid.patch.PathfindingWorkaround.forceJavaPathfinderFor4212Plus(gameInstance);
        com.zomdroid.patch.LowercasePathAliases.repair(gameInstance);
        retireBundledJassimp();
        try { Os.unsetenv("ZOMDROID_JASSIMP64_OVERRIDE"); } catch (Throwable ignored) {}
        // A 42.12+ instance that a previous build disabled stays disabled until repaired -
        // the game would silently keep running the emulated importer forever otherwise.
        File disabledTisJassimp = new File(gameInstance.getGamePath(),
                "android/arm64-v8a/libjassimp64.so.disabled");
        if (disabledTisJassimp.isFile()) {
            File activeTisJassimp = new File(disabledTisJassimp.getParentFile(), "libjassimp64.so");
            if (!activeTisJassimp.exists() && disabledTisJassimp.renameTo(activeTisJassimp)) {
                Log.i(LOG_TAG, "Re-enabled the game's ARM64 libjassimp64.so");
            }
        }
    }

    private static String selectJreFolder(String homePath, boolean preferJre21) {
        String preferredPath = homePath + "/" + (preferJre21 ? C.deps.JRE_21 : C.deps.JRE_25);
        if (new File(preferredPath).exists()) {
            return preferredPath;
        }
        // Fallback to legacy JRE path if versioned folders don't exist yet
        String legacyPath = homePath + "/" + C.deps.JRE_ROOT;
        if (new File(legacyPath).exists()) {
            return legacyPath;
        }
        return preferredPath;
    }

    private static boolean isLegacyRendererNeedingJre21(LauncherPreferences.Renderer renderer) {
        return renderer == LauncherPreferences.Renderer.GL4ES;
    }

    /**
     * Takes our bundled libjassimp64.so off java.library.path so each game
     * version loads the importer it was built against (the game's own ARM64
     * build on 42.12+, or its x86_64 build through box64 on B41).
     */
    static void retireBundledJassimp() {
        File bundledJassimp = new File(AppStorage.requireSingleton().getHomePath(),
                C.deps.LIBS_ANDROID_ARM64_v8a + "/libjassimp64.so");
        if (!bundledJassimp.isFile()) return;
        File retired = new File(bundledJassimp.getParentFile(), "libjassimp64.so.zomdroid-543-off");
        if (bundledJassimp.renameTo(retired)) {
            Log.i(LOG_TAG, "Bundled libjassimp64.so retired; the game's own importer will load");
        } else {
            Log.w(LOG_TAG, "Failed to retire bundled libjassimp64.so");
        }
    }

    public static native int initZomdroidWindow();

    public static native void destroyZomdroidWindow();

    public static native int setSurface(Surface surface, int width, int height);

    public static native void destroySurface();

    static native void startGame(String gameDirPath, String libraryDirPath, String[] jvmArgs, String mainClassName, String[] args);
}
