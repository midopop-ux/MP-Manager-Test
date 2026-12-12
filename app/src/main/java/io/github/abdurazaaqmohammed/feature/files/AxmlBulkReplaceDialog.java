package io.github.abdurazaaqmohammed.feature.files;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.PreferenceManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.MaterialAutoCompleteTextView;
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
import io.github.abdurazaaqmohammed.util.io.TransferControl;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;
import io.github.codehasan.colorpicker.extensions.Extensions;

/**
 * Dialog for bulk find/replace across all binary AXML entries of the current
 * archive, with two-phase preview/confirm and optional APK re-signing + outer
 * archive write-back.
 */
public final class AxmlBulkReplaceDialog {

    private AxmlBulkReplaceDialog() {
    }

    private static final AxmlBulkReplaceEngine.Mode[] MODES = {
            AxmlBulkReplaceEngine.Mode.TEXT,
            AxmlBulkReplaceEngine.Mode.STRING,
            AxmlBulkReplaceEngine.Mode.RES_ID,
            AxmlBulkReplaceEngine.Mode.COLOR
    };

    public static void show(MainActivity activity) {
        boolean isPane1 = activity.lastPaneSelected == 1;
        RecyclerView pane = activity.getCurrentPane();
        RecyclerView.Adapter<?> adapter = pane != null ? pane.getAdapter() : null;
        File archive = null;
        String zipSubPath = null;
        if (adapter instanceof MainFilesArrayAdapter mfa && mfa.isInZip) {
            if (!mfa.archiveMutable) {
                Extensions.showMessage(activity, R.string.archive_not_editable);
                return;
            }
            if (mfa.values != null && mfa.values.length > 0
                    && mfa.values[0] instanceof ZipEntryInfo info) {
                archive = info.getZipFile();
                zipSubPath = mfa.currentZipPath;
            }
        }
        if (archive == null) {
            Extensions.showMessage(activity, R.string.axml_replace_no_target);
            return;
        }
        final File targetArchive = archive;
        final String currentZipPath = zipSubPath;
        final boolean isApk = ApkIconHelper.isApkArchiveName(archive.getName());

        MaterialAlertDialogBuilder builder = BaseDialog.builder(activity);
        Context context = builder.getContext();

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(context, 16);
        root.setPadding(pad, dp(context, 8), pad, 0);

        TextView targetView = new TextView(context);
        targetView.setTextSize(12);
        targetView.setText(context.getString(R.string.axml_replace_target,
                archive.getAbsolutePath()));
        root.addView(targetView);

        TextInputLayout modeLayout = UiFields.dropdownBox(context,
                context.getString(R.string.axml_replace_mode));
        final String[] modeLabels = {
                context.getString(R.string.axml_replace_mode_text),
                context.getString(R.string.axml_replace_mode_string),
                context.getString(R.string.axml_replace_mode_res_id),
                context.getString(R.string.axml_replace_mode_color)
        };
        MaterialAutoCompleteTextView modeView = new MaterialAutoCompleteTextView(modeLayout.getContext());
        UiFields.ensureInputPadding(modeView);
        modeView.setInputType(InputType.TYPE_NULL);
        modeView.setAdapter(new ArrayAdapter<>(context, android.R.layout.simple_list_item_1, modeLabels));
        modeView.setText(modeLabels[0], false);
        modeView.setOnClickListener(v -> modeView.showDropDown());
        modeView.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) modeView.showDropDown();
        });
        modeLayout.addView(modeView);
        root.addView(modeLayout);

        TextInputLayout findBox = UiFields.box(context, context.getString(R.string.axml_replace_find));
        EditText findInput = UiFields.field(findBox, InputType.TYPE_CLASS_TEXT);
        root.addView(findBox);

        TextInputLayout replaceBox = UiFields.box(context, context.getString(R.string.axml_replace_with));
        EditText replaceInput = UiFields.field(replaceBox, InputType.TYPE_CLASS_TEXT);
        root.addView(replaceBox);

        TextView modeHelp = new TextView(context);
        modeHelp.setTextSize(12);
        modeHelp.setText(R.string.axml_replace_mode_text_help);
        root.addView(modeHelp);

        MaterialCheckBox regexCheck = new MaterialCheckBox(context);
        regexCheck.setText(R.string.regex);
        root.addView(regexCheck);

        MaterialCheckBox caseCheck = new MaterialCheckBox(context);
        caseCheck.setText(R.string.match_case);
        root.addView(caseCheck);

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
        }

        final int[] mode = {0};
        modeView.setOnItemClickListener((parent, view, position, id) -> {
            mode[0] = position;
            int help = position == 0 ? R.string.axml_replace_mode_text_help
                    : position == 1 ? R.string.axml_replace_mode_string_help
                    : position == 2 ? R.string.axml_replace_mode_res_id_help
                    : R.string.axml_replace_mode_color_help;
            modeHelp.setText(help);
            boolean structural = position == 2 || position == 3;
            findBox.setHint(position == 2 ? context.getString(R.string.axml_replace_find_res_id)
                    : position == 3 ? context.getString(R.string.axml_replace_find_color)
                    : context.getString(R.string.axml_replace_find));
            replaceBox.setHint(position == 2 ? context.getString(R.string.axml_replace_with_res_id)
                    : position == 3 ? context.getString(R.string.axml_replace_with_color)
                    : context.getString(R.string.axml_replace_with));
            regexCheck.setVisibility(structural ? View.GONE : View.VISIBLE);
            caseCheck.setVisibility(structural ? View.GONE : View.VISIBLE);
        });

        AlertDialog dialog = DialogUtil.showHorizontal(builder
                .setTitle(R.string.axml_replace)
                .setView(root)
                .setPositiveButton(R.string.axml_replace_apply, null)
                .setNegativeButton(android.R.string.cancel, null));

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            findBox.setError(null);
            replaceBox.setError(null);
            String find = text(findInput);
            String replacement = text(replaceInput);
            if (find.isEmpty()) {
                findBox.setError(context.getString(R.string.axml_replace_empty_find));
                return;
            }
            AxmlBulkReplaceEngine.Mode selected = MODES[mode[0]];
            if (selected == AxmlBulkReplaceEngine.Mode.RES_ID) {
                if (AxmlBulkReplaceEngine.parseResourceId(find) == null) {
                    findBox.setError(context.getString(R.string.axml_replace_invalid_res_id));
                    return;
                }
                if (AxmlBulkReplaceEngine.parseResourceId(replacement) == null) {
                    replaceBox.setError(context.getString(R.string.axml_replace_invalid_res_id));
                    return;
                }
            } else if (selected == AxmlBulkReplaceEngine.Mode.COLOR) {
                if (AxmlBulkReplaceEngine.parseColor(find) == null) {
                    findBox.setError(context.getString(R.string.axml_replace_invalid_color));
                    return;
                }
                if (AxmlBulkReplaceEngine.parseColor(replacement) == null) {
                    replaceBox.setError(context.getString(R.string.axml_replace_invalid_color));
                    return;
                }
            } else if (regexCheck.isChecked()) {
                try {
                    BatchTextReplaceEngine.buildPattern(find, true, caseCheck.isChecked());
                } catch (Exception e) {
                    findBox.setError(context.getString(R.string.invalid_regex));
                    return;
                }
            }
            boolean matchCase = selected != AxmlBulkReplaceEngine.Mode.RES_ID
                    && selected != AxmlBulkReplaceEngine.Mode.COLOR
                    && caseCheck.isChecked();
            boolean regex = selected != AxmlBulkReplaceEngine.Mode.RES_ID
                    && selected != AxmlBulkReplaceEngine.Mode.COLOR
                    && regexCheck.isChecked();
            AxmlBulkReplaceEngine.Options options = new AxmlBulkReplaceEngine.Options(
                    selected, find, replacement, regex, matchCase);

            ProgressManager pm = new ProgressManager(activity, true)
                    .setOperation(R.string.axml_replace_scanning)
                    .setControllable(true)
                    .setConfirmCancel(false)
                    .show();
            TransferControl control = pm.control();
            AppExecutors.io().execute(() -> {
                AxmlBulkReplaceEngine.Outcome outcome;
                try {
                    outcome = AxmlBulkReplaceEngine.run(targetArchive, options,
                            false, progress(pm, control));
                } finally {
                    pm.onFinished();
                    pm.dismiss();
                }
                final AxmlBulkReplaceEngine.Outcome counted = outcome;
                AppExecutors.runOnUiIfAlive(activity, () -> {
                    if (control.isCancelled()) {
                        Extensions.showMessage(activity, R.string.axml_replace_cancelled);
                        return;
                    }
                    if (counted.error() != null) {
                        Extensions.showMessage(activity, counted.error());
                        return;
                    }
                    if (counted.replacements() == 0) {
                        Extensions.showMessage(activity, R.string.axml_replace_no_matches);
                        return;
                    }
                    if (counted.filesChanged() == 0) {
                        Extensions.showMessage(activity, R.string.axml_replace_no_change);
                        return;
                    }
                    DialogUtil.showHorizontal(BaseDialog.builder(activity)
                            .setTitle(R.string.axml_replace_confirm_title)
                            .setMessage(activity.getString(R.string.axml_replace_confirm,
                                    counted.replacements(), counted.filesChanged()))
                            .setPositiveButton(R.string.axml_replace_apply, (d2, w2) -> {
                                dialog.dismiss();
                                if (isApk && sign[0]) {
                                    SignWrapper.requireAuth(activity, sw -> runApply(
                                            activity, targetArchive, currentZipPath,
                                            options, isPane1, sw));
                                } else {
                                    runApply(activity, targetArchive, currentZipPath,
                                            options, isPane1, null);
                                }
                            })
                            .setNegativeButton(android.R.string.cancel, null));
                });
            });
        });
    }

    private static void runApply(MainActivity activity, File archive,
            @Nullable String currentZipPath, AxmlBulkReplaceEngine.Options options,
            boolean isPane1, @Nullable SignWrapper signWrapper) {
        ProgressManager pm = new ProgressManager(activity, true)
                .setOperation(R.string.axml_replace)
                .setControllable(true)
                .setConfirmCancel(false)
                .show();
        TransferControl control = pm.control();
        AppExecutors.io().execute(() -> {
            AxmlBulkReplaceEngine.Outcome outcome;
            try {
                outcome = AxmlBulkReplaceEngine.run(archive, options, true,
                        progress(pm, control));
            } finally {
                pm.onFinished();
                pm.dismiss();
            }
            final AxmlBulkReplaceEngine.Outcome applied = outcome;
            AppExecutors.runOnUiIfAlive(activity, () -> {
                if (control.isCancelled()) {
                    Extensions.showMessage(activity, R.string.axml_replace_cancelled);
                    return;
                }
                if (applied.error() != null) {
                    Extensions.showMessage(activity, applied.error());
                    return;
                }
                Extensions.showMessage(activity, activity.getString(R.string.axml_replace_done,
                        applied.replacements(), applied.filesChanged()));
                if (applied.filesChanged() > 0 && signWrapper != null) {
                    RenameUtil.signArchiveAfterEdit(activity, archive, signWrapper,
                            currentZipPath, isPane1,
                            () -> activity.offerOuterUpdate(archive, isPane1));
                    return;
                }
                try {
                    activity.reloadPane(isPane1, true);
                } catch (Exception ignored) {
                }
                if (applied.filesChanged() > 0) {
                    activity.offerOuterUpdate(archive, isPane1);
                }
            });
        });
    }

    private static AxmlBulkReplaceEngine.Progress progress(ProgressManager pm, TransferControl control) {
        return new AxmlBulkReplaceEngine.Progress() {
            @Override
            public void onFile(String entryName, int scanned) {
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
