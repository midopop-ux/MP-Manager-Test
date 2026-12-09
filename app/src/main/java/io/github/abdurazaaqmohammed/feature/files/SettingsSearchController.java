package io.github.abdurazaaqmohammed.feature.files;

import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import io.github.abdurazaaqmohammed.MPManager.R;

/**
 * Filters {@code settings_sections_content} live by query across either a single
 * unified container or tabbed page containers while preserving conditionally-hidden
 * sub-panels (e.g. root/Shizuku groups) on reset.
 */
public final class SettingsSearchController {

    public interface Listener {
        void onFilterApplied(String query, int totalMatches, int[] matchesByContainer);
    }

    private static final String TAG_SECTION = "settings_section";
    private static final String TAG_SECTION_HEADER = "section_header";
    private static final String TAG_CARD_HEADER = "card_header";
    private static final String TAG_CARD_ATOMIC = "card_atomic";
    private static final String TAG_SETTING_ITEM = "setting_item";

    private final List<ViewGroup> containers;
    @Nullable private final List<String> fallbackTitles;
    @Nullable private final View emptyView;
    @Nullable private final TextView countView;
    @Nullable private final NestedScrollView scrollView;
    @Nullable private final Listener listener;
    private final Set<View> hiddenBySearch = new LinkedHashSet<>();
    private String lastQuery = "";

    public SettingsSearchController(ViewGroup sectionsContainer,
                                    @Nullable View emptyView,
                                    @Nullable TextView countView,
                                    @Nullable NestedScrollView scrollView) {
        this(Collections.singletonList(sectionsContainer), null, emptyView, countView, scrollView, null);
    }

    public SettingsSearchController(List<ViewGroup> containers,
                                    @Nullable List<String> fallbackTitles,
                                    @Nullable View emptyView,
                                    @Nullable TextView countView,
                                    @Nullable NestedScrollView scrollView,
                                    @Nullable Listener listener) {
        this.containers = containers != null ? containers : Collections.emptyList();
        this.fallbackTitles = fallbackTitles;
        this.emptyView = emptyView;
        this.countView = countView;
        this.scrollView = scrollView;
        this.listener = listener;
    }

    public boolean isActive() {
        return !lastQuery.isEmpty();
    }

    public void filter(@Nullable String rawQuery) {
        restoreHidden();
        String trimmed = rawQuery == null ? "" : rawQuery.trim();
        lastQuery = trimmed;
        int[] counts = new int[containers.size()];
        if (trimmed.isEmpty()) {
            updateCount(0, false);
            if (listener != null) {
                listener.onFilterApplied("", 0, counts);
            } else if (emptyView != null) {
                emptyView.setVisibility(View.GONE);
            }
            return;
        }

        int totalMatched = 0;
        for (int idx = 0; idx < containers.size(); idx++) {
            ViewGroup container = containers.get(idx);
            if (container == null) continue;
            String fallback = (fallbackTitles != null && idx < fallbackTitles.size())
                    ? fallbackTitles.get(idx) : "";
            int containerMatches = filterContainer(container, fallback, trimmed);
            counts[idx] = containerMatches;
            totalMatched += containerMatches;
        }

        updateCount(totalMatched, true);
        if (listener != null) {
            listener.onFilterApplied(trimmed, totalMatched, counts);
        } else if (emptyView != null) {
            emptyView.setVisibility(totalMatched == 0 ? View.VISIBLE : View.GONE);
        }
        if (scrollView != null) {
            scrollView.scrollTo(0, 0);
        }
    }

    private int filterContainer(ViewGroup sectionsContainer, String fallbackTitle, String query) {
        int matchedItems = 0;
        for (int i = 0; i < sectionsContainer.getChildCount(); i++) {
            View section = sectionsContainer.getChildAt(i);
            if (!TAG_SECTION.equals(section.getTag()) || !(section instanceof ViewGroup sectionGroup)) {
                continue;
            }
            if (sectionGroup.getVisibility() == View.GONE) continue;

            String sectionTitle = findTaggedText(sectionGroup, TAG_SECTION_HEADER);
            if (sectionTitle.trim().isEmpty() && fallbackTitle != null) {
                sectionTitle = fallbackTitle;
            }
            boolean sectionMatches = SettingsSearchHelper.matches(sectionTitle, query);
            int visibleChildren = 0;

            for (int j = 0; j < sectionGroup.getChildCount(); j++) {
                View child = sectionGroup.getChildAt(j);
                if (TAG_SECTION_HEADER.equals(child.getTag())) continue;
                if (child.getVisibility() == View.GONE) continue;
                if (child.getId() == R.id.settingsRoot && child instanceof ViewGroup host
                        && host.getChildCount() == 0) {
                    continue;
                }

                int matchesInCard = filterCardOrButton(child, sectionTitle, sectionMatches, query);
                if (matchesInCard > 0) {
                    visibleChildren++;
                    matchedItems += matchesInCard;
                } else {
                    hideView(child);
                }
            }

            if (visibleChildren == 0) {
                hideView(sectionGroup);
            }
        }
        return matchedItems;
    }

    public void reapply() {
        if (!lastQuery.isEmpty()) {
            filter(lastQuery);
        }
    }

    private int filterCardOrButton(View card, String sectionTitle, boolean sectionMatches, String query) {
        if (TAG_CARD_ATOMIC.equals(card.getTag()) || !(card instanceof ViewGroup)) {
            StringBuilder sb = new StringBuilder(sectionTitle).append(' ');
            collectVisibleText(card, sb);
            return (sectionMatches || SettingsSearchHelper.matches(sb.toString(), query)) ? 1 : 0;
        }

        String cardTitle = findTaggedText(card, TAG_CARD_HEADER);
        boolean cardHeaderMatches = sectionMatches
                || SettingsSearchHelper.matches(sectionTitle + " " + cardTitle, query);
        List<View> items = new ArrayList<>();
        collectTaggedViews(card, TAG_SETTING_ITEM, items);

        if (items.isEmpty()) {
            StringBuilder sb = new StringBuilder(sectionTitle).append(' ');
            collectVisibleText(card, sb);
            return (sectionMatches || SettingsSearchHelper.matches(sb.toString(), query)) ? 1 : 0;
        }

        int matchedRows = 0;
        for (View item : items) {
            if (item.getVisibility() == View.GONE) continue;
            if (cardHeaderMatches) {
                matchedRows++;
                continue;
            }
            StringBuilder sb = new StringBuilder(sectionTitle).append(' ').append(cardTitle).append(' ');
            collectVisibleText(item, sb);
            if (SettingsSearchHelper.matches(sb.toString(), query)) {
                matchedRows++;
            } else {
                hideView(item);
            }
        }
        return matchedRows;
    }

    private void hideView(View v) {
        if (v.getVisibility() != View.GONE) {
            hiddenBySearch.add(v);
            v.setVisibility(View.GONE);
        }
    }

    private void restoreHidden() {
        for (View v : hiddenBySearch) {
            v.setVisibility(View.VISIBLE);
        }
        hiddenBySearch.clear();
    }

    private void updateCount(int count, boolean activeQuery) {
        if (countView != null) {
            if (activeQuery && count > 0) {
                countView.setText(String.valueOf(count));
                countView.setVisibility(View.VISIBLE);
            } else {
                countView.setVisibility(View.GONE);
            }
        }
    }

    private static String findTaggedText(View root, String tag) {
        List<View> found = new ArrayList<>();
        collectTaggedViews(root, tag, found);
        if (found.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (View v : found) {
            collectVisibleText(v, sb);
        }
        return sb.toString();
    }

    private static void collectTaggedViews(View v, String tag, List<View> out) {
        if (tag.equals(v.getTag())) {
            out.add(v);
            return;
        }
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectTaggedViews(vg.getChildAt(i), tag, out);
            }
        }
    }

    private static void collectVisibleText(View v, StringBuilder sb) {
        if (v == null || v.getVisibility() == View.GONE || v.getId() == R.id.fileSizePreview) return;
        if (v instanceof TextInputLayout til) {
            CharSequence hint = til.getHint();
            if (!TextUtils.isEmpty(hint)) {
                sb.append(' ').append(hint);
            }
            CharSequence helper = til.getHelperText();
            if (!TextUtils.isEmpty(helper)) {
                sb.append(' ').append(helper);
            }
            EditText edit = til.getEditText();
            if (edit != null) {
                int variation = edit.getInputType() & InputType.TYPE_MASK_VARIATION;
                boolean isPassword = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                        || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                        || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
                if (!isPassword && !TextUtils.isEmpty(edit.getText())) {
                    sb.append(' ').append(edit.getText());
                }
                if (!TextUtils.isEmpty(edit.getHint())) {
                    sb.append(' ').append(edit.getHint());
                }
            }
            // Skip Material's internal end/start icons ("Show dropdown menu", etc.).
            return;
        }
        if (v instanceof TextView tv) {
            CharSequence text = tv.getText();
            if (!TextUtils.isEmpty(text)) {
                sb.append(' ').append(text);
            } else if (v instanceof MaterialButton) {
                CharSequence cd = v.getContentDescription();
                if (!TextUtils.isEmpty(cd)) {
                    sb.append(' ').append(cd);
                }
            }
            CharSequence hint = tv.getHint();
            if (!TextUtils.isEmpty(hint)) {
                sb.append(' ').append(hint);
            }
        }
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectVisibleText(vg.getChildAt(i), sb);
            }
        }
    }
}
