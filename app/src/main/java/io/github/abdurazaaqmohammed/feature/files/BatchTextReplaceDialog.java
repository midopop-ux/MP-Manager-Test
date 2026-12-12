package io.github.abdurazaaqmohammed.feature.files;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.PreferenceManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.domain.files.ZipEntryInfo;
import io.github.abdurazaaqmohammed.feature.apk.ApkIconHelper;
import io.github.abdurazaaqmohammed.feature.apk.SignWrapper;
import io.github.abdurazaaqmohammed.ui.UiFields;
import io.github.abdurazaaqmohammed.ui.common.base.BaseDialog;
import io.github.abdurazaaqmohammed.ui.common.util.DialogUtil;
import io.github.abdurazaaqmohammed.ui.main.MainActivity;
import io.github.abdurazaaqmohammed.ui.main.MainFilesArrayAdapter;
import io.github.abdurazaaqmohammed.util.io.ProgressManager;
import io.github.abdurazaaqmohammed.util.io.RenameUtil;
import io.github.abdurazaaqmohammed.util.io.SafFs;
import io.github.abdurazaaqmohammed.util.io.TransferControl;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;
import io.github.codehasan.colorpicker.extensions.Extensions;

/**
 * Dialog for batch find/replace across the current folder (optionally
 * recursive) or the current zip-family archive, with two-phase preview/confirm
 * and optional APK re-signing + outer archive write-back.
 */
public final class BatchTextReplaceDialog {

    private BatchTextReplaceDialog() {
    }

    public static void show(MainActivity activity) {
        boolean isPane1 = activity.lastPaneSelected == 1;
        RecyclerView pane = activity.getCurrentPane();
        RecyclerView.Adapter<?> adapter = pane != null ? pane.getAdapter() : null;
        if (!(adapter instanceof MainFilesArrayAdapter mfa)) {
            Extensions.showMessage(activity, R.string.batch_replace_no_target);
            return;
        }
        File archive = null;
        String zipSubPath = null;
        File folder = null;
        if (mfa.isInZip) {
            if (!mfa.archiveMutable) {
                Extensions.showMessage(activity, R.string.archive_not_editable);
                return;
            }
            if (mfa.values != null && mfa.values.length > 0
                    && mfa.values[0] instanceof ZipEntryInfo info) {
                archive = info.getZipFile();
                zipSubPath = mfa.currentZipPath;
            }
            if (archive == null) {
                Extensions.showMessage(activity, R.string.batch_replace_no_target);
                return;
            }
        } else {
            folder = isPane1 ? activity.pane1Folder : activity.pane2Folder;
            if (folder == null || SafFs.isSaf(folder)) {
                Extensions.showMessage(activity, R.string.batch_replace_no_target);
                return;
            }
        }

        final File targetArchive = archive;
        final File targetFolder = folder;
        final String currentZipPath = zipSubPath;
        final boolean inArchive = archive != null;
        final boolean isApk = inArchive && ApkIconHelper.isApkArchiveName(archive.getName());

        MaterialAlertDialogBuilder builder = BaseDialog.builder(activity);
        Context context = builder.getContext();

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(context, 16);
        root.setPadding(pad, dp(context, 8), pad, 0);

        TextView targetView = new TextView(context);
        targetView.setTextSize(12);
        String path = inArchive ? archive.getAbsolutePath() : folder.getAbsolutePath();
        targetView.setText(context.getString(
                inArchive ? R.string.batch_replace_target_archive
                        : R.string.batch_replace_target_folder, path));
        root.addView(targetView);

        TextInputLayout findBox = UiFields.box(context, context.getString(R.string.batch_replace_find));
        EditText findInput = UiFields.field(findBox, InputType.TYPE_CLASS_TEXT);
        root.addView(findBox);

        TextInputLayout replaceBox = UiFields.box(context, context.getString(R.string.batch_replace_with));
        EditText replaceInput = UiFields.field(replaceBox, InputType.TYPE_CLASS_TEXT);
        root.addView(replaceBox);

        MaterialCheckBox regexCheck = new MaterialCheckBox(context);
        regexCheck.setText(R.string.regex);
        root.addView(regexCheck);

        MaterialCheckBox caseCheck = new MaterialCheckBox(context);
        caseCheck.setText(R.string.match_case);
        root.addView(caseCheck);

        MaterialCheckBox subfoldersCheck = new MaterialCheckBox(context);
        subfoldersCheck.setText(R.string.batch_replace_subfolders);
        subfoldersCheck.setChecked(true);
        root.addView(subfoldersCheck);

        SharedPreferences settings = PreferenceManager.getDefaultSharedPreferences(activity);
        final boolean[] sign = {isApk && settings.getBoolean("autosign", true)};
        if (isApk) {
            View signRow = LayoutInflater.from(context).inflate(R.layout.dialog_sign_option, root, false);
            MaterialCheckBox autosign = signRow.findViewById(R.id.autosign);
            autosign.setChecked(sign[0]);
            autosign.setOnCheckedChangeListener((buttonView, isChecked) -> {
                sign[0] = isChecked;
                settings.edit().putBoolean("autosign", isChecked).apply();
            });
            root.addView(signRow);
        } else if (inArchive) {
            TextView note = new TextView(context);
            note.setTextSize(12);
            note.setText(R.string.batch_replace_archive_note);
            note.setPadding(0, dp(context, 4), 0, 0);
            root.addView(note);
        }

        AlertDialog dialog = DialogUtil.showHorizontal(builder
                .setTitle(R.string.batch_replace)
                .setView(root)
                .setPositiveButton(R.string.batch_replace_apply, null)
                .setNegativeButton(android.R.string.cancel, null));

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            findBox.setError(null);
            String find = text(findInput);
            String replacement = text(replaceInput);
            if (find.isEmpty()) {
                findBox.setError(context.getString(R.string.batch_replace_empty_find));
                return;
            }
            boolean regex = regexCheck.isChecked();
            if (regex) {
                try {
                    BatchTextReplaceEngine.buildPattern(find, true, caseCheck.isChecked());
                } catch (Exception e) {
                    findBox.setError(context.getString(R.string.invalid_regex));
                    return;
                }
            }
            boolean matchCase = caseCheck.isChecked();
            boolean subfolders = subfoldersCheck.isChecked();

            ProgressManager pm = new ProgressManager(activity, true)
                    .setOperation(R.string.batch_replace_scanning)
                    .setControllable(true)
                    .setConfirmCancel(false)
                    .show();
            TransferControl control = pm.control();
            AppExecutors.io().execute(() -> {
                BatchTextReplaceEngine.Outcome outcome;
                try {
                    outcome = scan(targetArchive, targetFolder, find, replacement, regex,
                            matchCase, subfolders, control, pm);
                } finally {
                    pm.onFinished();
                    pm.dismiss();
                }
                final BatchTextReplaceEngine.Outcome counted = outcome;
                AppExecutors.runOnUiIfAlive(activity, () -> {
                    if (control.isCancelled()) {
                        Extensions.showMessage(activity, R.string.batch_replace_cancelled);
                        return;
                    }
                    if (counted.error() != null) {
                        Extensions.showMessage(activity, counted.error());
                        return;
                    }
                    if (counted.occurrences() == 0) {
                        Extensions.showMessage(activity, R.string.batch_replace_no_matches);
                        return;
                    }
                    if (counted.filesChanged() == 0) {
                        Extensions.showMessage(activity, R.string.batch_replace_no_change);
                        return;
                    }
                    DialogUtil.showHorizontal(BaseDialog.builder(activity)
                            .setTitle(R.string.batch_replace_confirm_title)
                            .setMessage(activity.getString(R.string.batch_replace_confirm,
                                    counted.occurrences(), counted.filesChanged()))
                            .setPositiveButton(R.string.batch_replace_apply, (d2, w2) -> {
                                dialog.dismiss();
                                if (inArchive && sign[0]) {
                                    SignWrapper.requireAuth(activity, sw -> runApply(
                                            activity, targetArchive, targetFolder, currentZipPath,
                                            find, replacement, regex, matchCase, subfolders,
                                            isPane1, sw));
                                } else {
                                    runApply(activity, targetArchive, targetFolder, currentZipPath,
                                            find, replacement, regex, matchCase, subfolders,
                                            isPane1, null);
                                }
                            })
                            .setNegativeButton(android.R.string.cancel, null));
                });
            });
        });
    }

    private static BatchTextReplaceEngine.Outcome scan(File archive, File folder, String find,
            String replacement, boolean regex, boolean matchCase, boolean subfolders,
            TransferControl control, ProgressManager pm) {
        BatchTextReplaceEngine.Progress progress = makeProgress(control, pm);
        return archive != null
                ? BatchTextReplaceEngine.runArchive(archive, find, replacement, regex,
                        matchCase, subfolders, false, progress)
                : BatchTextReplaceEngine.runFolder(folder, find, replacement, regex,
                        matchCase, subfolders, false, progress);
    }

    private static void runApply(MainActivity activity, @Nullable File archive,
            @Nullable File folder, @Nullable String currentZipPath, String find,
            String replacement, boolean regex, boolean matchCase, boolean subfolders,
            boolean isPane1, @Nullable SignWrapper signWrapper) {
        ProgressManager pm = new ProgressManager(activity, true)
                .setOperation(R.string.batch_replace)
                .setControllable(true)
                .setConfirmCancel(false)
                .show();
        TransferControl control = pm.control();
        AppExecutors.io().execute(() -> {
            BatchTextReplaceEngine.Outcome outcome;
            try {
                BatchTextReplaceEngine.Progress progress = makeProgress(control, pm);
                outcome = archive != null
                        ? BatchTextReplaceEngine.runArchive(archive, find, replacement, regex,
                                matchCase, subfolders, true, progress)
                        : BatchTextReplaceEngine.runFolder(folder, find, replacement, regex,
                                matchCase, subfolders, true, progress);
            } finally {
                pm.onFinished();
                pm.dismiss();
            }
            final BatchTextReplaceEngine.Outcome applied = outcome;
            AppExecutors.runOnUiIfAlive(activity, () -> {
                if (control.isCancelled()) {
                    Extensions.showMessage(activity, R.string.batch_replace_cancelled);
                    return;
                }
                if (applied.error() != null) {
                    Extensions.showMessage(activity, applied.error());
                    return;
                }
                Extensions.showMessage(activity, activity.getString(R.string.batch_replace_done,
                        applied.occurrences(), applied.filesChanged()));
                if (archive != null && applied.filesChanged() > 0 && signWrapper != null) {
                    RenameUtil.signArchiveAfterEdit(activity, archive, signWrapper,
                            currentZipPath, isPane1,
                            () -> activity.offerOuterUpdate(archive, isPane1));
                    return;
                }
                try {
                    activity.reloadPane(isPane1, true);
                } catch (Exception ignored) {
                }
                if (archive != null && applied.filesChanged() > 0) {
                    activity.offerOuterUpdate(archive, isPane1);
                }
            });
        });
    }

    private static BatchTextReplaceEngine.Progress makeProgress(TransferControl control, ProgressManager pm) {
        return new BatchTextReplaceEngine.Progress() {
            @Override
            public void onFile(File file, int scanned) {
                pm.setText(file.getAbsolutePath());
                pm.setItems(scanned, 0);
            }

            @Override
            public void onEntry(File archiveFile, String entryName, int scanned) {
                pm.setText(entryName);
                pm.setItems(scanned, 0);
            }

            @Override
            public boolean isCancelled() {
                return control.isCancelled();
            }

            @Override
            public void checkpoint() {
                control.checkpoint();
            }
        };
    }

    private static String text(EditText edit) {
        return edit.getText() != null ? edit.getText().toString() : "";
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
