package io.github.abdurazaaqmohammed.privilege.internal;

import io.github.abdurazaaqmohammed.privilege.internal.AccessManager;

import io.github.abdurazaaqmohammed.privilege.internal.RootManager;

import io.github.abdurazaaqmohammed.util.io.FileUtils;
import io.github.abdurazaaqmohammed.util.io.SafFs;
import io.github.abdurazaaqmohammed.util.io.PathGuards;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Staging layer that makes root-only files usable with regular
 * {@code java.io.File} APIs.
 *
 * <p>Why staging? Even on a rooted phone the app process keeps its own uid,
 * so {@code new File("/data/data/...").canRead()} stays false and
 * {@code FileInputStream} throws EACCES. The only thing root gives us is a
 * separate uid-0 process ({@code su}). This class copies bytes through that
 * process into the app's private cache, where normal File APIs work:
 *
 * <pre>
 *   root-only path --su cat--> cache/root_staging/... --> FileInputStream,
 *   BitmapFactory, zip4j, FileProvider, editors, ...
 * </pre>
 *
 * <p>Safety:
 * <ul>
 *   <li>Reads never modify the device (pure {@code cat}).</li>
 *   <li>Writes happen only via explicit {@link #writeBack} calls (Save
 *   buttons), go through {@link RootManager#streamToRoot} which blocks
 *   critical paths ({@code /, /system, /data, ...}).</li>
 *   <li>Staged files live in the app-private cache, mode-private. Reads are
 *   uncapped: a large source is simply copied, never rejected.</li>
 *   <li>Stale staged copies are best-effort cleaned by {@link #cleanup}.</li>
 * </ul>
 */
public final class RootStaging {

    private static final String STAGE_DIR = "root_staging";
    private static final String SAF_STAGE_DIR = "saf_staging";

    private RootStaging() {
    }

    public static boolean needsStaging(Context context, File file) {
        if (context == null || file == null) return false;
        // Provider documents have no real path at all: always route them
        // through the staging copy the same way root-only files are.
        if (SafFs.isSaf(file)) return true;
        return AccessManager.needsElevated(context, file.getAbsolutePath());
    }

    public static boolean needsStaging(Context context, String absPath) {
        if (SafFs.isSafPath(absPath)) return true;
        return AccessManager.needsElevated(context, absPath);
    }

    public static File stageForRead(Context context, String srcAbsPath) throws IOException {
        if (SafFs.isSafPath(srcAbsPath)) {
            SafFs.init(context);
            return SafFs.materialize(context, SafFs.statWrap(srcAbsPath));
        }
        return AccessManager.stageForRead(context, srcAbsPath);
    }

    /**
     * Open a readable {@link InputStream} for any path: direct
     * {@code FileInputStream} when the app can read it, otherwise a stream
     * over a staged root copy. Caller closes the stream; the staged copy is
     * deleted when the stream closes.
     */
    public static InputStream openInputStream(Context context, File file) throws IOException {
        if (file == null) throw new IOException("Null file");
        try {
            if (file.exists() && file.canRead()) return FileUtils.getInputStream(file);
        } catch (IOException ignored) {
        }
        File staged = stageForRead(context, file.getAbsolutePath());
        return new StagedInputStream(staged);
    }

    public static void writeBack(Context context, File stagedCopy, String originalAbsPath) throws IOException {
        if (SafFs.isSafPath(originalAbsPath)) {
            // A provider document: stream the edited copy back through the
            // ContentResolver instead of an elevated shell copy.
            SafFs.init(context);
            SafFs.writeBack(stagedCopy, originalAbsPath);
            return;
        }
        AccessManager.writeBack(context, stagedCopy, originalAbsPath);
    }

    public static boolean needsWriteConfirm(String absPath) {
        return PathGuards.isPathInKeyDirectory(absPath);
    }

    public static File stageDir(Context context) throws IOException {
        File dir = new File(context.getCacheDir(), STAGE_DIR);
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("Cannot create staging dir");
        }
        return dir;
    }

    public static boolean isStagingPath(Context context, String path) {
        if (context == null || path == null || path.isEmpty()) return false;
        return isStagingFile(context, new File(path));
    }

    public static boolean isStagingFile(Context context, File file) {
        if (context == null || file == null) return false;
        File cacheDir = context.getCacheDir();
        if (cacheDir == null) return false;
        String filePath = canonicalOrAbsolute(file);
        String rootPrefix = canonicalOrAbsolute(new File(cacheDir, STAGE_DIR)) + File.separator;
        String safPrefix = canonicalOrAbsolute(new File(cacheDir, SAF_STAGE_DIR)) + File.separator;
        return filePath.startsWith(rootPrefix) || filePath.startsWith(safPrefix);
    }

    private static String canonicalOrAbsolute(File file) {
        try {
            return file.getCanonicalPath();
        } catch (IOException e) {
            return file.getAbsolutePath();
        }
    }

    public static void cleanup(Context context, long maxAgeMs) {
        if (context == null) return;
        File cacheDir = context.getCacheDir();
        if (cacheDir == null) return;
        long now = System.currentTimeMillis();
        cleanupDir(new File(cacheDir, STAGE_DIR), maxAgeMs, now);
        cleanupDir(new File(cacheDir, SAF_STAGE_DIR), maxAgeMs, now);
    }

    private static void cleanupDir(File dir, long maxAgeMs, long now) {
        try {
            File[] kids = dir.listFiles();
            if (kids == null) return;
            for (File k : kids) {
                try {
                    if (maxAgeMs <= 0L || now - stagedTimestampMs(k, now) > maxAgeMs) {
                        deleteTreeQuietly(k);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static long stagedTimestampMs(File entry, long now) {
        String name = entry.getName();
        int sep = name.indexOf('_');
        if (sep > 0) {
            try {
                long prefixMs = Long.parseLong(name.substring(0, sep));
                if (prefixMs > 1_000_000_000_000L && prefixMs <= now + 60_000L) {
                    return Math.max(prefixMs, entry.lastModified());
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return entry.lastModified();
    }

    private static void deleteTreeQuietly(File target) {
        if (target == null || !target.exists()) return;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteTreeQuietly(child);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        target.delete();
    }

    /** FileInputStream that deletes its staged backing file on close. */
    private static class StagedInputStream extends FileInputStream {
        private final File staged;

        StagedInputStream(File staged) throws IOException {
            super(staged);
            this.staged = staged;
        }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } finally {
                try {
                    //noinspection ResultOfMethodCallIgnored
                    staged.delete();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
