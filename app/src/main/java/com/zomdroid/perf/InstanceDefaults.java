package com.zomdroid.perf;

import android.content.Context;

import com.zomdroid.LauncherPreferences;
import com.zomdroid.game.GameInstance;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Per-instance defaults, applied automatically when an instance is created
 * and consulted at launch time. Instance overrides win over the global
 * preferences (including performance profiles), and can be changed later
 * from the instance menu in the launcher.
 */
public final class InstanceDefaults {

    private InstanceDefaults() {
    }

    public static LauncherPreferences.Renderer effectiveRenderer(
            GameInstance gameInstance, LauncherPreferences prefs) {
        if (gameInstance != null && gameInstance.getRendererOverride() != null
                && !gameInstance.getRendererOverride().isEmpty()) {
            try {
                return LauncherPreferences.Renderer.valueOf(gameInstance.getRendererOverride());
            } catch (IllegalArgumentException ignored) {
            }
        }
        return prefs.getRenderer();
    }

    public static LauncherPreferences.VulkanDriver effectiveVulkanDriver(
            GameInstance gameInstance, LauncherPreferences prefs) {
        if (gameInstance != null && gameInstance.getVulkanDriverOverride() != null
                && !gameInstance.getVulkanDriverOverride().isEmpty()) {
            try {
                return LauncherPreferences.VulkanDriver.valueOf(gameInstance.getVulkanDriverOverride());
            } catch (IllegalArgumentException ignored) {
            }
        }
        return prefs.getVulkanDriver();
    }

    public static float effectiveRenderScale(GameInstance gameInstance,
                                             LauncherPreferences prefs) {
        if (gameInstance != null && gameInstance.getRenderScaleOverride() != null) {
            return Math.max(0.25f, Math.min(1.f, gameInstance.getRenderScaleOverride()));
        }
        return prefs.getRenderScale();
    }

    public static LauncherPreferences.AudioAPI effectiveAudioAPI(
            GameInstance gameInstance, LauncherPreferences prefs) {
        if (gameInstance != null && gameInstance.getAudioApiOverride() != null
                && !gameInstance.getAudioApiOverride().isEmpty()) {
            try {
                return LauncherPreferences.AudioAPI.valueOf(gameInstance.getAudioApiOverride());
            } catch (IllegalArgumentException ignored) {
            }
        }
        return prefs.getAudioAPI();
    }

    public static boolean effectiveShowPerfOverlay(GameInstance gameInstance,
                                                   LauncherPreferences prefs) {
        if (gameInstance != null && gameInstance.getPerfOverlayOverride() != null) {
            return gameInstance.getPerfOverlayOverride();
        }
        return prefs.isShowPerfOverlay();
    }

    /**
     * Picks sensible renderer/driver/heap defaults for a freshly created
     * instance based on its build and this device:
     * Build 42 prefers Zink+Freedreno on Adreno (GL4ES elsewhere);
     * Build 41 stays on GL4ES. Heap follows the performance profiles'
     * RAM-based sizing.
     */
    public static void applyDefaults(GameInstance gameInstance, Context context) {
        long ramBytes = PerformanceProfile.totalRamBytes(context);
        if (gameInstance.isBuild42()) {
            if (PerformanceProfile.isAdrenoDevice()) {
                gameInstance.setRendererOverride(LauncherPreferences.Renderer.ZINK_ZFA.name());
                gameInstance.setVulkanDriverOverride(LauncherPreferences.VulkanDriver.FREEDRENO.name());
            } else {
                gameInstance.setRendererOverride(LauncherPreferences.Renderer.GL4ES.name());
            }
            int heapGb = PerformanceProfile.heapGbFor(ramBytes, PerformanceProfile.BALANCED);
            gameInstance.setHeapOverride(heapArgs(heapGb));
        } else {
            gameInstance.setRendererOverride(LauncherPreferences.Renderer.GL4ES.name());
            // Build 41 is light enough for a capped heap; a huge -Xmx from the
            // performance profile can starve GL4ES textures and trigger LMK.
            gameInstance.setHeapOverride(build41HeapArgsForRam(ramBytes));
        }
    }

    private static String heapArgs(int heapGb) {
        return "-Xms" + Math.max(1, heapGb / 2) + "g -Xmx" + heapGb + "g";
    }

    /** Safe heap for Build 41 (leaves memory for GL4ES and the texture packs). */
    public static String build41HeapArgs(Context context) {
        long ramBytes = context == null ? 8L * 1024 * 1024 * 1024
                : PerformanceProfile.totalRamBytes(context);
        return build41HeapArgsForRam(ramBytes);
    }

    public static String build41HeapArgsForRam(long ramBytes) {
        double ramGb = ramBytes / (1024d * 1024d * 1024d);
        String xmx = ramGb <= 4.5 ? "1536m" : "2048m";
        return "-Xms512m -Xmx" + xmx;
    }

    // Mobile-friendly client options (Zomboid/options.ini, camelCase keys).
    // Existing files are only patched for keys they already contain, so an
    // unknown key spelling on a given game build can never break the file.
    private static final String[][] OPTIONS_SEED = {
            {"lightFPS", "10"},
            {"bloodDecals", "30"},
            {"corpseShadows", "false"},
            {"textureCompression", "true"},
    };

    // Build 41 only: keep texture memory low enough for GL4ES on phones. In
    // particular texture2x=false avoids the oversized Overlays2x/texture packs
    // that can end in a black screen and a low-memory kill during startup.
    private static final String[][] OPTIONS_SEED_BUILD41 = {
            {"textureCompression", "true"},
            {"texture2x", "false"},
            {"maxVehicleTextureSize", "1"},
            {"simpleClothingTextures", "2"},
            {"simpleWeaponTextures", "true"},
            {"lightFPS", "10"},
            {"bloodDecals", "30"},
            {"corpseShadows", "false"},
    };

    public static void seedOptionsIni(GameInstance gameInstance) {
        try {
            File dir = new File(gameInstance.getHomePath() + "/Zomboid");
            if (!dir.exists() && !dir.mkdirs()) return;
            File ini = new File(dir, "options.ini");

            boolean build41 = !gameInstance.isBuild42();
            Map<String, String> seed = new LinkedHashMap<>();
            for (String[] entry : (build41 ? OPTIONS_SEED_BUILD41 : OPTIONS_SEED)) {
                seed.put(entry[0], entry[1]);
            }

            StringBuilder out = new StringBuilder();
            if (ini.exists()) {
                for (String line : Files.readAllLines(ini.toPath(), StandardCharsets.UTF_8)) {
                    String key = null;
                    int eq = line.indexOf('=');
                    if (eq > 0) key = line.substring(0, eq).trim();
                    if (key != null && seed.containsKey(key)) {
                        out.append(key).append("=").append(seed.remove(key)).append("\n");
                    } else {
                        out.append(line).append("\n");
                    }
                }
                if (build41) {
                    // Append any missing Build 41 memory settings; the game ignores
                    // unknown keys and defaults absent ones to unsafe values.
                    for (Map.Entry<String, String> e : seed.entrySet()) {
                        out.append(e.getKey()).append("=").append(e.getValue()).append("\n");
                    }
                }
            } else {
                for (Map.Entry<String, String> e : seed.entrySet()) {
                    out.append(e.getKey()).append("=").append(e.getValue()).append("\n");
                }
            }
            File tmp = new File(dir, "options.ini.tmp");
            Files.write(tmp.toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
            if (!tmp.renameTo(ini)) {
                // Fall back to a direct write if rename is not possible.
                Files.write(ini.toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (IOException ignored) {
            // Best effort only: never block game launch over options seeding.
        }
    }
}
