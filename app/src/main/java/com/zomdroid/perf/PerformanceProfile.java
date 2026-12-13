package com.zomdroid.perf;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;

import com.zomdroid.LauncherPreferences;
import com.zomdroid.R;

import java.io.File;
import java.util.Locale;

/**
 * One-tap performance presets. A profile bundles the settings that matter
 * most for FPS on mobile: renderer (+ Vulkan driver on Adreno), resolution
 * scale, JVM heap/GC args and the Box64 log level.
 *
 * <p>Applying a profile only rewrites the values it manages (renderer for
 * Performance, render scale, heap/GC JVM lines, BOX64_LOG); any other
 * user-defined JVM args / env vars are preserved.
 */
public enum PerformanceProfile {
    PERFORMANCE(0.45f, "0"),
    BALANCED(0.65f, "0"),
    QUALITY(0.85f, "1");

    private final float renderScale;
    private final String box64Log;

    PerformanceProfile(float renderScale, String box64Log) {
        this.renderScale = renderScale;
        this.box64Log = box64Log;
    }

    public int labelResId() {
        switch (this) {
            case PERFORMANCE:
                return R.string.perf_profile_performance;
            case QUALITY:
                return R.string.perf_profile_quality;
            default:
                return R.string.perf_profile_balanced;
        }
    }

    public float renderScale() {
        return renderScale;
    }

    public String box64Log() {
        return box64Log;
    }

    /**
     * Heap size in whole GB for the given amount of device RAM.
     * Kept in the 2..8 GB range: Android must still fit the OS, native
     * emulation and the game process itself next to the Java heap.
     */
    public static int heapGbFor(long totalRamBytes, PerformanceProfile profile) {
        double ramGb = totalRamBytes / (1024d * 1024d * 1024d);
        double fraction;
        switch (profile) {
            case PERFORMANCE:
                fraction = 0.45;
                break;
            case QUALITY:
                fraction = 0.60;
                break;
            default:
                fraction = 0.50;
                break;
        }
        int heap = (int) Math.round(ramGb * fraction);
        if (heap < 2) heap = 2;
        if (heap > 8) heap = 8;
        return heap;
    }

    public static PerformanceProfile recommend(long totalRamBytes) {
        double ramGb = totalRamBytes / (1024d * 1024d * 1024d);
        return ramGb < 7d ? PERFORMANCE : BALANCED;
    }

    public static long totalRamBytes(Context context) {
        ActivityManager activityManager =
                (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (activityManager == null) return 6L * 1024 * 1024 * 1024;
        ActivityManager.MemoryInfo memoryInfo = new ActivityManager.MemoryInfo();
        activityManager.getMemoryInfo(memoryInfo);
        return memoryInfo.totalMem;
    }

    public static boolean isAdrenoDevice() {
        if (new File("/dev/kgsl-3d0").exists() || new File("/dev/kgsl/kgsl-3d0").exists()) {
            return true;
        }
        if ("qcom".equals(Build.HARDWARE)) return true;
        String egl = System.getProperty("ro.hardware.egl");
        return egl != null && egl.toLowerCase(Locale.US).contains("adreno");
    }

    public void apply(Context context, LauncherPreferences prefs) {
        long ramBytes = totalRamBytes(context);
        int heapGb = heapGbFor(ramBytes, this);
        int xmsGb = Math.max(1, heapGb / 2);

        StringBuilder jvm = new StringBuilder();
        jvm.append(String.format(Locale.US, "-Xms%dg\n-Xmx%dg\n", xmsGb, heapGb));
        if (this == PERFORMANCE) {
            jvm.append("-XX:+UseG1GC\n-XX:MaxGCPauseMillis=50\n");
        } else if (this == QUALITY) {
            jvm.append("-XX:+UseG1GC\n-XX:+UseStringDedup\n");
        } else {
            jvm.append("-XX:+UseG1GC\n");
        }
        prefs.setJvmArgs(mergeJvmArgs(prefs.getJvmArgs(), jvm.toString().trim()));
        prefs.setEnvVars(mergeEnvVars(prefs.getEnvVars(), "BOX64_LOG=" + box64Log));
        prefs.setRenderScale(renderScale);

        if (this == PERFORMANCE) {
            if (isAdrenoDevice()) {
                prefs.setRenderer(LauncherPreferences.Renderer.ZINK_ZFA);
                prefs.setVulkanDriver(LauncherPreferences.VulkanDriver.FREEDRENO);
            } else {
                prefs.setRenderer(LauncherPreferences.Renderer.GL4ES);
            }
            prefs.setDebug(false);
        } else if (this == QUALITY) {
            prefs.setDebug(false);
        }

        prefs.setPerformanceProfile(name());
        prefs.saveToPreferences();
    }

    private static final String[] MANAGED_JVM_PREFIXES = {
            "-Xmx", "-Xms",
            "-XX:+UseG1GC", "-XX:+UseZGC", "-XX:+UseParallelGC", "-XX:+UseSerialGC",
            "-XX:MaxGCPauseMillis", "-XX:+UseStringDedup"
    };

    public static String mergeJvmArgs(String existing, String managedBlock) {
        StringBuilder out = new StringBuilder();
        if (existing != null) {
            for (String line : existing.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                boolean managed = false;
                for (String prefix : MANAGED_JVM_PREFIXES) {
                    if (trimmed.startsWith(prefix)) {
                        managed = true;
                        break;
                    }
                }
                if (!managed) out.append(trimmed).append("\n");
            }
        }
        out.append(managedBlock.trim());
        return out.toString().trim();
    }

    public static String mergeEnvVars(String existing, String managedLine) {
        StringBuilder out = new StringBuilder();
        if (existing != null) {
            for (String line : existing.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                if (trimmed.startsWith("BOX64_LOG=")) continue;
                out.append(trimmed).append("\n");
            }
        }
        out.append(managedLine.trim());
        return out.toString().trim();
    }

    public static PerformanceProfile fromName(String name) {
        if (name == null) return null;
        for (PerformanceProfile profile : values()) {
            if (profile.name().equals(name)) return profile;
        }
        return null;
    }
}
