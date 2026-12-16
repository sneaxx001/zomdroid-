package com.zomdroid.mods;

import com.zomdroid.C;
import com.zomdroid.FileUtils;
import com.zomdroid.TaskProgressListener;
import com.zomdroid.game.GameInstance;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Installs the bundled Java mods for a game instance.
 *
 * <p>ZombieBuddy follows the official Linux installation method
 * (https://github.com/zed-0xff/ZombieBuddy/doc/Installation.md): the jar is
 * copied into the game directory and loaded with
 * {@code -javaagent:ZombieBuddy.jar}. The Windows-only {@code zbNative.dll}
 * loader is not used on Android.
 *
 * <p>ZBBetterFPS is assembled from the author's GitHub repository
 * (https://github.com/zed-0xff/ZBBetterFPS) into a standard Workshop-style
 * mod folder under {@code Zomboid/mods/ZBBetterFPS}. Because ZombieBuddy
 * asks for approval before loading an unknown jar (native dialog), the
 * launcher pre-seeds {@code ~/.zombie_buddy/mod_approvals.json} with the
 * SHA-256 hashes of the jars it installed.
 *
 * <p>Project Viewpoint has no public jar download, so it is installed by
 * importing its Workshop .zip ({@link #importModZip}).
 */
public final class ModPack {
    public static final int MOD_ZOMBIE_BUDDY = 1;
    public static final int MOD_BETTER_FPS = 2;
    public static final int MOD_VIEWPOINT = 4;

    public static final String NO_MOD_INFO_MARKER = "NO_MOD_INFO";
    public static final String MODS_REQUIRE_B42_MARKER = "MODS_REQUIRE_B42";

    private static final String ZOMBIE_BUDDY_JAR_URL =
            "https://github.com/zed-0xff/ZombieBuddy/releases/download/v2.3.4/ZombieBuddy.jar";
    private static final String ZB_BETTER_FPS_RAW =
            "https://raw.githubusercontent.com/zed-0xff/ZBBetterFPS/master/";

    private ModPack() {
    }

    public static boolean isZombieBuddyInstalled(GameInstance gameInstance) {
        return gameInstance.hasZombieBuddy();
    }

    /**
     * Installs the mods selected by {@code modsMask} ({@code MOD_*} bits).
     * The Viewpoint bit is intentionally ignored here: Viewpoint is added
     * with {@link #importModZip} from its Workshop archive.
     */
    public static void install(GameInstance gameInstance, int modsMask,
                               TaskProgressListener listener) throws IOException {
        if (modsMask == 0) return;
        // ZombieBuddy (current releases target the Java 25 / Build 42
        // runtime) and ZBBetterFPS do not work on Build 41: loading the
        // agent there fails during mod loading. Refuse instead of
        // silently installing a broken mod stack.
        if (!gameInstance.isBuild42()
                && (modsMask & (MOD_ZOMBIE_BUDDY | MOD_BETTER_FPS)) != 0) {
            throw new IOException(MODS_REQUIRE_B42_MARKER);
        }
        // ZBBetterFPS cannot work without the ZombieBuddy agent.
        if ((modsMask & MOD_BETTER_FPS) != 0) modsMask |= MOD_ZOMBIE_BUDDY;

        if ((modsMask & MOD_ZOMBIE_BUDDY) != 0) {
            installZombieBuddy(gameInstance, listener);
        }
        if ((modsMask & MOD_BETTER_FPS) != 0) {
            installZbBetterFps(gameInstance, listener);
        }
    }

    private static void installZombieBuddy(GameInstance gameInstance,
                                           TaskProgressListener listener) throws IOException {
        if (listener != null) listener.onProgressUpdate("ZombieBuddy.jar", -1, 0);
        File dest = new File(gameInstance.getZombieBuddyJarPath());
        FileUtils.downloadToFile(ZOMBIE_BUDDY_JAR_URL, dest, listener);
    }

    private static void installZbBetterFps(GameInstance gameInstance,
                                           TaskProgressListener listener) throws IOException {
        boolean isB42 = gameInstance.isBuild42();
        String versionDir = isB42 ? "42.20" : "41";
        String clientLuaName = isB42 ? "ZBBetterFPS_B42.lua" : "ZBBetterFPS_B41.lua";
        String clientLua = (isB42 ? "common" : "41") + "/media/lua/client/" + clientLuaName;

        File modRoot = new File(gameInstance.getModsPath(), "ZBBetterFPS");
        String[][] files = {
                {versionDir + "/media/java/client/ZBBetterFPS.jar", "media/java/client/ZBBetterFPS.jar", "1"},
                {versionDir + "/media/java/client/ZBBetterFPS.jar.zbs", "media/java/client/ZBBetterFPS.jar.zbs", "0"},
                {versionDir + "/media/java/client/ZBBetterFPS-2x.jar", "media/java/client/ZBBetterFPS-2x.jar", "0"},
                {versionDir + "/media/java/client/ZBBetterFPS-2x.jar.zbs", "media/java/client/ZBBetterFPS-2x.jar.zbs", "0"},
                {"common/media/lua/shared/ZBBetterFPS_common.lua", "media/lua/shared/ZBBetterFPS_common.lua", "1"},
                {clientLua, "media/lua/client/" + clientLuaName, "1"},
                {"common/media/lua/shared/Translate/EN/UI.json", "media/lua/shared/Translate/EN/UI.json", "0"},
                {"common/media/lua/shared/Translate/EN/UI_EN.txt", "media/lua/shared/Translate/EN/UI_EN.txt", "0"},
                {"common/icon_64.png", "icon_64.png", "0"},
                {"common/icon_256.png", "icon_256.png", "0"},
        };

        if (listener != null) listener.onProgressUpdate("ZBBetterFPS", -1, 0);
        List<File> downloadedJars = new ArrayList<>();
        for (String[] file : files) {
            File dest = new File(modRoot, file[1].replace('/', File.separatorChar));
            boolean required = "1".equals(file[2]);
            try {
                FileUtils.downloadToFile(ZB_BETTER_FPS_RAW + file[0], dest, listener);
                if (dest.getName().endsWith(".jar")) downloadedJars.add(dest);
            } catch (IOException e) {
                if (required) throw e;
                // Optional file (e.g. the -2x jar does not exist for 42.20): skip.
            }
        }

        String modInfo = fetchText(ZB_BETTER_FPS_RAW + versionDir + "/mod.info");
        if (modInfo == null) modInfo = fetchText(ZB_BETTER_FPS_RAW + "common/mod.info");
        if (modInfo == null) throw new IOException("ZBBetterFPS mod.info download failed");

        boolean prefer2x = new File(modRoot, "media/java/client/ZBBetterFPS-2x.jar").exists();
        String jarEntry = prefer2x
                ? "media/java/client/ZBBetterFPS-2x.jar"
                : "media/java/client/ZBBetterFPS.jar";
        String rewritten = rewriteModInfo(modInfo, jarEntry);
        Files.write(new File(modRoot, "mod.info").toPath(),
                rewritten.getBytes(StandardCharsets.UTF_8));

        seedApprovals(gameInstance.getHomePath(), "ZBBetterFPS", downloadedJars);
    }

    /**
     * Points the first {@code javaJarFile=} entry at the jar that was
     * actually downloaded and drops the {@code ZBVersion*} variant lines
     * (they select between jars for different ZombieBuddy versions; the
     * launcher pins a single jar per instance instead).
     */
    private static String rewriteModInfo(String modInfo, String jarEntry) {
        StringBuilder out = new StringBuilder();
        boolean jarWritten = false;
        for (String line : modInfo.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("ZBVersion")) continue;
            if (trimmed.startsWith("javaJarFile")) {
                if (!jarWritten) {
                    out.append("javaJarFile=").append(jarEntry).append("\n");
                    jarWritten = true;
                }
                continue;
            }
            out.append(line).append("\n");
        }
        if (!jarWritten) out.append("javaJarFile=").append(jarEntry).append("\n");
        return out.toString();
    }

    public static void seedApprovals(String userHome, String modId, List<File> jars)
            throws IOException {
        if (jars.isEmpty()) return;
        File dir = new File(userHome, ".zombie_buddy");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Failed to create directory " + dir);
        }
        File approvalsFile = new File(dir, "mod_approvals.json");
        JSONObject root = new JSONObject();
        if (approvalsFile.exists()) {
            try {
                root = new JSONObject(new String(Files.readAllBytes(approvalsFile.toPath()),
                        StandardCharsets.UTF_8));
            } catch (Exception ignored) {
                root = new JSONObject();
            }
        }
        JSONObject mods = root.optJSONObject("mods");
        if (mods == null) mods = new JSONObject();
        JSONObject perMod = mods.optJSONObject(modId);
        if (perMod == null) perMod = new JSONObject();
        try {
            for (File jar : jars) {
                perMod.put(FileUtils.sha256Hex(jar), true);
            }
            mods.put(modId, perMod);
            root.put("mods", mods);
            Files.write(approvalsFile.toPath(), root.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    /**
     * A mod folder that was just installed from an archive.
     */
    public static final class ImportedMod {
        public final String id;
        public final File directory;
        public final List<String> requires;

        ImportedMod(String id, File directory, List<String> requires) {
            this.id = id;
            this.directory = directory;
            this.requires = requires;
        }
    }

    /**
     * Imports a Workshop-style or GitHub mod .zip into {@code Zomboid/mods}.
     * Recognizes archives that contain {@code mod.info} at the root, inside a
     * single top-level folder, in the {@code Contents/mods/<Name>/} layout
     * (including Build 42 version subfolders such as {@code 42/}, {@code 42.20.1/}
     * and {@code common/}), and in the Workshop {@code mods/<ModId>/} layout.
     * Whole mod folders are copied so versioned folders stay intact. Java jars
     * found in the imported mod are pre-approved in {@code mod_approvals.json}.
     *
     * @return the imported mods with their IDs and active-build dependencies
     */
    public static List<ImportedMod> importModZip(GameInstance gameInstance, InputStream zipIn,
                                                 TaskProgressListener listener) throws IOException {
        File staging = new File(gameInstance.getModsPath(), ".import_tmp");
        deleteTree(staging);
        if (!staging.mkdirs()) throw new IOException("Failed to create " + staging);
        List<ImportedMod> imported = new ArrayList<>();
        try {
            FileUtils.extractZipToDisk(zipIn, staging.getAbsolutePath(), listener, -1);

            List<File> modRoots = findModRoots(staging);
            if (modRoots.isEmpty()) {
                throw new IOException(NO_MOD_INFO_MARKER);
            }

            File modsDir = new File(gameInstance.getModsPath());
            if (!modsDir.exists() && !modsDir.mkdirs()) {
                throw new IOException("Failed to create " + modsDir);
            }
            for (File modRoot : modRoots) {
                String modId = resolveModId(gameInstance, modRoot);
                if (modId == null || modId.trim().isEmpty()) modId = modRoot.getName();
                modId = modId.trim().replaceAll("[^A-Za-z0-9_.-]", "_");
                if (modId.isEmpty() || modId.equals(".") || modId.equals("..")) {
                    modId = "mod_" + System.nanoTime();
                }
                File dest = new File(modsDir, modId);
                deleteTree(dest);
                copyTree(modRoot.toPath(), dest.toPath());

                List<File> jars = new ArrayList<>();
                try (Stream<java.nio.file.Path> walk = Files.walk(dest.toPath(), 5)) {
                    walk.filter(p -> p.getFileName() != null
                                    && p.getFileName().toString().equalsIgnoreCase("mod.info"))
                            .forEach(p -> {
                                File info = p.toFile();
                                for (String jarEntry : parseMultiModInfoValues(info, "javaJarFile")) {
                                    if (jarEntry == null || jarEntry.trim().isEmpty()) continue;
                                    String rel = jarEntry.trim().replace('\\', '/');
                                    File jar = new File(info.getParentFile(), rel);
                                    if (!jar.isFile()) jar = new File(dest, rel);
                                    if (jar.isFile() && !jars.contains(jar)) jars.add(jar);
                                }
                            });
                }
                seedApprovals(gameInstance.getHomePath(), modId, jars);
                imported.add(new ImportedMod(modId, dest, collectRequires(gameInstance, dest)));
            }
            return imported;
        } finally {
            deleteTree(staging);
        }
    }

    private static List<File> findModRoots(File staging) throws IOException {
        java.nio.file.Path stagingPath = staging.toPath();

        // Standard "Contents/mods/<ModName>" (also lowercase "contents/mods")
        // and root "mods/<ModName>" layouts. Pick the shallowest mods container
        // so add-on folders nested under a repository's addons/ folder are not
        // installed together with the main mod.
        List<File> containers = new ArrayList<>();
        try (Stream<java.nio.file.Path> walk = Files.walk(stagingPath, 9)) {
            walk.filter(Files::isDirectory)
                    .filter(p -> p.getFileName() != null
                            && p.getFileName().toString().equalsIgnoreCase("mods"))
                    .forEach(p -> containers.add(p.toFile()));
        }
        int bestDepth = Integer.MAX_VALUE;
        List<File> bestContainers = new ArrayList<>();
        for (File container : containers) {
            File[] children = container.listFiles(File::isDirectory);
            boolean hasMod = containsModInfoTop(container);
            if (children != null && !hasMod) {
                for (File child : children) {
                    if (containsModInfoTop(child) || hasAnyVersionModInfo(child)) {
                        hasMod = true;
                        break;
                    }
                }
            }
            if (!hasMod) continue;
            int depth = stagingPath.relativize(container.toPath()).getNameCount();
            if (depth < bestDepth) {
                bestDepth = depth;
                bestContainers.clear();
                bestContainers.add(container);
            } else if (depth == bestDepth) {
                bestContainers.add(container);
            }
        }
        if (!bestContainers.isEmpty()) {
            List<File> roots = new ArrayList<>();
            for (File container : bestContainers) {
                if (containsModInfoTop(container)) roots.add(container);
                File[] children = container.listFiles(File::isDirectory);
                if (children == null) continue;
                Arrays.sort(children, Comparator.comparing(File::getName,
                        String.CASE_INSENSITIVE_ORDER));
                for (File child : children) {
                    if (containsModInfoTop(child) || hasAnyVersionModInfo(child)) {
                        roots.add(child);
                    }
                }
            }
            if (!roots.isEmpty()) return roots;
        }

        // mod.info directly at the archive root.
        if (containsModInfoTop(staging)) {
            return Collections.singletonList(staging);
        }

        // Single GitHub wrapper folder, e.g. Repo-main/mod.info or Repo-main/42/mod.info.
        File[] topDirs = staging.listFiles(File::isDirectory);
        if (topDirs != null && topDirs.length == 1) {
            File top = topDirs[0];
            if (containsModInfoTop(top) || hasAnyVersionModInfo(top)) {
                return Collections.singletonList(top);
            }
        }

        // Fallback: directories that contain mod.info or a versioned mod.info.
        List<File> candidates = new ArrayList<>();
        try (Stream<java.nio.file.Path> walk = Files.walk(stagingPath, 6)) {
            walk.filter(Files::isDirectory).forEach(p -> {
                File dir = p.toFile();
                if (containsModInfoTop(dir) || hasAnyVersionModInfo(dir)) {
                    candidates.add(dir);
                }
            });
        }
        candidates.sort(Comparator.comparingInt(f ->
                stagingPath.relativize(f.toPath()).getNameCount()));
        List<File> roots = new ArrayList<>();
        for (File candidate : candidates) {
            boolean nested = false;
            for (File root : roots) {
                if (candidate.getAbsolutePath().startsWith(root.getAbsolutePath() + File.separator)) {
                    nested = true;
                    break;
                }
            }
            if (!nested) roots.add(candidate);
        }
        return roots;
    }

    private static boolean containsModInfoTop(File dir) {
        return findDirectModInfo(dir) != null;
    }

    private static File findDirectModInfo(File dir) {
        if (dir == null) return null;
        File direct = new File(dir, "mod.info");
        if (direct.isFile()) return direct;
        File[] files = dir.listFiles();
        if (files == null) return null;
        for (File file : files) {
            if (file.isFile() && file.getName().equalsIgnoreCase("mod.info")) return file;
        }
        return null;
    }

    private static boolean isVersionDirName(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.equals("common") || lower.equals("41") || lower.startsWith("41.")
                || lower.equals("42") || lower.startsWith("42.");
    }

    private static boolean hasAnyVersionModInfo(File root) {
        File[] children = root.listFiles(File::isDirectory);
        if (children == null) return false;
        for (File child : children) {
            if (isVersionDirName(child.getName()) && findDirectModInfo(child) != null) {
                return true;
            }
        }
        return false;
    }

    /** Returns all mod.info files for the active build's version folders. */
    private static List<File> activeModInfos(GameInstance gameInstance, File root) {
        List<File> infos = new ArrayList<>();
        boolean build42 = gameInstance.isBuild42();
        File[] children = root.listFiles(File::isDirectory);
        if (children != null) {
            Arrays.sort(children, Comparator.comparing(File::getName,
                    String.CASE_INSENSITIVE_ORDER));
            for (File child : children) {
                String lower = child.getName().toLowerCase(Locale.ROOT);
                boolean active = build42
                        ? (lower.equals("42") || lower.startsWith("42.") || lower.equals("common"))
                        : (lower.equals("41") || lower.startsWith("41."));
                if (!active) continue;
                File info = findDirectModInfo(child);
                if (info != null) infos.add(info);
            }
        }
        if (infos.isEmpty()) {
            File direct = findDirectModInfo(root);
            if (direct != null) infos.add(direct);
        }
        return infos;
    }

    private static String resolveModId(GameInstance gameInstance, File root) {
        // Build 42 version folders sometimes carry a slightly different id than
        // the legacy root mod.info (e.g. "NamedLiterature" vs "Named Literature"),
        // so prefer the active build's mod.info.
        for (File info : activeModInfos(gameInstance, root)) {
            String id = parseModInfoValue(info, "id");
            if (id != null && !id.trim().isEmpty()) return id.trim();
        }
        return null;
    }

    private static List<String> collectRequires(GameInstance gameInstance, File root) {
        java.util.LinkedHashSet<String> requires = new java.util.LinkedHashSet<>();
        for (File info : activeModInfos(gameInstance, root)) {
            for (String requireValue : parseMultiModInfoValues(info, "require")) {
                for (String part : requireValue.split(",")) {
                    String dep = part.trim();
                    while (dep.startsWith("\\")) dep = dep.substring(1).trim();
                    if (!dep.isEmpty()) requires.add(dep);
                }
            }
        }
        return new ArrayList<>(requires);
    }

    private static String fetchText(String urlStr) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(urlStr).openConnection();
            connection.setInstanceFollowRedirects(true);
            connection.setConnectTimeout(30000);
            connection.setReadTimeout(60000);
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) sb.append(line).append("\n");
            }
            return sb.toString();
        } catch (IOException e) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String parseModInfoValue(File modInfo, String key) {
        List<String> values = parseMultiModInfoValues(modInfo, key);
        return values.isEmpty() ? null : values.get(0);
    }

    /** Public reader for mod info fields (id, name, require, workshopid, ...). */
    public static String readModInfoValue(File modInfo, String key) {
        return parseModInfoValue(modInfo, key);
    }

    /** Public reader for repeated keys such as {@code require}. */
    public static List<String> readModInfoValues(File modInfo, String key) {
        return parseMultiModInfoValues(modInfo, key);
    }

    private static List<String> parseMultiModInfoValues(File modInfo, String key) {
        List<String> values = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                Files.newInputStream(modInfo.toPath()), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if (k.equals(key) || (k.startsWith(key) && k.substring(key.length()).matches("\\d+"))) {
                    values.add(v);
                }
            }
        } catch (IOException ignored) {
        }
        return values;
    }

    private static void copyTree(java.nio.file.Path source, java.nio.file.Path dest)
            throws IOException {
        try (Stream<java.nio.file.Path> walk = Files.walk(source)) {
            for (java.nio.file.Path p : (Iterable<java.nio.file.Path>) walk::iterator) {
                java.nio.file.Path target = dest.resolve(source.relativize(p));
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        try (Stream<java.nio.file.Path> walk = Files.walk(file.toPath())) {
            walk.sorted((a, b) -> b.compareTo(a))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException ignored) {
        }
    }

    public static final String ZOMBIE_BUDDY_JAR_NAME = C.deps.ZOMBIE_BUDDY_JAR_FILENAME;
}
