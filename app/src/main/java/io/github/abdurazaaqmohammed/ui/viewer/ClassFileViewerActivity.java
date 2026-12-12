package io.github.abdurazaaqmohammed.ui.viewer;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.MenuItem;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.google.android.material.appbar.MaterialToolbar;

import java.io.File;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.feature.jasm.ClassFileInfo;
import io.github.abdurazaaqmohammed.feature.jasm.ClassFileParser;
import io.github.abdurazaaqmohammed.ui.common.base.BaseActivity;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;

/**
 * Read-only viewer for a single JVM {@code .class} file: package and access
 * information plus the field and method tables, rendered as plain text. This
 * is the browsing half of Jasm; the ASM-backed editor will open from the same
 * entry point.
 */
public class ClassFileViewerActivity extends BaseActivity {

    public static final String EXTRA_PATH = "class_file_path";
    public static final String EXTRA_LABEL = "class_file_label";

    /** Bounds selectable layout; clipboard has a smaller independent IPC cap. */
    static final int MAX_DISPLAY_CHARS = 512_000;

    private TextView content;
    private String displayText = "";
    private String filePath;
    private String fileLabel;
    private long loadedModified = -1L;
    private long loadedLength = -1L;
    private boolean pendingReload;

    public static Intent intent(Context context, File file, @Nullable String label) {
        Intent intent = new Intent(context, ClassFileViewerActivity.class);
        intent.putExtra(EXTRA_PATH, file == null ? null : file.getAbsolutePath());
        intent.putExtra(EXTRA_LABEL, label);
        return intent;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_class_file_viewer);

        MaterialToolbar toolbar = findViewById(R.id.classFileToolbar);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationContentDescription(R.string.close);
        toolbar.setNavigationOnClickListener(v -> finish());
        toolbar.inflateMenu(R.menu.menu_class_viewer);
        toolbar.setOnMenuItemClickListener(this::onToolbarAction);

        content = findViewById(R.id.classFileContent);

        String path = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_PATH);
        String label = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_LABEL);
        if (label == null || label.isEmpty()) {
            label = path == null ? getString(R.string.class_viewer) : new File(path).getName();
        }
        filePath = path;
        fileLabel = label;
        toolbar.setTitle(label);
        content.setText(R.string.class_file_loading);
        parseAsync(path);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (filePath == null) return;
        if (pendingReload) {
            pendingReload = false;
            parseAsync(filePath);
            return;
        }
        if (loadedModified >= 0) {
            File target = new File(filePath);
            if (target.isFile() && (target.lastModified() != loadedModified || target.length() != loadedLength)) {
                parseAsync(filePath);
            }
        }
    }

    private boolean onToolbarAction(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_bytecode_class) {
            if (filePath != null) {
                startActivity(BytecodeViewerActivity.intent(
                        this, new File(filePath), fileLabel));
            }
            return true;
        }
        if (id == R.id.action_edit_class) {
            if (filePath == null) return false;
            pendingReload = true;
            startActivity(ClassMethodEditActivity.intent(this, new File(filePath), fileLabel));
            return true;
        }
        if (id == R.id.action_edit_flags_class) {
            if (filePath == null) return false;
            pendingReload = true;
            startActivity(ClassAccessEditActivity.intent(this, new File(filePath), fileLabel));
            return true;
        }
        if (id == R.id.action_edit_annotations_class) {
            if (filePath == null) return false;
            pendingReload = true;
            startActivity(ClassAnnotationEditActivity.intent(this, new File(filePath), fileLabel));
            return true;
        }
        if (id == R.id.action_copy_class) {
            ClassTextActions.copy(this, getString(R.string.class_viewer), displayText);
            return true;
        }
        if (id == R.id.action_share_class) {
            ClassTextActions.share(this, getString(R.string.class_viewer), displayText);
            return true;
        }
        return false;
    }

    /** Bounds the single selectable TextView and clipboard/share payloads. */
    String capForDisplay(String text) {
        if (text == null || text.length() <= MAX_DISPLAY_CHARS) return text == null ? "" : text;
        return text.substring(0, MAX_DISPLAY_CHARS) + "\n"
                + getString(R.string.class_file_text_truncated);
    }

    private void parseAsync(@Nullable String path) {
        if (path == null) {
            content.setText(getString(R.string.class_file_unreadable,
                    getString(R.string.cannot_open_item)));
            return;
        }
        File target = new File(path);
        AppExecutors.io().execute(() -> {
            long mod = target.lastModified();
            long len = target.length();
            String text;
            try {
                ClassFileInfo info = ClassFileParser.parse(target);
                text = info.toDisplayText();
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.toString() : e.getMessage();
                text = getString(R.string.class_file_unreadable, message);
            }
            String finalText = text;
            AppExecutors.runOnUiIfAlive(this, () -> {
                loadedModified = mod;
                loadedLength = len;
                displayText = capForDisplay(finalText);
                content.setText(displayText);
            });
        });
    }
}
