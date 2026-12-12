package io.github.abdurazaaqmohammed.feature.files;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * In-place editor for Android binary XML. Instead of decoding a document to
 * text and re-encoding it (seconds per file on large resource tables), this
 * rebuilds only the string-pool chunk and patches typed attribute payloads.
 * Every other byte of the document is preserved.
 *
 * <p>The string pool is re-encoded rather than byte-padded, so replacements
 * may change length. Chunk sizes and the document size are updated and the
 * rest of the chunk sequence is shifted intact. Entry boundaries are decoded
 * from each entry's own length prefix (safe when duplicate string offsets
 * exist), UTF-16 two-unit lengths (&ge; 0x8000) are handled, {@code FLAG_SORTED}
 * is cleared when pool text changes, and style blocks remain 4-byte aligned.</p>
 */
public final class AxmlStringPoolPatcher {

    private static final int CHUNK_STRING_POOL = 0x0001;
    private static final int CHUNK_XML = 0x0003;
    private static final int CHUNK_START_ELEMENT = 0x0102;
    private static final int FLAG_SORTED = 0x00000001;
    private static final int FLAG_UTF8 = 0x00000100;
    private static final int TYPE_REFERENCE = 0x01;
    private static final int TYPE_ATTRIBUTE = 0x02;
    private static final int TYPE_COLOR_MIN = 0x1c;
    private static final int TYPE_COLOR_MAX = 0x1f;
    private static final int MAX_DOC_BYTES = 16 * 1024 * 1024;

    private AxmlStringPoolPatcher() {
    }

    public record Result(byte[] bytes, int replacements) {
        public boolean changed() {
            return replacements > 0;
        }
    }

    public static boolean isBinary(byte[] doc) {
        return doc != null && doc.length >= 8
                && u16(doc, 0) == CHUNK_XML && u16(doc, 2) >= 8;
    }

    /**
     * @return patched document, or null when the input is not a binary XML,
     * the arguments are invalid for typed modes, or the pool cannot be parsed safely
     */
    public static Result replace(byte[] doc, AxmlBulkReplaceEngine.Mode mode,
            String find, String replacement, boolean regex, boolean matchCase) {
        if (!isBinary(doc) || doc.length > MAX_DOC_BYTES || find == null || replacement == null) {
            return null;
        }
        int pool = findStringPool(doc);
        if (pool < 0) return null;

        int poolSize = u32(doc, pool + 4);
        int headerSize = u16(doc, pool + 2);
        int stringCount = u32(doc, pool + 8);
        int styleCount = u32(doc, pool + 12);
        int flags = u32(doc, pool + 16);
        int stringsStart = u32(doc, pool + 20);
        int stylesStart = u32(doc, pool + 24);
        if (headerSize < 28 || stringCount < 0 || styleCount < 0
                || pool + (long) poolSize > doc.length
                || headerSize + (long) stringCount * 4 + (long) styleCount * 4 > poolSize) {
            return null;
        }
        if (stringCount > 0 && (stringsStart < headerSize + (long) stringCount * 4 + (long) styleCount * 4
                || stringsStart > poolSize)) {
            return null;
        }
        boolean utf8 = (flags & FLAG_UTF8) != 0;

        int offsetsBase = pool + headerSize;
        int[] offsets = new int[stringCount];
        for (int i = 0; i < stringCount; i++) offsets[i] = u32(doc, offsetsBase + i * 4);

        int dataStartAbs = pool + stringsStart;
        int dataEndAbs = 0;
        if (stringCount > 0) {
            int dataEnd = (stylesStart > 0 && stylesStart <= poolSize ? stylesStart : poolSize)
                    - stringsStart;
            if (dataEnd < 0) return null;
            dataEndAbs = dataStartAbs + dataEnd;
        }

        Pattern pattern = null;
        if (mode != AxmlBulkReplaceEngine.Mode.RES_ID && mode != AxmlBulkReplaceEngine.Mode.COLOR) {
            if (regex) {
                try {
                    pattern = Pattern.compile(find,
                            matchCase ? 0 : (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
                } catch (Exception e) {
                    return null;
                }
            } else if (!matchCase) {
                pattern = Pattern.compile(Pattern.quote(find),
                        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            }
        }

        long targetId = -1;
        Long replacementId = null;
        if (mode == AxmlBulkReplaceEngine.Mode.RES_ID) {
            Long parsedFind = AxmlBulkReplaceEngine.parseResourceId(find);
            replacementId = AxmlBulkReplaceEngine.parseResourceId(replacement);
            if (parsedFind == null || replacementId == null) return null;
            targetId = parsedFind;
        }

        Integer targetColor = null;
        Integer replacementColor = null;
        if (mode == AxmlBulkReplaceEngine.Mode.COLOR) {
            targetColor = AxmlBulkReplaceEngine.parseColor(find);
            replacementColor = AxmlBulkReplaceEngine.parseColor(replacement);
            if (targetColor == null || replacementColor == null) return null;
        }

        List<byte[]> entries = new ArrayList<>(stringCount);
        int poolReplacements = 0;
        for (int i = 0; i < stringCount; i++) {
            int start = dataStartAbs + offsets[i];
            if (offsets[i] < 0 || start < dataStartAbs || start >= dataEndAbs) {
                return null;
            }
            DecodedEntry decoded;
            try {
                decoded = utf8 ? decodeUtf8(doc, start, dataEndAbs)
                        : decodeUtf16(doc, start, dataEndAbs);
            } catch (Exception e) {
                return null;
            }
            if (decoded == null || decoded.end > dataEndAbs) return null;

            String replaced;
            try {
                replaced = replaceString(decoded.value, mode, find, replacement, regex, matchCase,
                        pattern, targetId, replacementId, targetColor);
            } catch (InvalidReplacementException e) {
                return null;
            }
            if (replaced != null && !replaced.equals(decoded.value)) {
                byte[] encoded;
                try {
                    encoded = utf8 ? encodeUtf8(replaced) : encodeUtf16(replaced);
                } catch (Exception e) {
                    return null;
                }
                poolReplacements++;
                entries.add(encoded);
            } else {
                // Reuse the original bytes verbatim so untouched strings keep
                // their exact encoding, including non-MUTF-8 edge cases.
                byte[] original = new byte[decoded.end - start];
                System.arraycopy(doc, start, original, 0, original.length);
                entries.add(original);
            }
        }

        if (poolReplacements == 0) {
            if (mode != AxmlBulkReplaceEngine.Mode.RES_ID && mode != AxmlBulkReplaceEngine.Mode.COLOR) {
                return new Result(doc, 0);
            }
            byte[] out = doc.clone();
            int typedReplacements = patchTypedAttributes(out, mode, targetId, replacementId,
                    targetColor, replacementColor);
            if (typedReplacements == 0) return new Result(doc, 0);
            return new Result(out, typedReplacements);
        }

        int outFlags = flags & ~FLAG_SORTED;
        byte[] newPool = buildPool(doc, pool, headerSize, stringCount, styleCount,
                outFlags, stylesStart, poolSize, entries);
        if (newPool == null) return null;

        int delta = newPool.length - poolSize;
        byte[] out = new byte[doc.length + delta];
        System.arraycopy(doc, 0, out, 0, pool);
        System.arraycopy(newPool, 0, out, pool, newPool.length);
        System.arraycopy(doc, pool + poolSize, out, pool + newPool.length,
                doc.length - pool - poolSize);
        writeU32(out, 4, out.length);
        int typedReplacements = patchTypedAttributes(out, mode, targetId, replacementId,
                targetColor, replacementColor);
        return new Result(out, poolReplacements + typedReplacements);
    }

    // ------------------------------------------------------------- transforms

    private static String replaceString(String value, AxmlBulkReplaceEngine.Mode mode,
            String find, String replacement, boolean regex, boolean matchCase, Pattern pattern,
            long targetId, Long replacementId, Integer targetColor) {
        switch (mode) {
            case TEXT:
                return replaceText(value, find, replacement, regex, matchCase, pattern);
            case STRING:
                return matchesWhole(value, find, matchCase, pattern) ? replacement : null;
            case RES_ID: {
                if (replacementId == null) return null;
                Long id = AxmlBulkReplaceEngine.parseResourceId(value);
                if (id != null && id == targetId) {
                    String trimmed = value.trim();
                    String prefix = trimmed.startsWith("?") ? "?"
                            : trimmed.startsWith("@") ? "@" : "";
                    String cleanReplacement = replacement.trim().replace("@", "").replace("?", "");
                    return prefix + cleanReplacement;
                }
                return null;
            }
            case COLOR: {
                Integer color = AxmlBulkReplaceEngine.parseColor(value);
                if (color != null && color.equals(targetColor)) return replacement;
                return null;
            }
            default:
                return null;
        }
    }

    private static String replaceText(String value, String find, String replacement,
            boolean regex, boolean matchCase, Pattern pattern) {
        if (pattern != null) {
            Matcher m = pattern.matcher(value);
            if (!m.find()) return null;
            String literalOrRegexReplacement = regex ? replacement : Matcher.quoteReplacement(replacement);
            try {
                String replaced = m.replaceAll(literalOrRegexReplacement);
                return replaced.equals(value) ? null : replaced;
            } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
                throw new InvalidReplacementException();
            }
        }
        if (matchCase) {
            if (!value.contains(find)) return null;
            return value.replace(find, replacement);
        }
        return null;
    }

    private static final class InvalidReplacementException extends RuntimeException {
    }

    private static boolean matchesWhole(String value, String find, boolean matchCase,
            Pattern pattern) {
        if (pattern != null) return pattern.matcher(value).matches();
        return matchCase ? value.equals(find) : value.equalsIgnoreCase(find);
    }

    // ---------------------------------------------------------- typed values

    private static int patchTypedAttributes(byte[] doc, AxmlBulkReplaceEngine.Mode mode,
            long targetId, Long replacementId, Integer targetColor, Integer replacementColor) {
        if (mode == AxmlBulkReplaceEngine.Mode.RES_ID && replacementId == null) return 0;
        if (mode == AxmlBulkReplaceEngine.Mode.COLOR && (targetColor == null || replacementColor == null)) {
            return 0;
        }
        if (mode != AxmlBulkReplaceEngine.Mode.RES_ID && mode != AxmlBulkReplaceEngine.Mode.COLOR) {
            return 0;
        }
        int limit = Math.min(u32(doc, 4), doc.length);
        int replaced = 0;
        int pos = 8;
        while (pos + 8 <= limit) {
            int type = u16(doc, pos);
            int size = u32(doc, pos + 4);
            if (size < 8 || pos + size > limit) break;
            if (type == CHUNK_START_ELEMENT && pos + 30 <= pos + size) {
                int attrStart = u16(doc, pos + 24);
                int attrSize = u16(doc, pos + 26);
                int attrCount = u16(doc, pos + 28);
                if (attrSize >= 20) {
                    int base = pos + 16 + attrStart;
                    for (int i = 0; i < attrCount; i++) {
                        int off = base + i * attrSize;
                        if (off + 20 > pos + size) break;
                        int dataType = doc[off + 15] & 0xff;
                        int data = u32(doc, off + 16);
                        if (mode == AxmlBulkReplaceEngine.Mode.RES_ID) {
                            boolean ref = dataType == TYPE_REFERENCE || dataType == TYPE_ATTRIBUTE;
                            if (!ref || (data & 0xffffffffL) != targetId) continue;
                            writeU32(doc, off + 16, replacementId.intValue());
                            replaced++;
                        } else {
                            if (dataType < TYPE_COLOR_MIN || dataType > TYPE_COLOR_MAX) continue;
                            if (data != targetColor) continue;
                            writeU32(doc, off + 16, replacementColor);
                            doc[off + 15] = (byte) TYPE_COLOR_MIN;
                            replaced++;
                        }
                    }
                }
            }
            pos += size;
        }
        return replaced;
    }

    // ------------------------------------------------------------- pool build

    private static byte[] buildPool(byte[] doc, int pool, int headerSize, int stringCount,
            int styleCount, int flags, int stylesStart, int poolSize, List<byte[]> entries) {
        int offsetTable = headerSize + (stringCount + styleCount) * 4;
        int[] newOffsets = new int[stringCount];
        int dataLength = 0;
        for (int i = 0; i < stringCount; i++) {
            newOffsets[i] = dataLength;
            dataLength += entries.get(i).length;
        }
        int newStylesStart = 0;
        byte[] styleData = null;
        if (styleCount > 0 && stylesStart > 0 && stylesStart <= poolSize) {
            styleData = new byte[poolSize - stylesStart];
            System.arraycopy(doc, pool + stylesStart, styleData, 0, styleData.length);
            // Android ResStringPool_span entries require 4-byte alignment of stylesStart.
            newStylesStart = (offsetTable + dataLength + 3) & ~3;
        }
        long unpaddedTotal = styleData != null
                ? newStylesStart + (long) styleData.length
                : (long) offsetTable + dataLength;
        int padded = (int) ((unpaddedTotal + 3) & ~3L);
        if (padded <= 0 || padded > MAX_DOC_BYTES * 2) return null;

        byte[] poolBytes = new byte[padded];
        System.arraycopy(doc, pool, poolBytes, 0, headerSize);
        writeU32(poolBytes, 4, padded);
        writeU32(poolBytes, 8, stringCount);
        writeU32(poolBytes, 12, styleCount);
        writeU32(poolBytes, 16, flags);
        writeU32(poolBytes, 20, offsetTable);
        writeU32(poolBytes, 24, newStylesStart);
        int cursor = headerSize;
        for (int i = 0; i < stringCount; i++) {
            writeU32(poolBytes, cursor, newOffsets[i]);
            cursor += 4;
        }
        for (int i = 0; i < styleCount; i++) {
            if (stylesStart <= 0 || headerSize + stringCount * 4 + i * 4 + 4 > poolSize) return null;
            writeU32(poolBytes, cursor, u32(doc, pool + headerSize + stringCount * 4 + i * 4));
            cursor += 4;
        }
        int dataAt = offsetTable;
        for (byte[] entry : entries) {
            System.arraycopy(entry, 0, poolBytes, dataAt, entry.length);
            dataAt += entry.length;
        }
        if (styleData != null) {
            // Style offsets are relative to stylesStart, so the original table
            // stays valid as long as the style block itself is unchanged.
            System.arraycopy(styleData, 0, poolBytes, newStylesStart, styleData.length);
        }
        return poolBytes;
    }

    // -------------------------------------------------------------- encoding

    private record DecodedEntry(String value, int end) {
    }

    private static DecodedEntry decodeUtf8(byte[] data, int from, int to) {
        int pos = from;
        if (pos >= to) return null;
        int len = data[pos++] & 0xff;
        if ((len & 0x80) != 0) {
            if (pos >= to) return null;
            pos++;
        }
        if (pos >= to) return null;
        int byteLen = data[pos++] & 0xff;
        if ((byteLen & 0x80) != 0) {
            if (pos >= to) return null;
            byteLen = ((byteLen & 0x7f) << 8) | (data[pos++] & 0xff);
        }
        if (byteLen < 0 || pos + byteLen > to) return null;
        int payloadEnd = pos + byteLen;
        StringBuilder sb = new StringBuilder(byteLen);
        while (pos < payloadEnd) {
            int a = data[pos++] & 0xff;
            if (a < 0x80) {
                sb.append((char) a);
            } else if ((a & 0xe0) == 0xc0) {
                if (pos >= payloadEnd) return null;
                int b = data[pos++] & 0xff;
                sb.append((char) (((a & 0x1f) << 6) | (b & 0x3f)));
            } else if ((a & 0xf0) == 0xe0) {
                if (pos + 1 >= payloadEnd) return null;
                int b = data[pos++] & 0xff;
                int c = data[pos++] & 0xff;
                sb.append((char) (((a & 0x0f) << 12) | ((b & 0x3f) << 6) | (c & 0x3f)));
            } else if ((a & 0xf8) == 0xf0) {
                if (pos + 2 >= payloadEnd) return null;
                int b = data[pos++] & 0xff;
                int c = data[pos++] & 0xff;
                int d = data[pos++] & 0xff;
                int cp = ((a & 0x07) << 18) | ((b & 0x3f) << 12)
                        | ((c & 0x3f) << 6) | (d & 0x3f);
                sb.appendCodePoint(cp);
            } else {
                return null;
            }
        }
        int end = (payloadEnd < to && data[payloadEnd] == 0) ? payloadEnd + 1 : payloadEnd;
        return new DecodedEntry(sb.toString(), end);
    }

    private static DecodedEntry decodeUtf16(byte[] data, int from, int to) {
        if (from + 2 > to) return null;
        int first = u16(data, from);
        int pos = from + 2;
        int len;
        if ((first & 0x8000) != 0) {
            if (pos + 2 > to) return null;
            int second = u16(data, pos);
            pos += 2;
            len = ((first & 0x7fff) << 16) | second;
        } else {
            len = first;
        }
        if (len < 0 || pos + (long) len * 2 > to) return null;
        char[] chars = new char[len];
        for (int i = 0; i < len; i++) {
            chars[i] = (char) u16(data, pos);
            pos += 2;
        }
        int end = (pos + 2 <= to && u16(data, pos) == 0) ? pos + 2 : pos;
        return new DecodedEntry(new String(chars), end);
    }

    /** Android stores modified UTF-8: surrogate pairs are encoded as two 3-byte units. */
    private static byte[] encodeUtf8(String value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(value.length() * 3 + 4);
        int byteLen = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 0x01 && c <= 0x7f) {
                out.write(c);
                byteLen++;
            } else if (c <= 0x7ff) {
                out.write(0xc0 | (c >> 6));
                out.write(0x80 | (c & 0x3f));
                byteLen += 2;
            } else {
                out.write(0xe0 | (c >> 12));
                out.write(0x80 | ((c >> 6) & 0x3f));
                out.write(0x80 | (c & 0x3f));
                byteLen += 3;
            }
        }
        if (value.length() > 0x7fff || byteLen > 0x7fff) {
            throw new IllegalArgumentException("string too long for utf8 pool");
        }
        byte[] data = out.toByteArray();
        ByteArrayOutputStream entry = new ByteArrayOutputStream(data.length + 6);
        writeLength(entry, value.length());
        writeLength(entry, byteLen);
        entry.write(data, 0, data.length);
        entry.write(0);
        return entry.toByteArray();
    }

    private static byte[] encodeUtf16(String value) {
        int len = value.length();
        ByteArrayOutputStream out = new ByteArrayOutputStream(len * 2 + 6);
        if (len >= 0x8000) {
            writeLength16(out, 0x8000 | (len >> 16));
            writeLength16(out, len & 0xffff);
        } else {
            writeLength16(out, len);
        }
        for (int i = 0; i < len; i++) {
            char c = value.charAt(i);
            out.write(c & 0xff);
            out.write((c >> 8) & 0xff);
        }
        out.write(0);
        out.write(0);
        return out.toByteArray();
    }

    private static void writeLength(ByteArrayOutputStream out, int len) {
        if (len < 0x80) {
            out.write(len);
        } else {
            out.write(0x80 | (len >> 8));
            out.write(len & 0xff);
        }
    }

    private static void writeLength16(ByteArrayOutputStream out, int len) {
        out.write(len & 0xff);
        out.write((len >> 8) & 0xff);
    }

    // ---------------------------------------------------------------- helpers

    private static int findStringPool(byte[] doc) {
        int pos = 8;
        int limit = Math.min(doc.length, u32(doc, 4));
        while (pos + 8 <= limit) {
            int type = u16(doc, pos);
            if (type == CHUNK_STRING_POOL) return pos;
            int size = u32(doc, pos + 4);
            if (size < 8) return -1;
            pos += size;
        }
        return -1;
    }

    private static int u16(byte[] d, int off) {
        return (d[off] & 0xff) | (d[off + 1] & 0xff) << 8;
    }

    private static int u32(byte[] d, int off) {
        return (d[off] & 0xff) | (d[off + 1] & 0xff) << 8
                | (d[off + 2] & 0xff) << 16 | (d[off + 3] & 0xff) << 24;
    }

    private static void writeU32(byte[] d, int off, int value) {
        d[off] = (byte) value;
        d[off + 1] = (byte) (value >> 8);
        d[off + 2] = (byte) (value >> 16);
        d[off + 3] = (byte) (value >> 24);
    }
}
