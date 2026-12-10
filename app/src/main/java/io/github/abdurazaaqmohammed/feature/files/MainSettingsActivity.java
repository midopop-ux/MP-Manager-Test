package io.github.abdurazaaqmohammed.feature.files;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;
import androidx.preference.PreferenceManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.ui.common.base.BaseActivity;
import io.github.abdurazaaqmohammed.ui.common.theme.ThemeRegistry;
import io.github.abdurazaaqmohammed.ui.main.MainActivity;

/**
 * Hosts Settings in either the unified single-page layout (default) or the
 * five-tab ViewPager2 layout, sharing the exact same section definitions and
 * live cross-section floating search.
 */
public class MainSettingsActivity extends BaseActivity {

    public static final String PREF_UNIFIED_LAYOUT = "settings_unified_layout";
    private static final String PREF_LAST_TAB = "main_settings_tab_v2";
    private static final int DEFAULT_TAB = 2;
    private static final int TAB_COUNT = 5;
    private static final String STATE_SEARCH_QUERY = "settings_search_query";
    private static final String STATE_UNIFIED_SCROLL = "settings_unified_scroll";
    private static final String[] TAB_THEME_KEYS = {
            "tab.files", "tab.root", "tab.general", "tab.behavior", "tab.other"};
    private static final int[] TAB_MENU_IDS = {
            R.id.nav_files, R.id.nav_root, R.id.nav_general, R.id.nav_behavior, R.id.nav_other};

    private SettingsController controller;
    private SettingsController.ViewFinder viewFinder;
    private SettingsSearchController searchController;
    private boolean unifiedMode;
    private NestedScrollView settingsScrollView;
    private ViewPager2 pager;
    private BottomNavigationView bottomNav;
    private final NestedScrollView[] tabScrollViews = new NestedScrollView[TAB_COUNT];
    private final List<ViewGroup> tabContainers = new ArrayList<>(TAB_COUNT);
    private MaterialCardView settingsSearchCard;
    private EditText settingsSearchInput;
    private ImageButton settingsSearchClear;
    private View searchEmptyView;
    private int[] lastMatchesByTab = new int[0];
    private int lastTotalMatches;
    private int touchSlop;
    private int searchTopPaddingPx;
    private boolean searchPillDown;
    private float searchDownX;
    private float searchDownY;
    private final Rect tmpHitRect = new Rect();

    private Consumer<ActivityResult> pendingExternalSetting;
    private final ActivityResultLauncher<Intent> externalSettingLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                Consumer<ActivityResult> cb = pendingExternalSetting;
                pendingExternalSetting = null;
                if (cb != null) {
                    try {
                        cb.accept(result);
                    } catch (Exception ignored) {
                    }
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.dialog_settings);

        MaterialToolbar toolbar = findViewById(R.id.settingsToolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        unifiedMode = prefs.getBoolean(PREF_UNIFIED_LAYOUT, true);
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        searchTopPaddingPx = Math.round(68 * getResources().getDisplayMetrics().density);

        applyThemeSectionLabels();

        MainActivity host = resolveHost();
        ViewGroup sectionsContainer = findViewById(R.id.settingsSectionsContainer);
        controller = new SettingsController(this, host, this::launchExternalSetting);

        if (unifiedMode) {
            settingsScrollView = findViewById(R.id.settingsScrollView);
            viewFinder = new SingleRootView(sectionsContainer);
        } else {
            setupTabbedLayout(prefs, sectionsContainer);
        }

        controller.attach(viewFinder);
        bindLayoutToggle();
        setupFloatingSearch(sectionsContainer);

        if (savedInstanceState != null) {
            String query = savedInstanceState.getString(STATE_SEARCH_QUERY, "");
            if (!TextUtils.isEmpty(query) && settingsSearchInput != null) {
                settingsSearchInput.setText(query);
            } else if (unifiedMode && settingsScrollView != null) {
                int scrollY = savedInstanceState.getInt(STATE_UNIFIED_SCROLL, 0);
                if (scrollY > 0) {
                    settingsScrollView.getViewTreeObserver().addOnGlobalLayoutListener(
                            new ViewTreeObserver.OnGlobalLayoutListener() {
                                @Override
                                public void onGlobalLayout() {
                                    settingsScrollView.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                                    settingsScrollView.scrollTo(0, scrollY);
                                }
                            });
                }
            }
        }
    }

    private void setupTabbedLayout(SharedPreferences prefs, ViewGroup sectionsContainer) {
        NestedScrollView unifiedScroll = findViewById(R.id.settingsScrollView);
        if (unifiedScroll != null) unifiedScroll.setVisibility(View.GONE);

        bottomNav = findViewById(R.id.settingsBottomNav);
        if (bottomNav != null) {
            bottomNav.setVisibility(View.VISIBLE);
            for (int i = 0; i < TAB_MENU_IDS.length; i++) {
                MenuItem item = bottomNav.getMenu().findItem(TAB_MENU_IDS[i]);
                if (item != null) {
                    item.setTitle(ThemeRegistry.packLabel(this, TAB_THEME_KEYS[i], item.getTitle()));
                }
            }
        }

        tabContainers.clear();
        for (int i = 0; i < TAB_COUNT; i++) {
            NestedScrollView tabScroll = new NestedScrollView(this);
            tabScroll.setFillViewport(true);
            tabScroll.setClipToPadding(false);
            tabScroll.setNestedScrollingEnabled(true);
            tabScroll.setPadding(0, searchTopPaddingPx, 0, 0);

            LinearLayout tabBody = new LinearLayout(this);
            tabBody.setOrientation(LinearLayout.VERTICAL);
            float density = getResources().getDisplayMetrics().density;
            int pad8 = Math.round(8 * density);
            int pad24 = Math.round(24 * density);
            tabBody.setPadding(pad8, 0, pad8, pad24);
            tabScroll.addView(tabBody, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            tabScrollViews[i] = tabScroll;
            tabContainers.add(tabBody);
        }

        List<View> sections = new ArrayList<>();
        for (int i = 0; i < sectionsContainer.getChildCount(); i++) {
            sections.add(sectionsContainer.getChildAt(i));
        }
        for (View section : sections) {
            sectionsContainer.removeView(section);
            int tabIdx = targetTabForSection(section);
            if (tabIdx == 1 || tabIdx == 3 || tabIdx == 4) {
                // Single-section tabs do not need a duplicate header below the search bar.
                hideTopSectionHeader(section);
            }
            tabContainers.get(tabIdx).addView(section);
        }

        pager = findViewById(R.id.settingsPager);
        pager.setVisibility(View.VISIBLE);
        pager.setOffscreenPageLimit(TAB_COUNT - 1);
        pager.setAdapter(new RecyclerView.Adapter<>() {
            @NonNull
            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
                NestedScrollView page = tabScrollViews[viewType];
                if (page.getParent() instanceof ViewGroup oldParent) {
                    oldParent.removeView(page);
                }
                page.setLayoutParams(new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                return new RecyclerView.ViewHolder(page) { };
            }

            @Override
            public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            }

            @Override
            public int getItemCount() {
                return TAB_COUNT;
            }

            @Override
            public int getItemViewType(int position) {
                return position;
            }
        });

        int initialTab = Math.max(0, Math.min(TAB_COUNT - 1, prefs.getInt(PREF_LAST_TAB, DEFAULT_TAB)));
        pager.setCurrentItem(initialTab, false);
        if (bottomNav != null) {
            bottomNav.setSelectedItemId(TAB_MENU_IDS[initialTab]);
            bottomNav.setOnItemSelectedListener(item -> {
                int itemId = item.getItemId();
                for (int i = 0; i < TAB_MENU_IDS.length; i++) {
                    if (TAB_MENU_IDS[i] == itemId) {
                        pager.setCurrentItem(i, true);
                        return true;
                    }
                }
                return false;
            });
        }
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                prefs.edit().putInt(PREF_LAST_TAB, position).apply();
                if (bottomNav != null && position >= 0 && position < TAB_MENU_IDS.length) {
                    MenuItem navItem = bottomNav.getMenu().findItem(TAB_MENU_IDS[position]);
                    if (navItem != null) navItem.setChecked(true);
                }
                if (position >= 0 && position < tabScrollViews.length && tabScrollViews[position] != null) {
                    updateSearchBarElevation(tabScrollViews[position].getScrollY());
                }
                refreshSearchEmptyVisibility();
            }
        });

        viewFinder = new MultiRootView(tabContainers);
    }

    private static int targetTabForSection(View section) {
        if (section.findViewById(R.id.sectionHeaderFiles) != null
                || section.findViewById(R.id.sectionHeaderApk) != null) return 0;
        if (section.findViewById(R.id.sectionHeaderRoot) != null) return 1;
        if (section.findViewById(R.id.sectionHeaderGeneral) != null
                || section.findViewById(R.id.sectionHeaderInterface) != null) return 2;
        if (section.findViewById(R.id.sectionHeaderBehavior) != null) return 3;
        return 4;
    }

    private static void hideTopSectionHeader(View section) {
        if (section instanceof ViewGroup group && group.getChildCount() > 0) {
            View first = group.getChildAt(0);
            if ("section_header".equals(first.getTag())) {
                first.setVisibility(View.GONE);
            }
        }
    }

    private void bindLayoutToggle() {
        View toggle = viewFinder.findViewById(R.id.settingsLayoutToggle);
        if (!(toggle instanceof MaterialSwitch layoutSwitch)) return;
        layoutSwitch.setOnCheckedChangeListener(null);
        layoutSwitch.setChecked(unifiedMode);
        layoutSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (isChecked == unifiedMode) return;
            SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(this).edit();
            editor.putBoolean(PREF_UNIFIED_LAYOUT, isChecked);
            if (!isChecked) {
                // Land back on General tab where the toggle lives.
                editor.putInt(PREF_LAST_TAB, DEFAULT_TAB);
            }
            editor.apply();
            if (controller != null && viewFinder != null) {
                controller.persist(viewFinder);
            }
            recreate();
        });
    }

    private void applyThemeSectionLabels() {
        applyPackLabel(R.id.sectionHeaderGeneral, "tab.general");
        applyPackLabel(R.id.sectionHeaderFiles, "tab.files");
        applyPackLabel(R.id.sectionHeaderRoot, "tab.root");
        applyPackLabel(R.id.sectionHeaderBehavior, "tab.behavior");
        applyPackLabel(R.id.sectionHeaderOther, "tab.other");
    }

    private void applyPackLabel(int headerId, String themeKey) {
        TextView tv = findViewById(headerId);
        if (tv != null) {
            tv.setText(ThemeRegistry.packLabel(this, themeKey, tv.getText()));
        }
    }

    private void setupFloatingSearch(ViewGroup sectionsContainer) {
        MaterialCardView searchCard = findViewById(R.id.settingsSearchCard);
        EditText searchInput = findViewById(R.id.settingsSearchInput);
        TextView searchCount = findViewById(R.id.settingsSearchCount);
        ImageButton searchClear = findViewById(R.id.settingsSearchClear);
        View emptyView = findViewById(R.id.settingsSearchEmpty);

        settingsSearchCard = searchCard;
        settingsSearchInput = searchInput;
        settingsSearchClear = searchClear;
        searchEmptyView = emptyView;

        if (unifiedMode) {
            searchController = new SettingsSearchController(
                    sectionsContainer, emptyView, searchCount, settingsScrollView);
        } else {
            List<String> tabTitles = new ArrayList<>(TAB_COUNT);
            for (int i = 0; i < TAB_MENU_IDS.length; i++) {
                MenuItem item = bottomNav != null ? bottomNav.getMenu().findItem(TAB_MENU_IDS[i]) : null;
                tabTitles.add(item != null && item.getTitle() != null ? item.getTitle().toString() : "");
            }
            searchController = new SettingsSearchController(
                    tabContainers, tabTitles, emptyView, searchCount, null, this::onTabbedSearchResults);
        }

        float density = getResources().getDisplayMetrics().density;
        int topGap = Math.round(16 * density);
        searchCard.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int desiredTop = v.getHeight() + topGap;
            if (desiredTop > topGap && desiredTop != searchTopPaddingPx) {
                searchTopPaddingPx = desiredTop;
                if (unifiedMode && settingsScrollView != null) {
                    applySearchTopPadding(settingsScrollView);
                } else {
                    for (NestedScrollView tabScroll : tabScrollViews) {
                        applySearchTopPadding(tabScroll);
                    }
                }
            }
        });

        if (unifiedMode && settingsScrollView != null) {
            attachScrollListeners(settingsScrollView);
        } else {
            for (NestedScrollView tabScroll : tabScrollViews) {
                attachScrollListeners(tabScroll);
            }
        }

        searchCard.setOnClickListener(v -> {
            searchInput.requestFocus();
            showKeyboard(searchInput);
        });

        OnBackPressedCallback clearSearchBack = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                searchInput.setText("");
                searchInput.clearFocus();
                hideKeyboard(searchInput);
            }
        };
        getOnBackPressedDispatcher().addCallback(this, clearSearchBack);

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String query = s == null ? "" : s.toString();
                boolean hasQuery = !TextUtils.isEmpty(query.trim());
                searchClear.setVisibility(TextUtils.isEmpty(query) ? View.GONE : View.VISIBLE);
                clearSearchBack.setEnabled(hasQuery);
                searchController.filter(query);
            }
        });

        searchClear.setOnClickListener(v -> {
            searchInput.setText("");
            searchInput.requestFocus();
        });

        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                v.clearFocus();
                hideKeyboard(v);
                return true;
            }
            return false;
        });

        View pluginsHost = viewFinder.findViewById(R.id.settingsRoot);
        if (pluginsHost instanceof ViewGroup hostGroup) {
            hostGroup.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                @Override
                public void onChildViewAdded(View parent, View child) {
                    searchController.reapply();
                }

                @Override
                public void onChildViewRemoved(View parent, View child) {
                    searchController.reapply();
                }
            });
        }
    }

    private void attachScrollListeners(@Nullable NestedScrollView scrollView) {
        if (scrollView == null) return;
        scrollView.setOnScrollChangeListener((NestedScrollView.OnScrollChangeListener)
                (v, scrollX, scrollY, oldScrollX, oldScrollY) -> updateSearchBarElevation(scrollY));

        final float[] touchDownY = {0f};
        scrollView.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                touchDownY[0] = event.getY();
            } else if (action == MotionEvent.ACTION_MOVE && settingsSearchInput != null
                    && settingsSearchInput.hasFocus()
                    && Math.abs(event.getY() - touchDownY[0]) > touchSlop) {
                settingsSearchInput.clearFocus();
                hideKeyboard(settingsSearchInput);
            }
            return false;
        });
    }

    private void applySearchTopPadding(@Nullable NestedScrollView scrollView) {
        if (scrollView != null && scrollView.getPaddingTop() != searchTopPaddingPx) {
            scrollView.setPadding(scrollView.getPaddingLeft(), searchTopPaddingPx,
                    scrollView.getPaddingRight(), scrollView.getPaddingBottom());
        }
    }

    private void updateSearchBarElevation(int scrollY) {
        if (settingsSearchCard == null) return;
        float density = getResources().getDisplayMetrics().density;
        settingsSearchCard.setCardElevation((scrollY > 0 ? 6f : 2f) * density);
    }

    private void onTabbedSearchResults(String query, int totalMatches, int[] matchesByTab) {
        boolean active = !query.isEmpty();
        lastMatchesByTab = matchesByTab;
        lastTotalMatches = totalMatches;
        refreshSearchEmptyVisibility();
        if (bottomNav == null || pager == null) return;

        for (int i = 0; i < TAB_MENU_IDS.length; i++) {
            int itemId = TAB_MENU_IDS[i];
            int count = i < matchesByTab.length ? matchesByTab[i] : 0;
            if (active && count > 0) {
                bottomNav.getOrCreateBadge(itemId).setNumber(count);
            } else {
                bottomNav.removeBadge(itemId);
            }
        }
        if (active && totalMatches > 0) {
            int current = pager.getCurrentItem();
            int currentCount = current < matchesByTab.length ? matchesByTab[current] : 0;
            if (currentCount > 0) {
                NestedScrollView scroll = tabScrollViews[current];
                if (scroll != null) scroll.post(() -> scroll.scrollTo(0, 0));
            } else {
                for (int i = 0; i < matchesByTab.length && i < TAB_COUNT; i++) {
                    if (matchesByTab[i] > 0) {
                        pager.setCurrentItem(i, true);
                        NestedScrollView scroll = tabScrollViews[i];
                        if (scroll != null) scroll.post(() -> scroll.scrollTo(0, 0));
                        break;
                    }
                }
            }
        }
    }

    private void refreshSearchEmptyVisibility() {
        if (searchEmptyView == null || unifiedMode) return;
        boolean active = searchController != null && searchController.isActive();
        boolean show = active && lastTotalMatches == 0;
        if (active && pager != null) {
            int current = pager.getCurrentItem();
            int currentCount = current < lastMatchesByTab.length ? lastMatchesByTab[current] : 0;
            show = currentCount == 0;
        }
        searchEmptyView.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    @Nullable
    private NestedScrollView activeScrollView() {
        if (unifiedMode) return settingsScrollView;
        if (pager != null) {
            int cur = pager.getCurrentItem();
            if (cur >= 0 && cur < tabScrollViews.length) return tabScrollViews[cur];
        }
        return null;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        NestedScrollView activeScroll = activeScrollView();
        if (settingsSearchCard != null && activeScroll != null && settingsSearchInput != null) {
            int action = ev.getActionMasked();
            int rawX = Math.round(ev.getRawX());
            int rawY = Math.round(ev.getRawY());
            if (action == MotionEvent.ACTION_DOWN) {
                if (isPointInsideView(settingsSearchCard, rawX, rawY)) {
                    searchPillDown = true;
                    searchDownX = ev.getRawX();
                    searchDownY = ev.getRawY();
                    // Halt any running fling so tapping the floating search bar works immediately.
                    activeScroll.fling(0);
                    ViewCompat.stopNestedScroll(activeScroll, ViewCompat.TYPE_NON_TOUCH);
                } else {
                    searchPillDown = false;
                }
            } else if (action == MotionEvent.ACTION_MOVE && searchPillDown) {
                if (Math.hypot(ev.getRawX() - searchDownX, ev.getRawY() - searchDownY) > touchSlop) {
                    searchPillDown = false;
                }
            } else if (action == MotionEvent.ACTION_UP && searchPillDown) {
                searchPillDown = false;
                boolean onClear = isPointInsideView(settingsSearchClear, rawX, rawY);
                boolean handled = super.dispatchTouchEvent(ev);
                if (!onClear) {
                    if (!settingsSearchInput.hasFocus()) {
                        settingsSearchInput.requestFocus();
                    }
                    settingsSearchInput.post(() -> showKeyboard(settingsSearchInput));
                } else if (settingsSearchInput.length() > 0) {
                    settingsSearchInput.setText("");
                }
                return handled;
            } else if (action == MotionEvent.ACTION_CANCEL) {
                searchPillDown = false;
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private boolean isPointInsideView(@Nullable View view, int rawX, int rawY) {
        if (view == null || view.getVisibility() != View.VISIBLE) return false;
        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        tmpHitRect.set(loc[0], loc[1], loc[0] + view.getWidth(), loc[1] + view.getHeight());
        return tmpHitRect.contains(rawX, rawY);
    }

    private void showKeyboard(View v) {
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) {
            imm.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void hideKeyboard(View v) {
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) {
            imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        }
    }

    private static final class SingleRootView implements SettingsController.ViewFinder {
        private final View root;

        SingleRootView(View root) {
            this.root = root;
        }

        @Nullable
        @Override
        public <T extends View> T findViewById(int id) {
            return root.findViewById(id);
        }
    }

    private static final class MultiRootView implements SettingsController.ViewFinder {
        private final List<ViewGroup> roots;

        MultiRootView(List<ViewGroup> roots) {
            this.roots = roots;
        }

        @Nullable
        @Override
        public <T extends View> T findViewById(int id) {
            for (View root : roots) {
                T found = root.findViewById(id);
                if (found != null) return found;
            }
            return null;
        }
    }

    private MainActivity resolveHost() {
        MainActivity host = MainActivity.current();
        return host != null && !host.isFinishing() && !host.isDestroyed() ? host : null;
    }

    private void launchExternalSetting(Intent intent, Consumer<ActivityResult> callback) {
        try {
            pendingExternalSetting = callback;
            externalSettingLauncher.launch(intent);
        } catch (Exception ignored) {
            pendingExternalSetting = null;
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        // Drafts also persist from onPause, but a recreation that relaunches
        // an already-paused activity (e.g. an external prompt over Settings,
        // then a config/theme relaunch) never re-runs onPause, so in-flight
        // edits would be lost. Saving here too is idempotent.
        if (controller != null && viewFinder != null) {
            controller.persist(viewFinder);
        }
        if (settingsSearchInput != null) {
            outState.putString(STATE_SEARCH_QUERY, settingsSearchInput.getText().toString());
        }
        if (unifiedMode && settingsScrollView != null) {
            outState.putInt(STATE_UNIFIED_SCROLL, settingsScrollView.getScrollY());
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (controller != null && viewFinder != null) {
            controller.persist(viewFinder);
        }
    }
}
