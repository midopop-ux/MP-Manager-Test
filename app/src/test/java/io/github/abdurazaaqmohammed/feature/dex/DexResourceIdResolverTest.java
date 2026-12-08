package io.github.abdurazaaqmohammed.feature.dex;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DexResourceIdResolverTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void extractsUniqueResourceIdsAndAnnotatesIdempotentlyWithExactResolvedCount() {
        String smali = ""
                + "const v0, 0x7f0e0001\n"
                + "const v1, 0x7f0e0001 # @string/app_name\n"
                + "const v2, 0x7f0b0010\n"
                + "const v3, 0x7fffffff\n";

        Set<Integer> ids = DexResourceIdResolver.extractUniqueResourceIds(smali);
        assertEquals(3, ids.size());
        assertTrue(ids.contains(0x7f0e0001));
        assertTrue(ids.contains(0x7f0b0010));

        Map<Integer, String> map = new HashMap<>();
        map.put(0x7f0e0001, "@string/app_name");

        DexResourceIdResolver.AnnotationResult result =
                DexResourceIdResolver.annotateSmaliResourceIdsWithCount(smali, map);
        // Only the first line was newly resolved (line 2 already annotated, line 3 not in map).
        assertEquals(1, result.resolvedCount);
        assertTrue(result.text.contains("const v0, 0x7f0e0001 # @string/app_name\n"));
        assertTrue(result.text.contains("const v1, 0x7f0e0001 # @string/app_name\n"));
        assertTrue(result.text.contains("const v2, 0x7f0b0010\n"));

        // Running again must make zero additional changes.
        DexResourceIdResolver.AnnotationResult second =
                DexResourceIdResolver.annotateSmaliResourceIdsWithCount(result.text, map);
        assertEquals(0, second.resolvedCount);
        assertEquals(result.text, second.text);
    }

    @Test
    public void findsCandidateSiblingArscOrExplicitApk() throws Exception {
        File dir = tempFolder.newFolder("dexdir");
        File dex = new File(dir, "classes.dex");
        assertTrue(dex.createNewFile());
        assertNull(DexResourceIdResolver.findCandidateArscOrApk(
                Collections.singletonList(dex.getAbsolutePath()), (String) null));

        File arsc = new File(dir, "resources.arsc");
        assertTrue(arsc.createNewFile());
        assertEquals(arsc, DexResourceIdResolver.findCandidateArscOrApk(
                Collections.singletonList(dex.getAbsolutePath()), ""));

        File explicitApk = tempFolder.newFile("app.apk");
        assertEquals(explicitApk, DexResourceIdResolver.findCandidateArscOrApk(
                Collections.singletonList(dex.getAbsolutePath()), "", explicitApk.getAbsolutePath()));
    }

    @Test
    public void preservesCrlfLineEndingsWhenAnnotating() {
        String smali = "const v0, 0x7f0e0001\r\nconst v1, 0x7f0b0010\r\n";
        Map<Integer, String> map = Collections.singletonMap(0x7f0e0001, "@string/app_name");

        DexResourceIdResolver.AnnotationResult result =
                DexResourceIdResolver.annotateSmaliResourceIdsWithCount(smali, map);
        assertEquals(1, result.resolvedCount);
        assertEquals("const v0, 0x7f0e0001 # @string/app_name\r\nconst v1, 0x7f0b0010\r\n", result.text);
    }
}
