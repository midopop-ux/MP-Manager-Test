package io.github.abdurazaaqmohammed.ui.editor;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Source invariant for the compact editor toolbar status controls: the legacy
 * 48dp bottom status strip is gone from fragment_unified_editor.xml, and the
 * replacement toolbar controls in activity_editor.xml and dex_editor.xml stay
 * keyboard focusable.
 */
public class EditorStatusStripLayoutTest {

    private static final String UNIFIED_LAYOUT = "layout/fragment_unified_editor.xml";
    private static final String TEXT_EDITOR_LAYOUT = "layout/activity_editor.xml";
    private static final String DEX_EDITOR_LAYOUT = "layout/dex_editor.xml";

    /** Locates app/src/main/res whether tests run from the module or repo root. */
    private static Path layoutFile(String layout) {
        Path cwd = Paths.get("").toAbsolutePath();
        Path[] candidates = {
                cwd, cwd.resolve("app"),
                cwd.getParent() == null ? null : cwd.getParent().resolve("app")
        };
        for (Path candidate : candidates) {
            if (candidate != null) {
                Path file = candidate.resolve("src/main/res").resolve(layout);
                if (file.toFile().isFile()) {
                    return file;
                }
            }
        }
        throw new AssertionError(layout + " not found relative to " + cwd);
    }

    private static String readLayout(String layout) throws IOException {
        return new String(Files.readAllBytes(layoutFile(layout)), StandardCharsets.UTF_8);
    }

    /** Returns the opening tag carrying {@code @+id/<id>} (self-closing or not). */
    private static String blockForId(String xml, String layout, String id) {
        int idIndex = xml.indexOf("@+id/" + id);
        assertTrue("No @+id/" + id + " found in " + layout, idIndex >= 0);
        int start = xml.lastIndexOf('<', idIndex);
        int end = xml.indexOf('>', idIndex);
        assertTrue("Unterminated element for @+id/" + id + " in " + layout,
                start >= 0 && end > idIndex);
        return xml.substring(start, end + 1);
    }

    @Test
    public void statusControlsLiveInToolbarsAndAreFocusable() throws IOException {
        String unifiedXml = readLayout(UNIFIED_LAYOUT);
        assertFalse("editor_status_strip should be removed from " + UNIFIED_LAYOUT,
                unifiedXml.contains("@+id/editor_status_strip"));

        String textXml = readLayout(TEXT_EDITOR_LAYOUT);
        for (String id : new String[]{"status_cursor_btn", "status_eol_btn", "status_charset_btn"}) {
            String control = blockForId(textXml, TEXT_EDITOR_LAYOUT, id);
            assertTrue(id + " must be keyboard focusable in " + TEXT_EDITOR_LAYOUT + ", block: " + control,
                    control.contains("android:focusable=\"true\""));
        }

        String dexXml = readLayout(DEX_EDITOR_LAYOUT);
        for (String id : new String[]{"status_cursor_btn", "status_eol_btn"}) {
            String control = blockForId(dexXml, DEX_EDITOR_LAYOUT, id);
            assertTrue(id + " must be keyboard focusable in " + DEX_EDITOR_LAYOUT + ", block: " + control,
                    control.contains("android:focusable=\"true\""));
        }
    }
}
