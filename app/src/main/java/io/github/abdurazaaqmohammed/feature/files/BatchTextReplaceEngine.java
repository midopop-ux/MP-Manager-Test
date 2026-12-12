package io.github.abdurazaaqmohammed.feature.files;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.CompressionMethod;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import io.github.abdurazaaqmohammed.util.archive.IncrementalZipUpdater;
import io.github.abdurazaaqmohammed.util.archive.ZipCompat;

/**
 * Batch find/replace for plain text files on disk and inside zip-family archives.
 *
 * <p>Uses strict UTF-8 decoding so binary files are skipped cleanly, skips symlink
 * directories on disk, reuses a single {@link ZipCompat.ArchiveReader} during archive
 * scans, and writes archive updates through {@link IncrementalZipUpdater} (preserving
 * untouched entries verbatim including uncompressed alignment) with atomic sibling
 * replacement.</p>
 */
public final class BatchTextReplaceEngine {

    public static final int MAX_FILE_BYTES = 12 * 1024 * 1024;

    private static final String[] BINARY_EXTENSIONS = {
            ".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".ico", ".9.png",
            ".so", ".dex", ".arsc", ".pdf", ".mp3", ".mp4", ".ogg", ".wav", ".flac",
            ".webm", ".mkv", ".ttf", ".otf", ".woff", ".woff2", ".zip", ".jar",
            ".apk", ".7z", ".gz", ".xz", ".bz2", ".zst", ".lz4", ".class"
    };

    private BatchTextReplaceEngine() {
    }

    public record Outcome(int filesScanned, int filesChanged, int occurrences,
            int skipped, boolean cancelled, @Nullable String error) {
        public static Outcome cancelled(int scanned, int changed, int occurrences, int skipped) {
            return new Outcome(scanned, changed, occurrences, skipped, true, null);
        }
    }

    public interface Progress {
        void onFile(File file, int scanned);

        default void onEntry(File archive, String entryName, int scanned) {
        }

        default boolean isCancelled() {
            return false;
        }

        default void checkpoint() {
        }
    }

    // ------------------------------------------------------------------ disk

    public static Outcome runFolder(@NonNull File root, @NonNull String find, @NonNull String replacement,
            boolean regex, boolean matchCase, boolean subfolders, boolean apply, @Nullable Progress progress) {
        Stats stats = new Stats();
        replaceInFolder(root, find, replacement, regex, matchCase, subfolders, apply, progress, stats);
        return stats.toOutcome();
    }

    private static void replaceInFolder(File dir, String find, String replacement,
            boolean regex, boolean matchCase, boolean subfolders, boolean apply,
            Progress progress, Stats stats) {
        if (progress != null) {
            progress.checkpoint();
            if (progress.isCancelled()) {
                stats.cancelled = true;
                return;
            }
        }
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (stats.cancelled) return;
            if (progress != null) {
                progress.checkpoint();
                if (progress.isCancelled()) {
                    stats.cancelled = true;
                    return;
                }
            }
            if (f.isDirectory()) {
                if (subfolders && !Files.isSymbolicLink(f.toPath())) {
                    replaceInFolder(f, find, replacement, regex, matchCase, subfolders, apply, progress, stats);
                }
                continue;
            }
            if (!f.isFile()) continue;
            if (isBinaryName(f.getName())) {
                stats.skipped++;
                continue;
            }
            if (progress != null) progress.onFile(f, stats.scanned);
            ReplaceResult result;
            try {
                result = replaceInFile(f, find, replacement, regex, matchCase, apply);
            } catch (IOException e) {
                stats.skipped++;
                continue;
            }
            if (result == null) {
                stats.skipped++;
                continue;
            }
            stats.scanned++;
            stats.occurrences += result.occurrences;
            if (result.changed) stats.changed++;
        }
    }

    // --------------------------------------------------------------- archive

    public static Outcome runArchive(@NonNull File archive, @NonNull String find, @NonNull String replacement,
            boolean regex, boolean matchCase, boolean subfolders, boolean apply, @Nullable Progress progress) {
        Stats stats = new Stats();
        List<FileHeader> headers;
        try {
            headers = ZipCompat.listHeaders(archive);
        } catch (IOException e) {
            stats.error = message(e);
            return stats.toOutcome();
        }

        Map<String, byte[]> modified = apply ? new LinkedHashMap<>() : null;
        try (ZipCompat.ArchiveReader reader = ZipCompat.openReader(archive)) {
            for (FileHeader header : headers) {
                if (progress != null) {
                    progress.checkpoint();
                    if (progress.isCancelled()) {
                        stats.cancelled = true;
                        return stats.toOutcome();
                    }
                }
                String name = header.getFileName().replace('\\', '/');
                if (header.isDirectory()) continue;
                if (!subfolders && name.contains("/")) continue;
                if (isBinaryName(name) || header.getUncompressedSize() > MAX_FILE_BYTES) {
                    stats.skipped++;
                    continue;
                }
                byte[] bytes;
                try (InputStream is = reader.openEntry(name)) {
                    bytes = readBounded(is);
                } catch (Exception e) {
                    stats.skipped++;
                    continue;
                }
                if (bytes == null) {
                    stats.skipped++;
                    continue;
                }
                if (progress != null) progress.onEntry(archive, name, stats.scanned);
                ReplaceResult result = replaceInBytes(bytes, find, replacement, regex, matchCase);
                if (result == null) {
                    stats.skipped++;
                    continue;
                }
                stats.scanned++;
                stats.occurrences += result.occurrences;
                if (result.changed) {
                    stats.changed++;
                    if (modified != null) modified.put(name, result.bytes);
                }
            }
        } catch (Exception e) {
            stats.error = message(e);
            return stats.toOutcome();
        }

        if (apply && modified != null && !modified.isEmpty()) {
            try {
                writeArchiveUpdates(archive, headers, modified);
            } catch (IOException e) {
                stats.error = message(e);
            }
        }
        return stats.toOutcome();
    }

    static void writeArchiveUpdates(File archive, List<FileHeader> headers,
                                    Map<String, byte[]> modified) throws IOException {
        File parent = archive.getAbsoluteFile().getParentFile();
        if (parent == null) throw new IOException("No parent directory");
        IncrementalZipUpdater updater = new IncrementalZipUpdater(archive);
        if (updater.isSupported()) {
            Map<String, IncrementalZipUpdater.ZipEntryRecord> existing = updater.getExistingEntries();
            for (Map.Entry<String, byte[]> entry : modified.entrySet()) {
                IncrementalZipUpdater.ZipEntryRecord rec = existing.get(entry.getKey());
                boolean compress = rec == null || rec.method != 0;
                updater.addOrReplace(entry.getKey(), entry.getValue(), compress);
            }
            File temp = Files.createTempFile(parent.toPath(),
                    "." + archive.getName() + ".mprepl-", ".tmp").toFile();
            try {
                updater.commitTo(temp);
                atomicMove(temp, archive);
            } finally {
                if (temp.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    temp.delete();
                }
            }
            return;
        }

        File temp = Files.createTempFile(parent.toPath(),
                "." + archive.getName() + ".mprepl-", ".tmp").toFile();
        ZipFile output = null;
        try (ZipCompat.ArchiveReader reader = ZipCompat.openReader(archive)) {
            output = new ZipFile(temp);
            for (FileHeader header : headers) {
                if (header.isDirectory()) continue;
                String name = header.getFileName().replace('\\', '/');
                ZipParameters params = new ZipParameters();
                params.setFileNameInZip(name);
                if (header.getCompressionMethod() == CompressionMethod.STORE) {
                    params.setCompressionMethod(CompressionMethod.STORE);
                }
                byte[] updated = modified.get(name);
                if (updated != null) {
                    output.addStream(new ByteArrayInputStream(updated), params);
                } else {
                    try (InputStream is = reader.openEntry(name)) {
                        output.addStream(is, params);
                    }
                }
            }
            output.close();
            output = null;
            atomicMove(temp, archive);
        } finally {
            if (output != null) {
                try {
                    output.close();
                } catch (Exception ignored) {
                }
            }
            if (temp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }
    }

    // ---------------------------------------------------------------- shared

    private record ReplaceResult(byte[] bytes, int occurrences, boolean changed) {
    }

    private static ReplaceResult replaceInFile(File file, String find, String replacement,
            boolean regex, boolean matchCase, boolean apply) throws IOException {
        if (file.length() > MAX_FILE_BYTES) return null;
        byte[] bytes;
        try (InputStream is = new FileInputStream(file)) {
            bytes = readBounded(is);
        }
        if (bytes == null) return null;
        ReplaceResult result = replaceInBytes(bytes, find, replacement, regex, matchCase);
        if (result == null) return null;
        if (apply && result.changed) {
            long modified = file.lastModified();
            writeReplacingFile(file, result.bytes, modified);
        }
        return result;
    }

    @Nullable
    private static ReplaceResult replaceInBytes(byte[] bytes, String find, String replacement,
            boolean regex, boolean matchCase) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        String text;
        try {
            text = decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
        if (text.indexOf('\0') >= 0) return null;

        boolean bom = text.startsWith("\uFEFF");
        String body = bom ? text.substring(1) : text;
        Pattern pattern;
        try {
            pattern = buildPattern(find, regex, matchCase);
        } catch (PatternSyntaxException e) {
            return null;
        }
        Matcher matcher = pattern.matcher(body);
        StringBuilder sb = new StringBuilder(body.length());
        int occurrences = 0;
        try {
            while (matcher.find()) {
                occurrences++;
                matcher.appendReplacement(sb, regex
                        ? replacement
                        : Matcher.quoteReplacement(replacement));
            }
            matcher.appendTail(sb);
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            return null;
        }
        String replaced = sb.toString();
        if (bom) replaced = "\uFEFF" + replaced;
        boolean changed = !replaced.equals(text);
        return new ReplaceResult(replaced.getBytes(StandardCharsets.UTF_8), occurrences, changed);
    }

    public static Pattern buildPattern(String find, boolean regex, boolean matchCase) {
        int flags = matchCase ? 0 : (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        return Pattern.compile(regex ? find : Pattern.quote(find), flags);
    }

    @Nullable
    private static byte[] readBounded(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(1024, Math.min(MAX_FILE_BYTES, is.available())));
        byte[] buffer = new byte[64 * 1024];
        int total = 0;
        int read;
        while ((read = is.read(buffer)) > 0) {
            total += read;
            if (total > MAX_FILE_BYTES) return null;
            bos.write(buffer, 0, read);
        }
        return bos.toByteArray();
    }

    private static void writeReplacingFile(File file, byte[] bytes, long modified) throws IOException {
        File parent = file.getAbsoluteFile().getParentFile();
        if (parent == null) throw new IOException("no parent");
        File temp = Files.createTempFile(parent.toPath(),
                "." + file.getName() + ".mprepl-", ".tmp").toFile();
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(bytes);
                out.getFD().sync();
            }
            atomicMove(temp, file);
            if (modified > 0) {
                //noinspection ResultOfMethodCallIgnored
                file.setLastModified(modified);
            }
        } finally {
            if (temp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }
    }

    static void atomicMove(File temp, File target) throws IOException {
        try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static boolean isBinaryName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : BINARY_EXTENSIONS) {
            if (lower.endsWith(ext)) return true;
        }
        return false;
    }

    private static String message(Throwable t) {
        return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
    }

    private static final class Stats {
        int scanned;
        int changed;
        int occurrences;
        int skipped;
        boolean cancelled;
        String error;

        Outcome toOutcome() {
            return new Outcome(scanned, changed, occurrences, skipped, cancelled, error);
        }
    }
}
