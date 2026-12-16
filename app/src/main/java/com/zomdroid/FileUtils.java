package com.zomdroid;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import androidx.annotation.NonNull;

import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.apache.commons.io.IOUtils;
import org.jetbrains.annotations.NotNull;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.zip.CRC32;

public class FileUtils {

    public static void extractTarXzToDisk(@NonNull InputStream inStream, @NonNull String destPath,
                                   TaskProgressListener taskProgressListener, long tarXzSize) throws IOException {
        XZCompressorInputStream xzCompressorInStream = new XZCompressorInputStream(inStream);
        extractTarToDisk(xzCompressorInStream, destPath, taskProgressListener, tarXzSize);
/*        TarArchiveInputStream tarArchiveInStream = new TarArchiveInputStream(xzCompressorInStream);
        TarArchiveEntry entry;
        while ((entry = tarArchiveInStream.getNextEntry()) != null) {
            extractArchiveEntry(tarArchiveInStream, entry, destPath);
        }*/
    }

    public static void extractTarToDisk(@NonNull InputStream inStream, @NonNull String destPath,
                                 TaskProgressListener taskProgressListener, long tarSize) throws IOException {
        TarArchiveInputStream tarArchiveInStream = new TarArchiveInputStream(new BufferedInputStream(inStream, 1024 * 1024));
        TarArchiveEntry entry;
        while ((entry = tarArchiveInStream.getNextEntry()) != null) {
            extractArchiveEntry(tarArchiveInStream, entry, destPath);
            if (taskProgressListener != null) {
                int progress = -1;
                if (tarSize > 0)
                    progress = (int) ((tarArchiveInStream.getBytesRead() / (float) tarSize) * 100);
                taskProgressListener.onProgressUpdate(null, progress, 100);
            }
        }
    }

    public static void extractZipToDisk(@NonNull InputStream inStream, @NonNull String destPath,
                                 TaskProgressListener taskProgressListener, long zipSize) throws IOException {
        ZipArchiveInputStream zipArchiveInStream = new ZipArchiveInputStream(
                new BufferedInputStream(inStream, 1024 * 1024), "UTF-8", true, true);
        ZipArchiveEntry entry;
        while ((entry = zipArchiveInStream.getNextEntry()) != null) {
            extractArchiveEntry(zipArchiveInStream, entry, destPath);
            if (taskProgressListener != null) {
                int progress = -1;
                if (zipSize > 0)
                    progress = (int) ((zipArchiveInStream.getBytesRead() / (float) zipSize) * 100);
                taskProgressListener.onProgressUpdate(null, progress, 100);
            }
        }
    }

    public static void extractArchiveEntry(ArchiveInputStream<?> archiveInStream, ArchiveEntry archiveEntry, String destPath) throws IOException {
        if (!archiveInStream.canReadEntryData(archiveEntry)) {
            throw new RuntimeException("Failed to read archive entry");
        }
        File file = new File(destPath + "/" + archiveEntry.getName());
        String root = new File(destPath).getCanonicalPath() + File.separator;
        if (!file.getCanonicalPath().startsWith(root)
                && !file.getCanonicalPath().equals(root.substring(0, root.length() - 1))) {
            throw new IOException("Archive entry outside the destination: " + archiveEntry.getName());
        }
        if (archiveEntry.isDirectory()) {
            if (!file.isDirectory() && !file.mkdirs()) {
                throw new IOException("Failed to create directory " + file);
            }
        } else {
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("Failed to create directory " + parent);
            }
            long written;
            try (OutputStream fileOutStream = new BufferedOutputStream(new FileOutputStream(file), 1024 * 1024)) {
                written = IOUtils.copyLarge(archiveInStream, fileOutStream);
            }
            long expectedSize = archiveEntry.getSize();
            if (expectedSize >= 0 && written != expectedSize) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                throw new IOException("Truncated extraction of " + archiveEntry.getName()
                        + ": wrote " + written + " of " + expectedSize + " bytes");
            }
        }
    }

    public static long queryFileSize(ContentResolver contentResolver, Uri uri) {
        try (Cursor cursor = contentResolver.query(uri, null, null, null, null)) {
            if (cursor == null)
                throw new RuntimeException("Cursor from content resolver query is null");
            int sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE);
            if (sizeIndex == -1)
                throw new RuntimeException("Size column doesn't exist in cursor from content resolver query");
            cursor.moveToFirst();
            return cursor.getLong(sizeIndex);
        }
    }

    public static void copyAssetsToDisk(@NotNull Context context, @NotNull String assetPath, @NotNull String destinationPath) throws IOException {
        String[] assets = context.getAssets().list(assetPath);
        if (assets == null || assets.length == 0) {
            try (InputStream inputStream = context.getAssets().open(assetPath)) {
                File outFile = new File(destinationPath);
                try (FileOutputStream outStream = new FileOutputStream(outFile)) {
                    IOUtils.copy(inputStream, outStream);
                }
            }
            return;
        }

        File destinationDir = new File(destinationPath);
        if (!destinationDir.exists() && !destinationDir.mkdirs())
            throw new IOException("Failed to create directory " + destinationDir.getAbsolutePath());

        for (String asset : assets) {
            copyAssetsToDisk(context, assetPath + "/" + asset, destinationPath + "/" + asset);
        }
    }

    public static boolean isWalkableDirectory(File file) {
        return file.isDirectory() && !Files.isSymbolicLink(file.toPath());
    }

    public static boolean deleteDirectory(File directory) {
        // The argument itself can be a link - listFiles() would then hand us the contents of
        // whatever it points at. Drop the link and leave the target alone.
        if (Files.isSymbolicLink(directory.toPath())) return directory.delete();
        if (directory.exists()) {
            File[] files = directory.listFiles();
            if (files != null) {
                for (File file : files) {
                    // A symlink is deleted as a plain entry: recursing would wipe whatever it
                    // points at, which lives outside the directory we were told to remove.
                    if (isWalkableDirectory(file)) {
                        deleteDirectory(file);
                    } else {
                        file.delete();
                    }
                }
            }
        }
        return directory.delete();
    }

    public static long generateCRC32ForAsset(@NonNull Context context, @NonNull String assetPath) throws IOException {
        CRC32 crc32 = new CRC32();
        try (InputStream inputStream = new BufferedInputStream(context.getAssets().open(assetPath))) {
            byte[] buffer = new byte[8192];
            int bytesRead;
            while ((bytesRead = inputStream.read(buffer)) != -1) {
                crc32.update(buffer, 0, bytesRead);
            }
        }
        return crc32.getValue();
    }

    public interface CancelCheck {
        boolean isCancelled();
    }

    public static final String CANCEL_MARKER = "DOWNLOAD_CANCELLED";

    /**
     * Downloads {@code urlStr} to {@code destFile}, resuming from a {@code .part}
     * file when one already exists. Reports progress in percent (0..100) through
     * {@code listener}, or indeterminate (-1) when the size is unknown.
     *
     * @return total number of bytes in the finished file
     */
    public static long downloadToFile(@NonNull String urlStr, @NonNull File destFile,
                                      TaskProgressListener listener) throws IOException {
        return downloadToFile(urlStr, destFile, listener, null);
    }

    /**
     * Same as {@link #downloadToFile(String, File, TaskProgressListener)} but polls
     * {@code cancelCheck} while copying; cancelling keeps the {@code .part} file so the
     * next attempt resumes from where it stopped.
     */
    public static long downloadToFile(@NonNull String urlStr, @NonNull File destFile,
                                      TaskProgressListener listener,
                                      CancelCheck cancelCheck) throws IOException {
        File parent = destFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs())
            throw new IOException("Failed to create directory " + parent);
        File partFile = new File(destFile.getAbsolutePath() + ".part");
        long offset = partFile.exists() ? partFile.length() : 0;

        HttpURLConnection connection = (HttpURLConnection) new URL(urlStr).openConnection();
        connection.setInstanceFollowRedirects(true);
        connection.setConnectTimeout(30000);
        connection.setReadTimeout(60000);
        connection.setRequestProperty("User-Agent", "ZomdroidLauncher/1.9");
        connection.setRequestProperty("Accept-Encoding", "identity");
        if (offset > 0) {
            connection.setRequestProperty("Range", "bytes=" + offset + "-");
        }

        int code = connection.getResponseCode();
        boolean append;
        long total;
        if (code == HttpURLConnection.HTTP_PARTIAL) {
            append = true;
            long len = connection.getContentLengthLong();
            total = len > 0 ? offset + len : -1;
        } else if (code == HttpURLConnection.HTTP_OK) {
            append = false;
            offset = 0;
            total = connection.getContentLengthLong();
        } else {
            connection.disconnect();
            throw new IOException("HTTP " + code + " for " + urlStr);
        }

        long done = append ? offset : 0;
        try (InputStream in = new BufferedInputStream(connection.getInputStream(), 1024 * 1024);
             OutputStream out = new BufferedOutputStream(
                     new FileOutputStream(partFile, append), 1024 * 1024)) {
            byte[] buffer = new byte[1024 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (cancelCheck != null && cancelCheck.isCancelled()) {
                    throw new IOException(CANCEL_MARKER);
                }
                out.write(buffer, 0, read);
                done += read;
                if (listener != null) {
                    int progress = total > 0 ? (int) (done * 100 / total) : -1;
                    listener.onProgressUpdate(null, progress, 100);
                }
            }
        } finally {
            connection.disconnect();
        }

        if (destFile.exists() && !destFile.delete())
            throw new IOException("Failed to replace " + destFile);
        if (!partFile.renameTo(destFile))
            throw new IOException("Failed to move " + partFile + " to " + destFile);
        return destFile.length();
    }

    /**
     * Asks the server for the archive size with a HEAD request (following up to five
     * redirects). Returns -1 when the server does not tell us; used only for a
     * best-effort free-space check before a multi-gigabyte download.
     */
    public static long remoteContentLength(@NonNull String urlStr) {
        String current = urlStr;
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(current).openConnection();
                connection.setRequestMethod("HEAD");
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(15000);
                connection.setRequestProperty("User-Agent", "ZomdroidLauncher/1.12");
                int code = connection.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.isEmpty()) return -1;
                    current = new URL(new URL(current), location).toString();
                    continue;
                }
                if (code == HttpURLConnection.HTTP_OK) {
                    long length = connection.getContentLengthLong();
                    String encoded = connection.getHeaderField("Content-Encoding");
                    if (encoded != null && !encoded.equalsIgnoreCase("identity")) return -1;
                    return length;
                }
                return -1;
            } catch (IOException e) {
                return -1;
            } finally {
                if (connection != null) connection.disconnect();
            }
        }
        return -1;
    }

    public static String sha256Hex(@NonNull File file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file.toPath()))) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    public static boolean isValidFilenameStrict(String filename) {
        if (filename == null || filename.trim().isEmpty()) return false;

        // disallow / \ ? % * : | " < >
        String pattern = "^[^\\\\/:*?\"<>|%]+$";

        if (!filename.matches(pattern)) return false;

        if (filename.startsWith(".")) return false;

        return filename.length() <= 40;
    }
}