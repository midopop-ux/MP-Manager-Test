package io.github.abdurazaaqmohammed.feature.apk;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.zip.Adler32;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DexRepairEngineTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static byte[] createValidSyntheticDex(int totalSize) throws Exception {
        byte[] dex = new byte[totalSize];
        byte[] magic = new byte[]{'d', 'e', 'x', '\n', '0', '3', '5', 0};
        System.arraycopy(magic, 0, dex, 0, 8);
        ByteBuffer buf = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(32, totalSize);
        buf.putInt(36, 0x70);
        buf.putInt(40, 0x12345678);

        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        sha1.update(dex, 32, totalSize - 32);
        byte[] sig = sha1.digest();
        System.arraycopy(sig, 0, dex, 12, 20);

        Adler32 adler = new Adler32();
        adler.update(dex, 12, totalSize - 12);
        buf.putInt(8, (int) adler.getValue());
        return dex;
    }

    @Test
    public void validDexNeedsNoRepair() throws Exception {
        byte[] dex = createValidSyntheticDex(256);
        File file = tempFolder.newFile("valid.dex");
        Files.write(file.toPath(), dex);

        assertFalse(DexRepairEngine.repairHeader(file));
        assertArrayEquals(dex, Files.readAllBytes(file.toPath()));
    }

    @Test
    public void repairsCorruptedSha1AndChecksum() throws Exception {
        byte[] valid = createValidSyntheticDex(256);
        byte[] corrupt = valid.clone();
        corrupt[15] ^= (byte) 0x5A;
        File file = tempFolder.newFile("bad_sha1.dex");
        Files.write(file.toPath(), corrupt);

        assertTrue(DexRepairEngine.repairHeader(file));
        assertArrayEquals(valid, Files.readAllBytes(file.toPath()));
        assertFalse(DexRepairEngine.repairHeader(file));
    }

    @Test
    public void repairsCorruptedAdlerChecksumOnly() throws Exception {
        byte[] valid = createValidSyntheticDex(256);
        byte[] corrupt = valid.clone();
        corrupt[8] ^= (byte) 0xFF;
        File file = tempFolder.newFile("bad_adler.dex");
        Files.write(file.toPath(), corrupt);

        assertTrue(DexRepairEngine.repairHeader(file));
        assertArrayEquals(valid, Files.readAllBytes(file.toPath()));
    }

    @Test
    public void repairsCorruptedFileSize() throws Exception {
        byte[] valid = createValidSyntheticDex(256);
        byte[] corrupt = valid.clone();
        ByteBuffer.wrap(corrupt).order(ByteOrder.LITTLE_ENDIAN).putInt(32, 0);
        File file = tempFolder.newFile("bad_size.dex");
        Files.write(file.toPath(), corrupt);

        assertTrue(DexRepairEngine.repairHeader(file));
        byte[] fixed = Files.readAllBytes(file.toPath());
        assertEquals(256, ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN).getInt(32));
        assertArrayEquals(valid, fixed);
    }
}
