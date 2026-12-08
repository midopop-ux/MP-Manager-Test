package io.github.abdurazaaqmohammed.feature.dex;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.TypeBlock;
import com.reandroid.arsc.container.SpecTypePair;
import com.reandroid.arsc.value.Entry;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Resolves Android {@code 0x7f......} resource IDs inside Smali/DEX source into
 * human-readable {@code @type/name} annotations using {@code resources.arsc}.
 */
public final class DexResourceIdResolver {

    public static final class AnnotationResult {
        @NonNull public final String text;
        public final int resolvedCount;

        public AnnotationResult(@NonNull String text, int resolvedCount) {
            this.text = text;
            this.resolvedCount = resolvedCount;
        }
    }

    private static final Pattern HEX_RES_ID_PATTERN =
            Pattern.compile("\\b0x(7[0-9a-fA-F]{7})\\b");

    private static final Object CACHE_LOCK = new Object();
    @Nullable private static String cachedPath;
    private static long cachedLastModified = -1L;
    private static long cachedLength = -1L;
    @Nullable private static Map<Integer, String> cachedMap;

    private DexResourceIdResolver() {
    }

    @NonNull
    public static Map<Integer, String> loadResourceMapFromFile(@Nullable File apkOrArsc) throws IOException {
        if (apkOrArsc == null || !apkOrArsc.isFile()) {
            return Collections.emptyMap();
        }
        String path = apkOrArsc.getAbsolutePath();
        long mtime = apkOrArsc.lastModified();
        long len = apkOrArsc.length();
        synchronized (CACHE_LOCK) {
            if (cachedMap != null
                    && path.equals(cachedPath)
                    && mtime == cachedLastModified
                    && len == cachedLength) {
                return cachedMap;
            }
        }

        Map<Integer, String> loaded;
        String lower = apkOrArsc.getName().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".arsc")) {
            try (InputStream is = new FileInputStream(apkOrArsc)) {
                loaded = loadResourceMap(TableBlock.load(is));
            }
        } else {
            try (ZipFile zf = new ZipFile(apkOrArsc)) {
                ZipEntry entry = zf.getEntry("resources.arsc");
                if (entry == null) {
                    return Collections.emptyMap();
                }
                try (InputStream is = zf.getInputStream(entry)) {
                    loaded = loadResourceMap(TableBlock.load(is));
                }
            }
        }

        Map<Integer, String> immutable = Collections.unmodifiableMap(loaded);
        synchronized (CACHE_LOCK) {
            cachedPath = path;
            cachedLastModified = mtime;
            cachedLength = len;
            cachedMap = immutable;
        }
        return immutable;
    }

    @NonNull
    public static Map<Integer, String> loadResourceMap(@Nullable TableBlock table) {
        Map<Integer, String> map = new LinkedHashMap<>();
        if (table == null) return map;
        for (PackageBlock pkg : table.listPackages()) {
            for (SpecTypePair spec : pkg.listSpecTypePairs()) {
                String typeName = spec.getTypeName();
                if (typeName == null || typeName.isEmpty()) continue;
                Iterator<TypeBlock> blocks = spec.getTypeBlocks();
                while (blocks.hasNext()) {
                    TypeBlock tb = blocks.next();
                    for (Entry e : tb.listEntries(true)) {
                        if (e == null || e.isNull()) continue;
                        try {
                            int id = e.getResourceId();
                            String name = e.getResourceEntry().getName();
                            if (name != null && !name.isEmpty()) {
                                map.putIfAbsent(id, "@" + typeName + "/" + name);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        }
        return map;
    }

    @NonNull
    public static Set<Integer> extractUniqueResourceIds(@Nullable String smaliText) {
        Set<Integer> ids = new LinkedHashSet<>();
        if (smaliText == null || smaliText.isEmpty()) return ids;
        Matcher m = HEX_RES_ID_PATTERN.matcher(smaliText);
        while (m.find()) {
            try {
                long parsed = Long.parseLong(m.group(1), 16);
                ids.add((int) parsed);
            } catch (NumberFormatException ignored) {
            }
        }
        return ids;
    }

    @NonNull
    public static String annotateSmaliResourceIds(@Nullable String smaliText,
                                                  @Nullable Map<Integer, String> resourceMap) {
        return annotateSmaliResourceIdsWithCount(smaliText, resourceMap).text;
    }

    /**
     * Annotates lines containing {@code 0x7f......} constants with inline Smali comments
     * {@code # @type/name} (idempotent when an annotation comment is already present) and
     * reports the exact count of lines resolved from {@code resourceMap}.
     */
    @NonNull
    public static AnnotationResult annotateSmaliResourceIdsWithCount(@Nullable String smaliText,
                                                                     @Nullable Map<Integer, String> resourceMap) {
        if (smaliText == null || smaliText.isEmpty() || resourceMap == null || resourceMap.isEmpty()) {
            return new AnnotationResult(smaliText == null ? "" : smaliText, 0);
        }
        String[] lines = smaliText.split("\n", -1);
        StringBuilder out = new StringBuilder(smaliText.length() + 256);
        int resolvedCount = 0;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (i > 0) out.append('\n');
            boolean hasCr = line.endsWith("\r");
            String body = hasCr ? line.substring(0, line.length() - 1) : line;
            if (body.contains("# @")) {
                out.append(line);
                continue;
            }
            Matcher m = HEX_RES_ID_PATTERN.matcher(body);
            String resolved = null;
            while (m.find()) {
                try {
                    int id = (int) Long.parseLong(m.group(1), 16);
                    String name = resourceMap.get(id);
                    if (name != null) {
                        resolved = name;
                        break;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
            if (resolved != null) {
                out.append(body).append(" # ").append(resolved);
                if (hasCr) out.append('\r');
                resolvedCount++;
            } else {
                out.append(line);
            }
        }
        return new AnnotationResult(out.toString(), resolvedCount);
    }

    @Nullable
    public static File findCandidateArscOrApk(@Nullable List<String> dexPaths,
                                              @Nullable String... explicitApkPaths) {
        if (explicitApkPaths != null) {
            for (String explicit : explicitApkPaths) {
                if (explicit != null && !explicit.isEmpty()) {
                    File f = new File(explicit);
                    if (f.isFile()) return f;
                }
            }
        }
        if (dexPaths != null) {
            for (String p : dexPaths) {
                if (p == null) continue;
                File parent = new File(p).getParentFile();
                if (parent != null) {
                    File siblingArsc = new File(parent, "resources.arsc");
                    if (siblingArsc.isFile()) return siblingArsc;
                }
            }
        }
        return null;
    }
}
