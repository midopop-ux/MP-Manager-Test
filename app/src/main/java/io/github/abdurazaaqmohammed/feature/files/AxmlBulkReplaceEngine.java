package io.github.abdurazaaqmohammed.feature.files;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.lingala.zip4j.model.FileHeader;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.github.abdurazaaqmohammed.domain.files.PlainXmlSearchScanner;
import io.github.abdurazaaqmohammed.util.archive.ZipCompat;

/**
 * Bulk replace across every binary AXML inside a zip-family archive.
 *
 * <p>Files are edited through {@link AxmlStringPoolPatcher} with a single
 * shared {@link ZipCompat.ArchiveReader} during scanning and written back
 * through {@link BatchTextReplaceEngine#writeArchiveUpdates} so untouched
 * entries (including alignment and compression modes) stay intact.</p>
 */
public final class AxmlBulkReplaceEngine {

    private static final int MAX_AXML_BYTES = 16 * 1024 * 1024;

    public enum Mode { TEXT, STRING, RES_ID, COLOR }

    public record Options(@NonNull Mode mode, @NonNull String find, @NonNull String replacement,
            boolean regex, boolean matchCase) {
    }

    public record Outcome(int filesScanned, int filesChanged, int replacements,
            int skipped, boolean cancelled, @Nullable String error) {
    }

    public interface Progress {
        void onFile(String entryName, int scanned);

        default boolean isCancelled() {
            return false;
        }

        default void checkpoint() {
        }
    }

    private AxmlBulkReplaceEngine() {
    }

    public static Outcome run(@NonNull File archive, @NonNull Options options,
            boolean apply, @Nullable Progress progress) {
        Counting counting = new Counting();
        List<FileHeader> headers;
        try {
            headers = ZipCompat.listHeaders(archive);
        } catch (IOException e) {
            counting.error = message(e);
            return counting.outcome();
        }

        Map<String, byte[]> modified = apply ? new LinkedHashMap<>() : null;
        try (ZipCompat.ArchiveReader reader = ZipCompat.openReader(archive)) {
            for (FileHeader header : headers) {
                if (progress != null) {
                    progress.checkpoint();
                    if (progress.isCancelled()) {
                        counting.cancelled = true;
                        return counting.outcome();
                    }
                }
                if (header.isDirectory()) continue;
                String name = header.getFileName().replace('\\', '/');
                if (!name.toLowerCase(Locale.ROOT).endsWith(".xml")) continue;

                byte[] bytes;
                try (InputStream is = reader.openEntry(name)) {
                    bytes = readAll(is);
                } catch (Exception e) {
                    counting.skipped++;
                    continue;
                }
                if (bytes == null || !PlainXmlSearchScanner.isBinaryXml(bytes)) continue;
                if (progress != null) progress.onFile(name, counting.scanned);

                AxmlStringPoolPatcher.Result result;
                try {
                    result = AxmlStringPoolPatcher.replace(bytes, options.mode(),
                            options.find(), options.replacement(),
                            options.regex(), options.matchCase());
                } catch (Exception e) {
                    counting.skipped++;
                    continue;
                }
                if (result == null) {
                    counting.skipped++;
                    continue;
                }

                counting.scanned++;
                counting.replacements += result.replacements();
                if (result.changed()) {
                    counting.changed++;
                    if (modified != null) modified.put(name, result.bytes());
                }
            }
        } catch (Exception e) {
            counting.error = message(e);
            return counting.outcome();
        }

        if (apply && modified != null && !modified.isEmpty()) {
            try {
                BatchTextReplaceEngine.writeArchiveUpdates(archive, headers, modified);
            } catch (IOException e) {
                counting.error = message(e);
            }
        }
        return counting.outcome();
    }

    // ------------------------------------------------------------------ values

    private static String stripIdPrefix(String value) {
        if (value == null) return "";
        String v = value.trim();
        if (v.startsWith("@") || v.startsWith("?")) v = v.substring(1);
        return v;
    }

    @Nullable
    static Long parseResourceId(String value) {
        if (value == null) return null;
        String v = stripIdPrefix(value).toLowerCase(Locale.ROOT);
        if (v.startsWith("0x")) v = v.substring(2);
        if (v.isEmpty() || v.length() > 8 || v.contains("/")) return null;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) return null;
        }
        try {
            return Long.parseLong(v, 16);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Parses #RGB, #ARGB, #RRGGBB and #AARRGGBB into an ARGB int. */
    @Nullable
    static Integer parseColor(String value) {
        if (value == null) return null;
        String v = value.trim();
        if (!v.startsWith("#")) return null;
        v = v.substring(1);
        try {
            switch (v.length()) {
                case 3: {
                    int r = Integer.parseInt(v.substring(0, 1), 16);
                    int g = Integer.parseInt(v.substring(1, 2), 16);
                    int b = Integer.parseInt(v.substring(2, 3), 16);
                    return 0xFF000000 | r * 17 << 16 | g * 17 << 8 | b * 17;
                }
                case 4: {
                    int a = Integer.parseInt(v.substring(0, 1), 16);
                    int r = Integer.parseInt(v.substring(1, 2), 16);
                    int g = Integer.parseInt(v.substring(2, 3), 16);
                    int b = Integer.parseInt(v.substring(3, 4), 16);
                    return a * 17 << 24 | r * 17 << 16 | g * 17 << 8 | b * 17;
                }
                case 6:
                    return 0xFF000000 | Integer.parseInt(v, 16);
                case 8:
                    return (int) Long.parseLong(v, 16);
                default:
                    return null;
            }
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ----------------------------------------------------------------- helpers

    @Nullable
    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(
                Math.max(1024, Math.min(MAX_AXML_BYTES, is.available())));
        byte[] buffer = new byte[64 * 1024];
        int total = 0;
        int read;
        while ((read = is.read(buffer)) > 0) {
            total += read;
            if (total > MAX_AXML_BYTES) return null;
            bos.write(buffer, 0, read);
        }
        return bos.toByteArray();
    }

    private static String message(Throwable t) {
        return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
    }

    private static final class Counting {
        int scanned;
        int changed;
        int replacements;
        int skipped;
        boolean cancelled;
        String error;

        Outcome outcome() {
            return new Outcome(scanned, changed, replacements, skipped, cancelled, error);
        }
    }
}
