package com.zomdroid.mods;

import android.content.Context;
import com.zomdroid.FileUtils;
import com.zomdroid.NetworkUtils;
import com.zomdroid.R;
import com.zomdroid.TaskProgressListener;
import com.zomdroid.game.GameInstance;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Mod marketplace catalog and installer.
 *
 * <p>The catalog is bundled in assets and can be refreshed from the project
 * repository without an app update. Every catalog entry points at the original
 * author's public download URL; the launcher never hosts mod archives itself.
 * Entries are tagged with the game builds they support and their dependencies,
 * so the same catalog automatically shows the right mods for Build 41 and 42
 * instances and installs missing dependencies in one tap.
 */
public final class Marketplace {
    private static final String CATALOG_ASSET = "marketplace/catalog.json";
    private static final String CATALOG_URL =
            "https://raw.githubusercontent.com/sneaxx001/zomdroid-/master/marketplace/catalog.json";
    private static final int MAX_CATALOG_BYTES = 2 * 1024 * 1024;

    private Marketplace() {
    }

    public static final class ModEntry {
        public String id;
        public String name;
        public String nameAz;
        public String summary;
        public String summaryAz;
        public String author;
        public String license;
        public String source;
        public String url;
        public List<String> builds = new ArrayList<>();
        public List<String> requires = new ArrayList<>();
        public List<String> requires41 = new ArrayList<>();
        public List<String> requires42 = new ArrayList<>();
        public List<String> aliases = new ArrayList<>();

        public String displayName(Context context) {
            if (nameAz != null && !nameAz.trim().isEmpty() && isAzerbaijani(context)) {
                return nameAz.trim();
            }
            return name == null || name.trim().isEmpty() ? id : name.trim();
        }

        public String displaySummary(Context context) {
            if (summaryAz != null && !summaryAz.trim().isEmpty() && isAzerbaijani(context)) {
                return summaryAz.trim();
            }
            return summary == null ? "" : summary.trim();
        }

        public boolean supportsBuild(String build) {
            return builds.contains(build);
        }

        public List<String> requiresFor(String build) {
            LinkedHashSet<String> all = new LinkedHashSet<>(requires);
            if ("42".equals(build)) all.addAll(requires42);
            if ("41".equals(build)) all.addAll(requires41);
            return new ArrayList<>(all);
        }
    }

    private static boolean isAzerbaijani(Context context) {
        Locale locale = context.getResources().getConfiguration().getLocales().isEmpty()
                ? Locale.getDefault()
                : context.getResources().getConfiguration().getLocales().get(0);
        return locale != null && "az".equalsIgnoreCase(locale.getLanguage());
    }

    public static List<ModEntry> loadBundled(Context context) throws IOException {
        try (InputStream in = context.getAssets().open(CATALOG_ASSET)) {
            return parseCatalog(readText(in));
        }
    }

    public static List<ModEntry> fetchRemote() throws IOException {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(CATALOG_URL).openConnection();
            connection.setInstanceFollowRedirects(true);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(15000);
            connection.setRequestProperty("User-Agent", "ZomdroidLauncher/1.13");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + connection.getResponseCode());
            }
            try (InputStream in = connection.getInputStream()) {
                return parseCatalog(readText(in));
            }
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    /**
     * Loads the freshest catalog available: remote first, bundled asset as fallback.
     */
    public static List<ModEntry> loadCatalog(Context context) throws IOException {
        try {
            List<ModEntry> remote = fetchRemote();
            if (!remote.isEmpty()) return remote;
        } catch (Exception ignored) {
        }
        return loadBundled(context);
    }

    private static String readText(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        int total = 0;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > MAX_CATALOG_BYTES) throw new IOException("Catalog is too large");
            out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static List<ModEntry> parseCatalog(String json) throws IOException {
        try {
            JSONObject root = new JSONObject(json);
            JSONArray array = root.optJSONArray("mods");
            if (array == null) throw new IOException("Catalog has no mods list");
            List<ModEntry> mods = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj == null) continue;
                ModEntry entry = new ModEntry();
                entry.id = obj.optString("id", "").trim();
                entry.url = obj.optString("url", "").trim();
                if (entry.id.isEmpty() || entry.url.isEmpty()) continue;
                entry.name = obj.optString("name", entry.id).trim();
                entry.nameAz = obj.optString("name_az", "").trim();
                entry.summary = obj.optString("summary", "").trim();
                entry.summaryAz = obj.optString("summary_az", "").trim();
                entry.author = obj.optString("author", "").trim();
                entry.license = obj.optString("license", "").trim();
                entry.source = obj.optString("source", "").trim();
                entry.builds = readStringList(obj, "builds");
                if (entry.builds.isEmpty()) {
                    entry.builds = new ArrayList<>(Arrays.asList("41", "42"));
                }
                entry.requires = readStringList(obj, "requires");
                entry.requires41 = readStringList(obj, "requires41");
                entry.requires42 = readStringList(obj, "requires42");
                entry.aliases = readStringList(obj, "aliases");
                // Keep only known build numbers so a typo cannot leak into filtering.
                entry.builds.removeIf(b -> !b.equals("41") && !b.equals("42"));
                if (!entry.builds.isEmpty()) mods.add(entry);
            }
            if (mods.isEmpty()) throw new IOException("Catalog is empty");
            return mods;
        } catch (JSONException e) {
            throw new IOException("Invalid catalog JSON", e);
        }
    }

    private static List<String> readStringList(JSONObject obj, String key) {
        List<String> result = new ArrayList<>();
        JSONArray array = obj.optJSONArray(key);
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                String value = array.optString(i, "").trim();
                if (!value.isEmpty()) result.add(value);
            }
            return result;
        }
        String single = obj.optString(key, "").trim();
        if (!single.isEmpty()) {
            for (String part : single.split(",")) {
                String value = part.trim();
                if (!value.isEmpty()) result.add(value);
            }
        }
        return result;
    }

    public static List<ModEntry> filterForInstance(List<ModEntry> catalog, GameInstance instance) {
        String build = buildKey(instance);
        List<ModEntry> filtered = new ArrayList<>();
        for (ModEntry entry : catalog) {
            if (entry.supportsBuild(build)) filtered.add(entry);
        }
        return filtered;
    }

    private static String buildKey(GameInstance instance) {
        return instance.isBuild42() ? "42" : "41";
    }

    private static String normalizeKey(String value) {
        String key = value == null ? "" : value.trim();
        while (key.startsWith("\\")) key = key.substring(1).trim();
        return key.toLowerCase(Locale.ROOT);
    }

    private static List<String> entryKeys(ModEntry entry) {
        List<String> keys = new ArrayList<>();
        keys.add(normalizeKey(entry.id));
        if (entry.aliases != null) {
            for (String alias : entry.aliases) {
                String key = normalizeKey(alias);
                if (!key.isEmpty()) keys.add(key);
            }
        }
        return keys;
    }

    public static boolean isInstalled(ModEntry entry, Set<String> installed) {
        for (String key : entryKeys(entry)) {
            if (installed.contains(key)) return true;
        }
        return false;
    }

    private static ModEntry findEntry(List<ModEntry> catalog, String rawId, String build) {
        String wanted = normalizeKey(rawId);
        if (wanted.isEmpty()) return null;
        for (ModEntry entry : catalog) {
            if (build != null && !entry.supportsBuild(build)) continue;
            for (String key : entryKeys(entry)) {
                if (key.equals(wanted)) return entry;
            }
        }
        return null;
    }

    private static ModEntry findEntryAnyBuild(List<ModEntry> catalog, String rawId) {
        String wanted = normalizeKey(rawId);
        if (wanted.isEmpty()) return null;
        for (ModEntry entry : catalog) {
            for (String key : entryKeys(entry)) {
                if (key.equals(wanted)) return entry;
            }
        }
        return null;
    }

    public static String displayNameForId(List<ModEntry> catalog, String rawId) {
        ModEntry entry = findEntryAnyBuild(catalog, rawId);
        String clean = rawId == null ? "" : rawId.trim();
        while (clean.startsWith("\\")) clean = clean.substring(1).trim();
        return entry == null ? clean : (entry.name == null || entry.name.trim().isEmpty()
                ? entry.id : entry.name.trim());
    }

    /**
     * Installs {@code modId} and every missing dependency for the instance's
     * build. Dependencies are downloaded first; a module whose dependency is not
     * available in the catalog fails loudly instead of installing a broken mod.
     *
     * @return display names of the mods installed by this call
     */
    public static List<String> install(Context context, GameInstance instance, String modId,
                                       TaskProgressListener listener,
                                       FileUtils.CancelCheck cancelCheck) throws IOException {
        Context app = context.getApplicationContext();
        List<ModEntry> catalog = loadCatalog(app);
        String build = buildKey(instance);
        ModEntry target = findEntry(catalog, modId, build);
        if (target == null) {
            ModEntry other = findEntryAnyBuild(catalog, modId);
            if (other != null) {
                throw new IOException(app.getString(R.string.marketplace_unsupported_build,
                        other.displayName(app), build));
            }
            throw new IOException(app.getString(R.string.marketplace_mod_not_found));
        }

        InstallState state = new InstallState();
        state.installed.addAll(installedModIds(instance));
        installRecursive(app, instance, build, target, catalog, state, listener, cancelCheck);
        return new ArrayList<>(state.installedNames);
    }

    private static final class InstallState {
        final Set<String> installed = new LinkedHashSet<>();
        final Set<String> attempted = new LinkedHashSet<>();
        final Set<String> installedNames = new LinkedHashSet<>();
    }

    private static void installRecursive(Context app, GameInstance instance, String build,
                                         ModEntry entry, List<ModEntry> catalog,
                                         InstallState state, TaskProgressListener listener,
                                         FileUtils.CancelCheck cancelCheck) throws IOException {
        String entryKey = normalizeKey(entry.id);
        if (state.attempted.contains(entryKey)) return;
        state.attempted.add(entryKey);

        // Resolve catalog dependencies first, depth-first, so prerequisites are
        // always on disk before the mod that needs them.
        for (String depRaw : entry.requiresFor(build)) {
            String depKey = normalizeKey(depRaw);
            if (depKey.isEmpty() || state.installed.contains(depKey)) continue;
            ModEntry dep = findEntry(catalog, depRaw, build);
            if (dep == null) {
                throw new IOException(app.getString(R.string.marketplace_missing_dependency,
                        cleanDependencyName(depRaw), build));
            }
            installRecursive(app, instance, build, dep, catalog, state, listener, cancelCheck);
        }

        if (isInstalled(entry, state.installed)) return;

        if (listener != null) {
            listener.onProgressUpdate(app.getString(R.string.marketplace_downloading_mod,
                    entry.displayName(app)), -1, 0);
        }
        ensureDownloadAllowed(app);

        File downloads = new File(instance.getHomePath(), "downloads");
        if (!downloads.exists() && !downloads.mkdirs()) {
            throw new IOException("Failed to create " + downloads);
        }
        String safeId = entry.id.replaceAll("[^A-Za-z0-9_.-]", "_");
        File zipFile = new File(downloads, "marketplace-" + safeId + ".zip");
        checkFreeSpace(app, entry.url, zipFile);

        boolean importedOk = false;
        try {
            try {
                FileUtils.downloadToFile(entry.url, zipFile, listener, cancelCheck);
            } catch (IOException e) {
                if (FileUtils.CANCEL_MARKER.equals(e.getMessage())) throw e;
                throw new IOException(app.getString(R.string.marketplace_download_failed,
                        entry.displayName(app), e.getMessage()), e);
            }
            if (listener != null) {
                listener.onProgressUpdate(app.getString(R.string.marketplace_installing_mod,
                        entry.displayName(app)), -1, 0);
            }
            List<ModPack.ImportedMod> imported;
            try (InputStream in = new FileInputStream(zipFile)) {
                imported = ModPack.importModZip(instance, in, listener);
            }
            importedOk = true;

            for (ModPack.ImportedMod installed : imported) {
                String installedKey = normalizeKey(installed.id);
                state.installed.add(installedKey);
                state.installedNames.add(installedKey.equals(entryKey)
                        ? entry.displayName(app)
                        : displayNameForId(catalog, installed.id));

                // Also honor dependencies declared in the downloaded mod.info.
                // This covers catalog entries that forgot to list a requirement.
                for (String reqRaw : installed.requires) {
                    String reqKey = normalizeKey(reqRaw);
                    if (reqKey.isEmpty() || state.installed.contains(reqKey)) continue;
                    ModEntry dep = findEntry(catalog, reqRaw, build);
                    if (dep == null) {
                        throw new IOException(app.getString(R.string.marketplace_missing_dependency,
                                cleanDependencyName(reqRaw), build));
                    }
                    installRecursive(app, instance, build, dep, catalog, state,
                            listener, cancelCheck);
                }
            }
        } finally {
            if (importedOk || zipFile.isFile()) {
                //noinspection ResultOfMethodCallIgnored
                zipFile.delete();
            }
        }
    }

    private static String cleanDependencyName(String raw) {
        String name = raw == null ? "" : raw.trim();
        while (name.startsWith("\\")) name = name.substring(1).trim();
        if (name.endsWith(",")) name = name.substring(0, name.length() - 1).trim();
        return name;
    }

    private static void ensureDownloadAllowed(Context app) throws IOException {
        if (NetworkUtils.isWifiOnlyEnabled() && !NetworkUtils.isUnmetered(app)) {
            throw new IOException(app.getString(R.string.wifi_only_blocked));
        }
    }

    private static void checkFreeSpace(Context app, String url, File destFile) throws IOException {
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
            throw new IOException(app.getString(R.string.error_not_enough_space,
                    remaining >> 20, free >> 20));
        }
    }

    /**
     * Reads the mod IDs currently present in the instance's mods folder
     * (including disabled ".disabled" folders and versioned Build 42 mods).
     */
    public static Set<String> installedModIds(GameInstance instance) {
        Set<String> ids = new LinkedHashSet<>();
        File modsDir = new File(instance.getModsPath());
        File[] dirs = modsDir.listFiles(File::isDirectory);
        if (dirs == null) return ids;
        for (File dir : dirs) {
            String folderName = dir.getName();
            if (folderName.startsWith(".")) continue;
            String baseFolder = folderName.endsWith(".disabled")
                    ? folderName.substring(0, folderName.length() - ".disabled".length())
                    : folderName;
            ids.add(normalizeKey(baseFolder));
            try (Stream<Path> walk = Files.walk(dir.toPath(), 2)) {
                walk.filter(p -> p.getFileName() != null
                                && p.getFileName().toString().equalsIgnoreCase("mod.info"))
                        .forEach(p -> {
                            String id = ModPack.readModInfoValue(p.toFile(), "id");
                            if (id != null && !id.trim().isEmpty()) {
                                ids.add(normalizeKey(id));
                            }
                        });
            } catch (IOException ignored) {
            }
        }
        return ids;
    }
}
