package io.github.abdurazaaqmohammed.feature.files;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Byte-level checks for {@link AxmlStringPoolPatcher}. Builds minimal binary
 * XML documents so pool rebuilds, size fields, alignment, flags, long UTF-16
 * strings, duplicate offsets and typed attribute patches can be asserted
 * without an Android device.
 */
public class AxmlStringPoolPatcherTest {

    @Test
    public void textReplaceRebuildsUtf8Pool() {
        byte[] doc = document(false, "hello", "android", "widget");
        assertEquals("hello", readPool(doc)[0]);
        AxmlStringPoolPatcher.Result result = AxmlStringPoolPatcher.replace(doc,
                AxmlBulkReplaceEngine.Mode.TEXT, "hello", "hi there", false, false);
        assertNotNull(result);
        assertEquals(1, result.replacements());
        assertTrue(result.changed());
        assertEquals(result.bytes().length, readInt(result.bytes(), 4));
        String[] strings = readPool(result.bytes());
        assertEquals("hi there", strings[0]);
        assertEquals("android", strings[1]);
        assertEquals("widget", strings[2]);
    }

    @Test
    public void wholeValueModeIgnoresPartialMatches() {
        byte[] doc = document(false, "hello", "android");
        assertEquals(0, AxmlStringPoolPatcher.replace(doc,
                AxmlBulkReplaceEngine.Mode.STRING, "ell", "x", false, false).replacements());
        assertEquals(1, AxmlStringPoolPatcher.replace(doc,
                AxmlBulkReplaceEngine.Mode.STRING, "hello", "x", false, false).replacements());
    }

    @Test
    public void utf16PoolIsPatchedInPlace() {
        byte[] doc = document(true, "alpha", "beta");
        AxmlStringPoolPatcher.Result result = AxmlStringPoolPatcher.replace(doc,
                AxmlBulkReplaceEngine.Mode.TEXT, "alpha", "omega", false, true);
        assertNotNull(result);
        assertEquals(1, result.replacements());
        String[] strings = readPool(result.bytes());
        assertEquals("omega", strings[0]);
        assertEquals("beta", strings[1]);
    }

    @Test
    public void colorTypedAttributeIsPatched() {
        byte[] doc = documentWithColorAttribute(0xFFFF0000);
        AxmlStringPoolPatcher.Result result = AxmlStringPoolPatcher.replace(doc,
                AxmlBulkReplaceEngine.Mode.COLOR, "#FF0000", "#00FF00", false, false);
        assertNotNull(result);
        assertEquals(1, result.replacements());
        int data = readInt(result.bytes(), result.bytes().length - 4);
        assertEquals(0xFF00FF00, data);
    }

    @Test
    public void plainTextIsRejected() {
        byte[] plain = "<xml>hello</xml>".getBytes(StandardCharsets.UTF_8);
        assertNull(AxmlStringPoolPatcher.replace(plain,
                AxmlBulkReplaceEngine.Mode.TEXT, "hello", "x", false, false));
    }

    @Test
    public void duplicatePoolOffsetsDoNotCorruptSharedStrings() {
        byte[] doc = documentWithDuplicateOffsets("shared", "tail");
        AxmlStringPoolPatcher.Result result = AxmlStringPoolPatcher.replace(doc,
                AxmlBulkReplaceEngine.Mode.TEXT, "shared", "updated", false, true);
        assertNotNull(result);
        assertEquals(2, result.replacements());
        String[] strings = readPool(result.bytes());
        assertEquals("updated", strings[0]);
        assertEquals("updated", strings[1]);
        assertEquals("tail", strings[2]);
    }

    @Test
    public void sortedFlagIsClearedAfterPoolMutation() {
        byte[] doc = documentWithFlags(false, 0x00000101, "alpha", "beta");
        AxmlStringPoolPatcher.Result result = AxmlStringPoolPatcher.replace(doc,
                AxmlBulkReplaceEngine.Mode.STRING, "alpha", "zeta", false, true);
        assertNotNull(result);
        assertEquals(1, result.replacements());
        int flags = readInt(result.bytes(), 8 + 16);
        assertEquals(0, flags & 0x00000001);
        assertTrue((flags & 0x00000100) != 0);
    }

    @Test
    public void styledPoolKeepsStylesStartFourByteAligned() {
        byte[] styleBytes = new byte[] {
                0x00, 0x00, 0x00, 0x00,
                0x01, 0x00, 0x00, 0x00,
                0x03, 0x00, 0x00, 0x00,
                (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff
        };
        byte[] doc = documentWithStyles("aa", styleBytes);
        AxmlStringPoolPatcher.Result result = AxmlStringPoolPatcher.replace(doc,
                AxmlBulkReplaceEngine.Mode.TEXT, "aa", "bbb", false, true);
        assertNotNull(result);
        byte[] out = result.bytes();
        int pool = 8;
        int newStylesStart = readInt(out, pool + 24);
        assertTrue("stylesStart must be > 0", newStylesStart > 0);
        assertEquals("stylesStart must be 4-byte aligned", 0, newStylesStart % 4);
        byte[] copiedStyles = new byte[styleBytes.length];
        System.arraycopy(out, pool + newStylesStart, copiedStyles, 0, styleBytes.length);
        assertArrayEquals(styleBytes, copiedStyles);
    }

    @Test
    public void utf16LongStringOver32767RoundTrips() {
        String prefix = "x".repeat(32770);
        String longValue = prefix + "_find";
        byte[] doc = document(true, longValue, "tail");
        AxmlStringPoolPatcher.Result result = AxmlStringPoolPatcher.replace(doc,
                AxmlBulkReplaceEngine.Mode.TEXT, "_find", "_done", false, true);
        assertNotNull(result);
        assertEquals(1, result.replacements());
        String[] strings = readPool(result.bytes());
        assertEquals(prefix + "_done", strings[0]);
        assertEquals("tail", strings[1]);
    }

    @Test
    public void invalidReplacementResIdReturnsNullInsteadOfCorruptingAttribute() {
        byte[] doc = documentWithResIdAttribute(0x7f010001);
        assertNull(AxmlStringPoolPatcher.replace(doc,
                AxmlBulkReplaceEngine.Mode.RES_ID, "0x7f010001", "not_a_hex_id", false, false));
        int untouched = readInt(doc, doc.length - 4);
        assertEquals(0x7f010001, untouched);
    }

    @Test
    public void unicodeCaseInsensitiveLiteralHandlesLengthExpandingChars() {
        byte[] doc = document(false, "\u0130abc_target");
        AxmlStringPoolPatcher.Result result = AxmlStringPoolPatcher.replace(doc,
                AxmlBulkReplaceEngine.Mode.TEXT, "TARGET", "ok", false, false);
        assertNotNull(result);
        assertEquals(1, result.replacements());
        assertEquals("\u0130abc_ok", readPool(result.bytes())[0]);
    }

    @Test
    public void invalidRegexReplacementReturnsNullSafely() {
        byte[] doc = document(false, "hello");
        assertNull(AxmlStringPoolPatcher.replace(doc,
                AxmlBulkReplaceEngine.Mode.TEXT, "hello", "$9", true, false));
    }

    @Test
    public void typedOnlyPatchPreservesStringPoolBytesVerbatim() {
        byte[] doc = documentWithColorAndDuplicateOffsets(0xFFFF0000);
        AxmlStringPoolPatcher.Result result = AxmlStringPoolPatcher.replace(doc,
                AxmlBulkReplaceEngine.Mode.COLOR, "#FF0000", "#00FF00", false, false);
        assertNotNull(result);
        assertEquals(1, result.replacements());
        int poolEnd = 8 + readInt(doc, 8 + 4);
        byte[] beforePool = new byte[poolEnd - 8];
        byte[] afterPool = new byte[poolEnd - 8];
        System.arraycopy(doc, 8, beforePool, 0, beforePool.length);
        System.arraycopy(result.bytes(), 8, afterPool, 0, afterPool.length);
        assertArrayEquals(beforePool, afterPool);
        assertEquals(0xFF00FF00, readInt(result.bytes(), result.bytes().length - 4));
    }

    // ------------------------------------------------------------ fixtures

    private static byte[] document(boolean utf16, String... strings) {
        return documentWithFlags(utf16, utf16 ? 0 : 0x100, strings);
    }

    private static byte[] documentWithFlags(boolean utf16, int flags, String... strings) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] pool = pool(utf16, flags, strings);
        writeShort(body, 0x0003);
        writeShort(body, 8);
        writeInt(body, 8 + pool.length);
        body.write(pool, 0, pool.length);
        return body.toByteArray();
    }

    private static byte[] documentWithDuplicateOffsets(String shared, String tail) {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        writeUtf8Entry(data, shared);
        int tailOffset = data.size();
        writeUtf8Entry(data, tail);

        int[] offsets = new int[] { 0, 0, tailOffset };
        int header = 28;
        int stringsStart = header + offsets.length * 4;
        int rawTotal = stringsStart + data.size();
        int paddedTotal = (rawTotal + 3) & ~3;

        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        writeShort(pool, 0x0001);
        writeShort(pool, header);
        writeInt(pool, paddedTotal);
        writeInt(pool, offsets.length);
        writeInt(pool, 0);
        writeInt(pool, 0x100);
        writeInt(pool, stringsStart);
        writeInt(pool, 0);
        for (int off : offsets) writeInt(pool, off);
        byte[] payload = data.toByteArray();
        pool.write(payload, 0, payload.length);
        while (pool.size() < paddedTotal) pool.write(0);

        byte[] poolBytes = pool.toByteArray();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeShort(body, 0x0003);
        writeShort(body, 8);
        writeInt(body, 8 + poolBytes.length);
        body.write(poolBytes, 0, poolBytes.length);
        return body.toByteArray();
    }

    private static byte[] documentWithStyles(String s0, byte[] styleBlock) {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        writeUtf8Entry(data, s0);
        int header = 28;
        int offsetTable = header + 2 * 4; // 1 string + 1 style
        int stringsStart = offsetTable;
        int stylesStart = (stringsStart + data.size() + 3) & ~3;
        int paddedTotal = (stylesStart + styleBlock.length + 3) & ~3;

        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        writeShort(pool, 0x0001);
        writeShort(pool, header);
        writeInt(pool, paddedTotal);
        writeInt(pool, 1);
        writeInt(pool, 1);
        writeInt(pool, 0x100);
        writeInt(pool, stringsStart);
        writeInt(pool, stylesStart);
        writeInt(pool, 0); // string 0 offset
        writeInt(pool, 0); // style 0 offset
        byte[] payload = data.toByteArray();
        pool.write(payload, 0, payload.length);
        while (pool.size() < stylesStart) pool.write(0);
        pool.write(styleBlock, 0, styleBlock.length);
        while (pool.size() < paddedTotal) pool.write(0);

        byte[] poolBytes = pool.toByteArray();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeShort(body, 0x0003);
        writeShort(body, 8);
        writeInt(body, 8 + poolBytes.length);
        body.write(poolBytes, 0, poolBytes.length);
        return body.toByteArray();
    }

    private static byte[] documentWithColorAttribute(int color) {
        return documentWithTypedAttribute("color", 0x1c, color);
    }

    private static byte[] documentWithColorAndDuplicateOffsets(int color) {
        ByteArrayOutputStream dupDoc = new ByteArrayOutputStream();
        byte[] dupPrefix = documentWithDuplicateOffsets("color", "extra");
        int poolLen = dupPrefix.length - 8;
        int chunkSize = 16 + 20 + 20;
        writeShort(dupDoc, 0x0003);
        writeShort(dupDoc, 8);
        writeInt(dupDoc, 8 + poolLen + chunkSize);
        dupDoc.write(dupPrefix, 8, poolLen);
        writeShort(dupDoc, 0x0102);
        writeShort(dupDoc, 16);
        writeInt(dupDoc, chunkSize);
        writeInt(dupDoc, 0);
        writeInt(dupDoc, 0xffffffff);
        writeInt(dupDoc, 0xffffffff);
        writeInt(dupDoc, 0);
        writeShort(dupDoc, 20);
        writeShort(dupDoc, 20);
        writeShort(dupDoc, 1);
        writeShort(dupDoc, 0);
        writeShort(dupDoc, 0);
        writeShort(dupDoc, 0);
        writeInt(dupDoc, 0xffffffff);
        writeInt(dupDoc, 0);
        writeInt(dupDoc, 0xffffffff);
        writeShort(dupDoc, 8);
        dupDoc.write(0);
        dupDoc.write(0x1c);
        writeInt(dupDoc, color);
        return dupDoc.toByteArray();
    }

    private static byte[] documentWithResIdAttribute(int resId) {
        return documentWithTypedAttribute("id", 0x01, resId);
    }

    private static byte[] documentWithTypedAttribute(String attrName, int dataType, int value) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] pool = pool(false, 0x100, attrName);
        int chunkSize = 16 + 20 + 20;
        writeShort(body, 0x0003);
        writeShort(body, 8);
        writeInt(body, 8 + pool.length + chunkSize);
        body.write(pool, 0, pool.length);

        writeShort(body, 0x0102);
        writeShort(body, 16);
        writeInt(body, chunkSize);
        writeInt(body, 0);
        writeInt(body, 0xffffffff);
        writeInt(body, 0xffffffff);
        writeInt(body, 0);
        writeShort(body, 20);
        writeShort(body, 20);
        writeShort(body, 1);
        writeShort(body, 0);
        writeShort(body, 0);
        writeShort(body, 0);
        writeInt(body, 0xffffffff);
        writeInt(body, 0);
        writeInt(body, 0xffffffff);
        writeShort(body, 8);
        body.write(0);
        body.write(dataType);
        writeInt(body, value);
        return body.toByteArray();
    }

    private static byte[] pool(boolean utf16, int flags, String... strings) {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int[] offsets = new int[strings.length];
        for (int i = 0; i < strings.length; i++) {
            offsets[i] = data.size();
            if (utf16) {
                writeUtf16Entry(data, strings[i]);
            } else {
                writeUtf8Entry(data, strings[i]);
            }
        }
        int header = 28;
        int stringsStart = header + strings.length * 4;
        int total = (stringsStart + data.size() + 3) & ~3;
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        writeShort(pool, 0x0001);
        writeShort(pool, header);
        writeInt(pool, total);
        writeInt(pool, strings.length);
        writeInt(pool, 0);
        writeInt(pool, flags);
        writeInt(pool, stringsStart);
        writeInt(pool, 0);
        for (int offset : offsets) writeInt(pool, offset);
        byte[] payload = data.toByteArray();
        pool.write(payload, 0, payload.length);
        while (pool.size() < total) pool.write(0);
        return pool.toByteArray();
    }

    private static void writeUtf8Entry(ByteArrayOutputStream data, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeLength(data, value.length());
        writeLength(data, bytes.length);
        data.write(bytes, 0, bytes.length);
        data.write(0);
    }

    private static void writeUtf16Entry(ByteArrayOutputStream data, String value) {
        int len = value.length();
        if (len >= 0x8000) {
            writeShort(data, 0x8000 | (len >> 16));
            writeShort(data, len & 0xffff);
        } else {
            writeShort(data, len);
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_16LE);
        data.write(bytes, 0, bytes.length);
        writeShort(data, 0);
    }

    private static String[] readPool(byte[] doc) {
        int pool = 8;
        int header = readShort(doc, pool + 2);
        int count = readInt(doc, pool + 8);
        int flags = readInt(doc, pool + 16);
        int stringsStart = readInt(doc, pool + 20);
        boolean utf8 = (flags & 0x100) != 0;
        String[] out = new String[count];
        for (int i = 0; i < count; i++) {
            int at = pool + stringsStart + readInt(doc, pool + header + i * 4);
            if (utf8) {
                int pos = at;
                int len = doc[pos++] & 0xff;
                if ((len & 0x80) != 0) pos++;
                int byteLen = doc[pos++] & 0xff;
                if ((byteLen & 0x80) != 0) {
                    byteLen = ((byteLen & 0x7f) << 8) | (doc[pos] & 0xff);
                    pos++;
                }
                out[i] = new String(doc, pos, byteLen, StandardCharsets.UTF_8);
            } else {
                int first = readShort(doc, at);
                int pos = at + 2;
                int len = first;
                if ((first & 0x8000) != 0) {
                    len = ((first & 0x7fff) << 16) | readShort(doc, pos);
                    pos += 2;
                }
                out[i] = new String(doc, pos, len * 2, StandardCharsets.UTF_16LE);
            }
        }
        return out;
    }

    private static void writeShort(ByteArrayOutputStream out, int value) {
        out.write(value & 0xff);
        out.write((value >> 8) & 0xff);
    }

    private static void writeLength(ByteArrayOutputStream out, int value) {
        if (value < 0x80) {
            out.write(value);
        } else {
            out.write(0x80 | (value >> 8));
            out.write(value & 0xff);
        }
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        out.write(value & 0xff);
        out.write((value >> 8) & 0xff);
        out.write((value >> 16) & 0xff);
        out.write((value >> 24) & 0xff);
    }

    private static int readShort(byte[] d, int off) {
        return (d[off] & 0xff) | (d[off + 1] & 0xff) << 8;
    }

    private static int readInt(byte[] d, int off) {
        return (d[off] & 0xff) | (d[off + 1] & 0xff) << 8
                | (d[off + 2] & 0xff) << 16 | (d[off + 3] & 0xff) << 24;
    }
}
