package io.github.abdurazaaqmohammed.feature.translation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.TypeBlock;
import com.reandroid.arsc.value.Entry;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.abdurazaaqmohammed.feature.apk.ArscData;
import io.github.abdurazaaqmohammed.feature.translation.ArscTranslationEngine.ConfigEntry;
import io.github.abdurazaaqmohammed.feature.translation.ArscTranslationEngine.ConfigStrings;
import modder.hub.dexeditor.utils.SavedDictionaryHelper;

/**
 * JVM tests for {@link ArscTranslationEngine} against real REAndroid {@link TableBlock} structures.
 */
public class ArscTranslationEngineTest {

    private static TableBlock buildSampleTable() {
        TableBlock table = new TableBlock();
        PackageBlock pkg = table.newPackage(0x7F, "com.example.demo");

        pkg.getOrCreate("", "string", "app_name").setValueAsString("Settings");
        pkg.getOrCreate("", "string", "save_btn").setValueAsString("Save");
        pkg.getOrCreate("", "string", "cancel_btn").setValueAsString("Cancel");

        pkg.getOrCreate("-zh-rCN", "string", "app_name").setValueAsString("设置");
        pkg.getOrCreate("-zh-rCN", "string", "save_btn").setValueAsString("保存");

        pkg.getOrCreate("-ar", "string", "app_name").setValueAsString("الإعدادات");
        return table;
    }

    @Test
    public void listConfigsOrdersDefaultFirstThenSorted() {
        TableBlock table = buildSampleTable();
        List<ConfigEntry> configs = ArscTranslationEngine.listStringConfigs(table);
        assertEquals(3, configs.size());
        assertEquals("[DEFAULT]", configs.get(0).displayLabel);
        assertEquals(3, configs.get(0).translatedCount);
        assertEquals("ar", configs.get(1).displayLabel);
        assertEquals(1, configs.get(1).translatedCount);
        assertEquals("zh-rCN", configs.get(2).displayLabel);
        assertEquals(2, configs.get(2).translatedCount);
    }

    @Test
    public void loadAndApplyTranslationsCreatesMissingLocaleEntriesAndSavesCleanly() throws Exception {
        TableBlock table = buildSampleTable();

        ConfigStrings defaultRows = ArscTranslationEngine.loadStringsForConfig(table, null, "");
        assertEquals(Arrays.asList("Settings", "Save", "Cancel"), defaultRows.sources);
        assertTrue(defaultRows.existingTranslations.isEmpty());

        ConfigStrings zhRows = ArscTranslationEngine.loadStringsForConfig(table, null, "-zh-rCN");
        assertEquals("设置", zhRows.existingTranslations.get("Settings"));
        assertEquals("保存", zhRows.existingTranslations.get("Save"));
        assertFalse(zhRows.existingTranslations.containsKey("Cancel"));

        Map<String, String> edits = new LinkedHashMap<>();
        edits.put("Cancel", "取消");
        int applied = ArscTranslationEngine.applyTranslations(table, null, "-zh-rCN", edits);
        assertEquals(1, applied);

        File dir = Files.createTempDirectory("arsc_tr_save_").toFile();
        try {
            File arscFile = new File(dir, "resources.arsc");
            ArscData data = new ArscData();
            data.table = table;
            data.arscFile = arscFile;
            data.save();

            TableBlock reloaded = TableBlock.load(new ByteArrayInputStream(Files.readAllBytes(arscFile.toPath())));
            TypeBlock zhBlock = reloaded.listPackages().iterator().next()
                    .getSpecTypePair("string").getTypeBlock("-zh-rCN");
            assertNotNull(zhBlock);
            Entry cancel = zhBlock.getEntry("cancel_btn");
            assertNotNull(cancel);
            assertEquals("取消", cancel.getValueAsString());
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) f.delete();
            dir.delete();
        }
    }

    @Test
    public void generateDictionarySupportsDefaultAndBidirectionalPairs() throws Exception {
        TableBlock table = buildSampleTable();
        File dir = Files.createTempDirectory("arsc_gen_dict_").toFile();
        try {
            // [DEFAULT] + zh-rCN -> English to Chinese .mtd
            File mtdFile = ArscTranslationEngine.generateDictionaryFile(
                    table,
                    "com.example.demo",
                    "demo",
                    Arrays.asList("", "-zh-rCN"),
                    null,
                    dir,
                    ArscTranslationEngine.FORMAT_MTD);
            assertTrue(mtdFile.isFile());
            assertTrue(mtdFile.getName().endsWith(".mtd"));
            Map<String, String> mtdMap = SavedDictionaryHelper.parseFile(mtdFile);
            assertEquals("设置", mtdMap.get("Settings"));
            assertEquals("保存", mtdMap.get("Save"));

            // Reverse direction: zh-rCN -> ar in .json
            File jsonFile = ArscTranslationEngine.generateDictionaryFile(
                    table,
                    "com.example.demo",
                    "demo",
                    Arrays.asList("-zh-rCN", "-ar"),
                    "-zh-rCN",
                    dir,
                    ArscTranslationEngine.FORMAT_JSON);
            assertTrue(jsonFile.isFile());
            assertTrue(jsonFile.getName().endsWith(".json"));
            Map<String, String> jsonMap = SavedDictionaryHelper.parseFile(jsonFile);
            assertEquals("الإعدادات", jsonMap.get("设置"));

            // Single non-default config -> implicitly [DEFAULT] -> selected
            Map<String, String> singleMap = ArscTranslationEngine.buildDictionaryEntries(
                    table, null, Collections.singletonList("-ar"), null);
            assertEquals("الإعدادات", singleMap.get("Settings"));
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) f.delete();
            dir.delete();
        }
    }

    @Test
    public void qualifierLanguageMappingCoversCommonPatterns() {
        assertEquals("en", ArscTranslationEngine.toTranslationLanguageCode(""));
        assertEquals("ar", ArscTranslationEngine.toTranslationLanguageCode("-ar-rSA"));
        assertEquals("zh-CN", ArscTranslationEngine.toTranslationLanguageCode("-zh-rCN"));
        assertEquals("zh-TW", ArscTranslationEngine.toTranslationLanguageCode("-zh-rTW"));
        assertEquals("es", ArscTranslationEngine.toTranslationLanguageCode("-b+es+419"));
    }
}
