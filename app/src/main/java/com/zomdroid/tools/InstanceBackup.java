package com.zomdroid.tools;

import com.zomdroid.FileUtils;
import com.zomdroid.TaskProgressListener;
import com.zomdroid.game.GameInstance;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Per-instance save/world backup, restore, full instance export/import and the
 * automatic pre-launch save backup. Everything lives inside the instance home so
 * deleting an instance also removes its backups.
 */
public final class InstanceBackup {
    public static final String NO_SAVES_MARKER = "NO_SAVES_TO_BACKUP";
    public static final String NOT_A_BACKUP_MARKER = "NOT_A_ZOMDROID_BACKUP";
    private static final int AUTO_BACKUP_KEEP = 5;
    private static final long PROGRESS_STEP_BYTES = 256 * 1024;

    private InstanceBackup() {
    }

    public static File zombieDir(GameInstance instance) {
        return new File(instance.getHomePath(), "Zomboid");
    }

    public static File savesDir(GameInstance instance) {
        return new File(zombieDir(instance), "Saves");
    }

    public static File backupsDir(GameInstance instance) {
        return new File(instance.getHomePath(), "backups");
    }

    public static File optionsIni(GameInstance instance) {
        return new File(zombieDir(instance), "options.ini");
    }

    public static File modsDir(GameInstance instance) {
        return new File(instance.getModsPath());
    }

    public static File approvalsFile(GameInstance instance) {
        return new File(instance.getHomePath(), ".zombie_buddy/mod_approvals.json");
    }

    /** Zips only the saves/worlds. The archive always keeps a top-level {@code Saves/} folder. */
    public static void backupSaves(GameInstance instance, File outZip,
                                   TaskProgressListener listener) throws IOException {
        File saves = savesDir(instance);
        if (!hasAnyFile(saves)) throw new IOException(NO_SAVES_MARKER);
        List<Source> sources = new ArrayList<>();
        sources.add(new Source(saves, "Saves"));
        writeZip(outZip, sources, null, listener);
    }

    /** Zips saves, options.ini, mods, approvals and instance settings (never the game files). */
    public static void exportInstance(GameInstance instance, File outZip,
                                      TaskProgressListener listener) throws IOException {
        List<Source> sources = new ArrayList<>();
        if (hasAnyFile(savesDir(instance))) {
            sources.add(new Source(savesDir(instance), "Saves"));
        }
        if (optionsIni(instance).isFile()) {
            sources.add(new Source(optionsIni(instance), "options.ini"));
        }
        if (hasAnyFile(modsDir(instance))) {
            sources.add(new Source(modsDir(instance), "mods"));
        }
        if (approvalsFile(instance).isFile()) {
            sources.add(new Source(approvalsFile(instance), "mod_approvals.json"));
        }
        if (sources.isEmpty()) throw new IOException(NO_SAVES_MARKER);
        writeZip(outZip, sources, buildMetadata(instance), listener);
    }

    /** Extracts a saves backup and replaces the instance's {@code Saves} folder. */
    public static void restoreSaves(GameInstance instance, InputStream in,
                                    TaskProgressListener listener) throws IOException {
        File tmp = new File(instance.getHomePath(), ".restore_tmp");
        FileUtils.deleteDirectory(tmp);
        if (!tmp.mkdirs()) throw new IOException("Failed to create " + tmp);
        try {
            FileUtils.extractZipToDisk(in, tmp.getAbsolutePath(), listener, -1);
            File source = new File(tmp, "Saves");
            if (!source.isDirectory()) {
                if (hasAnyFile(tmp) && !new File(tmp, "instance.json").exists()) {
                    source = tmp;
                } else {
                    throw new IOException(NO_SAVES_MARKER);
                }
            }
            installSaves(instance, source);
        } finally {
            FileUtils.deleteDirectory(tmp);
        }
    }

    /**
     * Imports a full instance export (or a saves-only backup) into an existing instance.
     * Individual parts are optional so older/partial backups still restore what they have.
     */
    public static void importInstance(GameInstance instance, InputStream in,
                                      TaskProgressListener listener) throws IOException {
        File tmp = new File(instance.getHomePath(), ".restore_tmp");
        FileUtils.deleteDirectory(tmp);
        if (!tmp.mkdirs()) throw new IOException("Failed to create " + tmp);
        try {
            FileUtils.extractZipToDisk(in, tmp.getAbsolutePath(), listener, -1);
            File extractedSaves = new File(tmp, "Saves");
            File extractedOptions = new File(tmp, "options.ini");
            File extractedMods = new File(tmp, "mods");
            File extractedApprovals = new File(tmp, "mod_approvals.json");
            File metadata = new File(tmp, "instance.json");
            boolean recognized = extractedSaves.isDirectory() || extractedOptions.isFile()
                    || extractedMods.isDirectory() || metadata.isFile();
            if (!recognized) {
                if (hasAnyFile(tmp)) {
                    // Raw Saves folder exported by another tool.
                    installSaves(instance, tmp);
                    return;
                }
                throw new IOException(NOT_A_BACKUP_MARKER);
            }
            if (extractedSaves.isDirectory() && hasAnyFile(extractedSaves)) {
                installSaves(instance, extractedSaves);
            }
            if (extractedOptions.isFile()) {
                File zombie = zombieDir(instance);
                if (!zombie.isDirectory() && !zombie.mkdirs()) {
                    throw new IOException("Failed to create " + zombie);
                }
                copyFile(extractedOptions, optionsIni(instance));
            }
            if (extractedMods.isDirectory()) {
                File mods = modsDir(instance);
                if (!mods.isDirectory() && !mods.mkdirs()) {
                    throw new IOException("Failed to create " + mods);
                }
                copyTree(extractedMods.toPath(), mods.toPath());
            }
            if (extractedApprovals.isFile()) {
                File dest = approvalsFile(instance);
                if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
                copyFile(extractedApprovals, dest);
            }
            if (metadata.isFile()) {
                applyMetadata(instance, metadata);
            }
        } finally {
            FileUtils.deleteDirectory(tmp);
        }
    }

    /** Creates a timestamped automatic backup and keeps only the newest {@value #AUTO_BACKUP_KEEP}. */
    public static File autoBackup(GameInstance instance) throws IOException {
        if (instance == null || !instance.isAutoBackupEnabled()) return null;
        if (!hasAnyFile(savesDir(instance))) return null;
        File dir = backupsDir(instance);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Failed to create " + dir);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        File finalZip = new File(dir, "auto-" + stamp + ".zip");
        File tmpZip = new File(dir, "auto-" + stamp + ".zip.tmp");
        try {
            backupSaves(instance, tmpZip, null);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmpZip.delete();
            throw e;
        }
        if (finalZip.exists()) //noinspection ResultOfMethodCallIgnored
            finalZip.delete();
        if (!tmpZip.renameTo(finalZip)) {
            //noinspection ResultOfMethodCallIgnored
            tmpZip.delete();
            throw new IOException("Failed to move backup into " + finalZip);
        }
        File[] autos = dir.listFiles((d, name) -> name.startsWith("auto-") && name.endsWith(".zip"));
        if (autos != null && autos.length > AUTO_BACKUP_KEEP) {
            Arrays.sort(autos, Comparator.comparing(File::getName));
            for (int i = 0; i < autos.length - AUTO_BACKUP_KEEP; i++) {
                //noinspection ResultOfMethodCallIgnored
                autos[i].delete();
            }
        }
        return finalZip;
    }

    private static void installSaves(GameInstance instance, File source) throws IOException {
        File zombie = zombieDir(instance);
        if (!zombie.isDirectory() && !zombie.mkdirs()) {
            throw new IOException("Failed to create " + zombie);
        }
        File saves = savesDir(instance);
        if (saves.exists()) {
            File previous = new File(zombie, "Saves.before-restore");
            FileUtils.deleteDirectory(previous);
            if (!saves.renameTo(previous)) {
                throw new IOException("Failed to move existing saves aside");
            }
        }
        try {
            copyTree(source.toPath(), saves.toPath());
        } catch (IOException e) {
            // Put the previous saves back instead of leaving the instance save-less.
            FileUtils.deleteDirectory(saves);
            File previous = new File(zombie, "Saves.before-restore");
            if (previous.exists()) //noinspection ResultOfMethodCallIgnored
                previous.renameTo(saves);
            throw e;
        }
    }

    private static JSONObject buildMetadata(GameInstance instance) throws IOException {
        try {
            JSONObject o = new JSONObject();
            o.put("format", 1);
            o.put("name", instance.getName());
            o.put("buildVersion", instance.getBuildVersion() == null ? "" : instance.getBuildVersion());
            o.put("presetName", instance.getPresetName() == null ? "" : instance.getPresetName());
            if (instance.getRendererOverride() != null)
                o.put("rendererOverride", instance.getRendererOverride());
            if (instance.getVulkanDriverOverride() != null)
                o.put("vulkanDriverOverride", instance.getVulkanDriverOverride());
            if (instance.getHeapOverride() != null)
                o.put("heapOverride", instance.getHeapOverride());
            if (instance.getRenderScaleOverride() != null)
                o.put("renderScaleOverride", instance.getRenderScaleOverride());
            if (instance.getAudioApiOverride() != null)
                o.put("audioApiOverride", instance.getAudioApiOverride());
            if (instance.getPerfOverlayOverride() != null)
                o.put("perfOverlayOverride", instance.getPerfOverlayOverride());
            o.put("autoBackupEnabled", instance.isAutoBackupEnabled());
            return o;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    private static void applyMetadata(GameInstance instance, File metadata) throws IOException {
        try {
            JSONObject o = new JSONObject(readText(metadata));
            if (o.has("rendererOverride")) {
                String v = o.optString("rendererOverride", "");
                try {
                    com.zomdroid.LauncherPreferences.Renderer.valueOf(v);
                    instance.setRendererOverride(v);
                } catch (IllegalArgumentException ignored) {
                }
            }
            if (o.has("vulkanDriverOverride")) {
                String v = o.optString("vulkanDriverOverride", "");
                try {
                    com.zomdroid.LauncherPreferences.VulkanDriver.valueOf(v);
                    instance.setVulkanDriverOverride(v);
                } catch (IllegalArgumentException ignored) {
                }
            }
            if (o.has("heapOverride")) instance.setHeapOverride(o.optString("heapOverride", ""));
            if (o.has("renderScaleOverride")) {
                double scale = o.optDouble("renderScaleOverride", Double.NaN);
                if (!Double.isNaN(scale)) {
                    instance.setRenderScaleOverride((float) Math.max(0.25, Math.min(1.0, scale)));
                }
            }
            if (o.has("audioApiOverride")) {
                String v = o.optString("audioApiOverride", "");
                try {
                    com.zomdroid.LauncherPreferences.AudioAPI.valueOf(v);
                    instance.setAudioApiOverride(v);
                } catch (IllegalArgumentException ignored) {
                }
            }
            if (o.has("perfOverlayOverride")) {
                instance.setPerfOverlayOverride(o.optBoolean("perfOverlayOverride"));
            }
            if (o.has("autoBackupEnabled")) {
                instance.setAutoBackupEnabled(o.optBoolean("autoBackupEnabled", true));
            }
        } catch (org.json.JSONException e) {
            throw new IOException("Invalid instance.json in backup", e);
        }
        com.zomdroid.game.GameInstanceManager.requireSingleton().saveInstances();
    }

    private static final class Source {
        final File file;
        final String entryPrefix;

        Source(File file, String entryPrefix) {
            this.file = file;
            this.entryPrefix = entryPrefix;
        }
    }

    private static void writeZip(File outZip, List<Source> sources, JSONObject metadata,
                                 TaskProgressListener listener) throws IOException {
        File parent = outZip.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Failed to create " + parent);
        }
        long total = 0;
        for (Source source : sources) total += sizeOf(source.file);
        if (total <= 0) total = 1;
        long[] written = {0};
        long[] lastReported = {0};
        try (ZipOutputStream zos = new ZipOutputStream(
                new BufferedOutputStream(new FileOutputStream(outZip), 1024 * 1024))) {
            for (Source source : sources) {
                if (source.file.isDirectory()) {
                    addTree(zos, source.file, source.entryPrefix, listener, written, total, lastReported);
                } else if (source.file.isFile()) {
                    addFile(zos, source.file, source.entryPrefix, listener, written, total, lastReported);
                }
            }
            if (metadata != null) {
                ZipEntry entry = new ZipEntry("instance.json");
                entry.setTime(System.currentTimeMillis());
                zos.putNextEntry(entry);
                zos.write(metadata.toString().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        if (listener != null) listener.onProgressUpdate(null, 100, 100);
    }

    private static void addTree(ZipOutputStream zos, File dir, String prefix,
                                TaskProgressListener listener, long[] written,
                                long total, long[] lastReported) throws IOException {
        File[] children = dir.listFiles();
        if (children == null) return;
        Arrays.sort(children, Comparator.comparing(File::getName));
        for (File child : children) {
            if (Files.isSymbolicLink(child.toPath())) continue;
            if (child.getName().equals(".import_tmp")) continue;
            String entryName = prefix + "/" + child.getName();
            if (child.isDirectory()) {
                addTree(zos, child, entryName, listener, written, total, lastReported);
            } else if (child.isFile()) {
                addFile(zos, child, entryName, listener, written, total, lastReported);
            }
        }
    }

    private static void addFile(ZipOutputStream zos, File file, String entryName,
                                TaskProgressListener listener, long[] written,
                                long total, long[] lastReported) throws IOException {
        ZipEntry entry = new ZipEntry(entryName);
        entry.setTime(file.lastModified());
        zos.putNextEntry(entry);
        try (InputStream in = new BufferedInputStream(new FileInputStream(file), 256 * 1024)) {
            byte[] buffer = new byte[256 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                zos.write(buffer, 0, read);
                written[0] += read;
                if (listener != null && written[0] - lastReported[0] >= PROGRESS_STEP_BYTES) {
                    lastReported[0] = written[0];
                    listener.onProgressUpdate(null, (int) Math.min(100, written[0] * 100 / total), 100);
                }
            }
        }
        zos.closeEntry();
    }

    private static long sizeOf(File file) {
        if (file == null || !file.exists() || Files.isSymbolicLink(file.toPath())) return 0;
        if (file.isFile()) return file.length();
        File[] children = file.listFiles();
        if (children == null) return 0;
        long size = 0;
        for (File child : children) {
            if (child.getName().equals(".import_tmp")) continue;
            size += sizeOf(child);
        }
        return size;
    }

    public static boolean hasAnyFile(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        File[] children = dir.listFiles();
        if (children == null) return false;
        for (File child : children) {
            if (child.isDirectory()) {
                if (hasAnyFile(child)) return true;
            } else if (child.isFile() && !child.getName().equals(".import_tmp")) {
                return true;
            }
        }
        return false;
    }

    private static void copyTree(Path source, Path dest) throws IOException {
        try (Stream<Path> walk = Files.walk(source)) {
            List<Path> paths = new ArrayList<>();
            walk.forEach(paths::add);
            // Create directories before files.
            for (Path p : paths) {
                if (Files.isSymbolicLink(p)) continue;
                Path target = dest.resolve(source.relativize(p));
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else if (Files.isRegularFile(p)) {
                    if (target.getParent() != null) Files.createDirectories(target.getParent());
                    Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void copyFile(File source, File dest) throws IOException {
        if (dest.exists()) //noinspection ResultOfMethodCallIgnored
            dest.delete();
        try (InputStream in = new BufferedInputStream(new FileInputStream(source));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
            byte[] buffer = new byte[256 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        }
    }

    private static String readText(File file) throws IOException {
        try (InputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
