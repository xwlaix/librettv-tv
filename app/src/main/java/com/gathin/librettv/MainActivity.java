package com.gathin.librettv;

import android.app.Dialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Home screen: the collector list on the left, the results on the right. */
public class MainActivity extends AppCompatActivity {

    private static final int MAX_RESULTS = 150;
    private static final int MAX_BROWSE = 600;
    private static final int DOUBAN_PAGE_SIZE = 20;
    /** How many collectors are asked for their categories before giving up on auto detection. */
    private static final int CATEGORY_PROBES = 8;
    private static final Pattern YEAR_4 = Pattern.compile("^\\d{4}$");

    /** What the right hand panel shows. */
    private enum Panel { DOUBAN, LIVE, SHELF, CATEGORIES, CATEGORY_VIDEOS, HISTORY }

    private static final int BROWSE_SEARCH = 0;
    private static final int BROWSE_CATEGORY = 1;

    private final LinkedHashMap<String, Api.Movie> found = new LinkedHashMap<>();
    private final Map<String, Api.Page> cache = Collections.synchronizedMap(
            new LinkedHashMap<String, Api.Page>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Api.Page> eldest) {
                    return size() > 300;
                }
            });
    private final Map<String, List<Api.Category>> classCache = new HashMap<>();
    private final Map<String, History.Entry> historyIndex = new HashMap<>();
    private final Map<DoubanApi.Tab, List<DoubanApi.Item>> doubanCache = new HashMap<>();
    private final Map<DoubanApi.Tab, Boolean> doubanHasMoreMap = new HashMap<>();
    private final Map<String, List<LiveSources.Channel>> liveCache = new HashMap<>();
    private final List<String> resolvingSources = new ArrayList<>();
    private final List<Api.Movie> browsed = new ArrayList<>();

    private SourceAdapter sourceAdapter;
    private PosterAdapter posterAdapter;
    private CategoryAdapter categoryAdapter;
    private HistoryAdapter historyAdapter;
    private DoubanAdapter doubanAdapter;
    private LiveChannelAdapter liveAdapter;
    private EditText search;
    private TextView status;
    private TextView sourceCount;
    private RecyclerView results;
    private RecyclerView sourceList;
    private GridLayoutManager grid;
    private Button moreBtn;
    private Button clearBtn;
    private ImageButton sourcesBtn;
    private View topBar;
    private View tabBarScroll;
    private LinearLayout tabBar;
    private View dim;
    private View drawer;
    private boolean drawerOpen;
    private String query = "";
    private int generation = 0;
    private int categoryGeneration = 0;
    private int doubanGeneration = 0;
    private int liveGeneration = 0;
    private boolean initialFocusDone = false;
    private boolean initialLoaded = false;
    private String lastSourceSignature = "";
    private boolean imeOpen = false;
    private boolean loadingMore = false;
    private boolean doubanLoading = false;
    private boolean openedFromDouban = false;
    private boolean loginShowing = false;
    /** One line about the LibreTV instance, shown under the collector count. */
    private String instanceNote = "";
    private InputMethodManager imm;

    private LanHelperServer lanServer;
    private Dialog scanDialog;
    private int drawerReturnGridPos = RecyclerView.NO_POSITION;
    private View drawerReturnView;

    /** The collector the right-hand panel is narrowed down to; null means all enabled ones. */
    private Sources.Source selected;
    private int browsePage = 1;
    private int browsePageCount = 1;
    private int browseTotal = 0;

    private Panel panel = Panel.DOUBAN;
    private DoubanApi.Tab doubanTab = DoubanApi.Tab.TV;
    private int liveSourceIndex = 0;
    private String liveGroup = "全部";
    private List<LiveSources.Channel> liveChannels = new ArrayList<>();
    /** The collector whose categories are shown; also the one the last shelf came from. */
    private Sources.Source categorySource;
    /** The top level category whose sub categories are on screen, if any. */
    private Api.Category categoryParent;
    private Api.Category currentCategory;
    private Sources.Source browseSource;
    private String browseLabel = "";
    private int browseType = BROWSE_SEARCH;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);

        // The collector list comes from the LibreTV instance; until the first sync answers, the
        // list cached by the last one (or the built-in one) is what the screen shows.
        AppInit.ensure(this);
        Prefs.sync(this);
        Server.setListener(new Server.Listener() {
            @Override
            public void onAuthNeeded() {
                AppExecutors.postMain(() -> promptLogin());
            }

            @Override
            public void onNoPassword() {
                AppExecutors.postMain(() -> status.setText("实例没有设置 PASSWORD：数据接口全部返回 503，请在 NAS 容器里补上密码"));
            }
        });

        search = findViewById(R.id.search);
        status = findViewById(R.id.status);
        sourceCount = findViewById(R.id.source_count);
        results = findViewById(R.id.results);
        moreBtn = findViewById(R.id.more_btn);
        clearBtn = findViewById(R.id.clear_btn);
        sourcesBtn = findViewById(R.id.sources_btn);
        topBar = findViewById(R.id.top_bar);
        tabBarScroll = findViewById(R.id.tab_bar_scroll);
        tabBarScroll.setFocusable(false);
        tabBar = findViewById(R.id.tab_bar);
        dim = findViewById(R.id.dim);
        drawer = findViewById(R.id.drawer);

        sourceAdapter = new SourceAdapter(this, new SourceAdapter.Callbacks() {
            @Override
            public boolean isDoubanActive() {
                return panel == Panel.DOUBAN;
            }

            @Override
            public boolean isLiveActive() {
                return panel == Panel.LIVE;
            }

            @Override
            public boolean isHistoryActive() {
                return panel == Panel.HISTORY;
            }

            @Override
            public boolean isCategoriesActive() {
                return panel == Panel.CATEGORIES || panel == Panel.CATEGORY_VIDEOS;
            }

            @Override
            public boolean isAllSourcesActive() {
                return panel == Panel.SHELF && selected == null;
            }

            @Override
            public boolean isSourceSelected(Sources.Source s) {
                return panel == Panel.SHELF && selected == s;
            }

            @Override
            public void onToggle(Sources.Source s, boolean on) {
                updateSourceCount();
                if (panel == Panel.SHELF) {
                    runSearch(query);
                }
            }

            @Override
            public void onSelect(Sources.Source s) {
                closeDrawer(false);
                openedFromDouban = false;
                selectSource(s);
            }

            @Override
            public void onOpenDouban() {
                closeDrawer(false);
                openedFromDouban = false;
                openDouban(true);
            }

            @Override
            public void onOpenLive() {
                closeDrawer(false);
                openedFromDouban = false;
                openLive();
            }

            @Override
            public void onOpenHistory() {
                closeDrawer(false);
                openedFromDouban = false;
                openHistory();
            }

            @Override
            public void onOpenCategories() {
                closeDrawer(false);
                openedFromDouban = false;
                openCategories();
            }

            @Override
            public void onOpenScanHelper() {
                closeDrawer(false);
                openScanHelper();
            }

            @Override
            public void onSync() {
                syncSources(true);
            }

            @Override
            public void onSettings() {
                openSettings();
            }

            @Override
            public void onCloseDrawer() {
                closeDrawer(true);
            }
        });
        sourceList = findViewById(R.id.sources);
        sourceList.setLayoutManager(new LinearLayoutManager(this));
        sourceList.setItemAnimator(null);
        sourceList.setAdapter(sourceAdapter);
        sourceAdapter.attach(sourceList);

        sourcesBtn.setOnClickListener(v -> toggleDrawer());
        sourcesBtn.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                return true;
            }
            return false;
        });
        dim.setOnClickListener(v -> closeDrawer(true));

        posterAdapter = new PosterAdapter(new PosterAdapter.Host() {
            @Override
            public History.Entry getHistoryEntry(String key) {
                return historyIndex.get(key);
            }

            @Override
            public void onOpenDetail(Api.Movie movie) {
                openDetail(movie);
            }

            @Override
            public int gridUpTarget(int position) {
                return MainActivity.this.gridUpTargetFor(position);
            }

            @Override
            public boolean onGridKey(RecyclerView.ViewHolder holder, int itemCount, int keyCode, KeyEvent event) {
                return handleGridRightEdgeKey(holder, itemCount, keyCode, event);
            }
        });
        categoryAdapter = new CategoryAdapter(new CategoryAdapter.Host() {
            @Override
            public int childrenCount(Api.Category category) {
                return childrenOf(category).size();
            }

            @Override
            public void onOpenCategory(Api.Category category) {
                openCategory(category);
            }

            @Override
            public int gridUpTarget(int position) {
                return MainActivity.this.gridUpTargetFor(position);
            }

            @Override
            public boolean onGridKey(RecyclerView.ViewHolder holder, int itemCount, int keyCode, KeyEvent event) {
                return handleGridRightEdgeKey(holder, itemCount, keyCode, event);
            }
        });
        historyAdapter = new HistoryAdapter(new HistoryAdapter.Host() {
            @Override
            public void onResumeHistory(History.Entry entry) {
                resume(entry);
            }

            @Override
            public int gridUpTarget(int position) {
                return MainActivity.this.gridUpTargetFor(position);
            }

            @Override
            public boolean onGridKey(RecyclerView.ViewHolder holder, int itemCount, int keyCode, KeyEvent event) {
                return handleGridRightEdgeKey(holder, itemCount, keyCode, event);
            }
        });
        doubanAdapter = new DoubanAdapter(new DoubanAdapter.Host() {
            @Override
            public void onOpenDoubanItem(DoubanApi.Item item) {
                if (item == null || TextUtils.isEmpty(item.title)) {
                    return;
                }
                openedFromDouban = true;
                search.setText(item.title);
                selected = null;
                openShelf();
                runSearch(item.title);
            }

            @Override
            public int gridUpTarget(int position) {
                return MainActivity.this.gridUpTargetFor(position);
            }

            @Override
            public boolean onGridKey(RecyclerView.ViewHolder holder, int itemCount, int keyCode, KeyEvent event) {
                return handleGridRightEdgeKey(holder, itemCount, keyCode, event);
            }
        });
        liveAdapter = new LiveChannelAdapter(new LiveChannelAdapter.Host() {
            @Override
            public boolean isLiveFavorite(String url) {
                return Prefs.isLiveFavorite(MainActivity.this, url);
            }

            @Override
            public void onToggleFavorite(LiveSources.Channel channel) {
                if (channel == null) {
                    return;
                }
                boolean now = Prefs.toggleLiveFavorite(MainActivity.this, channel.url);
                status.setText((now ? "已收藏：" : "已取消收藏：") + channel.name);
                if ("★ 收藏".equals(liveGroup)) {
                    applyLiveFilter();
                }
            }

            @Override
            public void onPlayChannel(List<LiveSources.Channel> visibleItems, int position) {
                startActivity(MovieExtras.playLiveIntent(MainActivity.this, visibleItems, position));
            }

            @Override
            public int gridUpTarget(int position) {
                return MainActivity.this.gridUpTargetFor(position);
            }

            @Override
            public boolean onGridKey(RecyclerView.ViewHolder holder, int itemCount, int keyCode, KeyEvent event) {
                return handleGridRightEdgeKey(holder, itemCount, keyCode, event);
            }
        });
        grid = new GridLayoutManager(this, 3);
        results.setLayoutManager(grid);
        results.setItemAnimator(null);
        results.setAdapter(doubanAdapter);
        // The column count follows the width, including after a rotation: the first layout pass
        // can still be the one from before the screen turned.
        results.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft) {
                updateGridSpanCount();
            }
        });
        results.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (dy <= 0) {
                    return;
                }
                int total = grid.getItemCount();
                int lastVisible = grid.findLastVisibleItemPosition();
                int span = Math.max(1, grid.getSpanCount());
                maybeTriggerPaging(lastVisible, total, span);
            }
        });

        Button searchBtn = findViewById(R.id.search_btn);
        searchBtn.setOnClickListener(v -> {
            openedFromDouban = false;
            openShelf();
            runSearch(search.getText().toString());
            hideIme();
        });
        search.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                openedFromDouban = false;
                openShelf();
                runSearch(search.getText().toString());
                hideIme();
                results.requestFocus();
                return true;
            }
            return false;
        });
        search.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) {
                imeOpen = false;
            }
        });
        // A focused EditText swallows DPAD_DOWN for cursor movement and relies on the ROM to raise
        // the IME on OK, so both are handled explicitly for a remote-driven screen.
        search.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    imeOpen = false;
                    return false;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    // focusSearch only resolves the target, it does not move the focus.
                    View next = search.focusSearch(View.FOCUS_DOWN);
                    if (next != null) {
                        next.requestFocus();
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    // While the IME is up the arrows belong to the cursor unless it is already at the edge.
                    boolean atEdge = keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                            ? search.getSelectionStart() <= 0
                            : search.getSelectionEnd() >= search.length();
                    if (imeOpen && !atEdge) {
                        return false;
                    }
                    imeOpen = false;
                    int dir = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT : View.FOCUS_LEFT;
                    View next = search.focusSearch(dir);
                    if (next != null) {
                        next.requestFocus();
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                    showIme(v);
                    return true;
                }
            }
            return false;
        });

        moreBtn.setOnClickListener(v -> loadMore());
        clearBtn.setOnClickListener(v -> {
            History.clear(this);
            historyIndex.clear();
            showHistory();
        });

        Button allOn = findViewById(R.id.all_on);
        allOn.setOnClickListener(v -> {
            Prefs.setAll(this, true);
            sourceAdapter.rebind();
            updateSourceCount();
            if (panel == Panel.SHELF) {
                runSearch(query);
            }
        });
        allOn.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    closeDrawer(true);
                    return true;
                }
            }
            return false;
        });
        Button allOff = findViewById(R.id.all_off);
        allOff.setOnClickListener(v -> {
            Prefs.setAll(this, false);
            sourceAdapter.rebind();
            updateSourceCount();
            if (panel == Panel.SHELF) {
                runSearch(query);
            }
        });
        allOff.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                return true;
            }
            return false;
        });

        updateSourceCount();
        String preset = getIntent().getStringExtra("q");
        if (preset != null && !preset.isEmpty()) {
            search.setText(preset);
        }
        query = preset == null ? "" : preset.trim();
        lastSourceSignature = sourceSignature();
        syncSources(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // The player may have filed a new position while we were away.
        reloadHistory();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String q = intent.getStringExtra("q");
        if (q != null && !q.isEmpty()) {
            openedFromDouban = false;
            search.setText(q);
            openShelf();
            runSearch(q);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // Initial focus moves to the grid once the first results are rendered.
    }

    /** Moves D-pad focus onto the grid once after startup if the user hasn't started typing or opened the drawer. */
    private void focusGridIfInitial() {
        if (initialFocusDone || drawerOpen || imeOpen) {
            return;
        }
        View current = getCurrentFocus();
        if (current == null || current == search) {
            initialFocusDone = true;
            focusGrid();
        }
    }

    /** Puts the D-pad on the result grid, away from the search field. */
    private void focusGrid() {
        search.setFocusableInTouchMode(false);
        focusFirstCell(0);
    }

    /**
     * A freshly filled grid has no cells yet, so the first one is grabbed once the layout ran.
     */
    private void focusFirstCell(int delayMs) {
        if (results == null || results.getAdapter() == null || results.getAdapter().getItemCount() == 0) {
            return;
        }
        RecyclerView.ViewHolder vh = results.findViewHolderForAdapterPosition(0);
        if (vh != null) {
            vh.itemView.requestFocus();
            return;
        }
        results.postDelayed(() -> {
            if (isFinishing() || isDestroyed() || results.getAdapter() == null
                    || results.getAdapter().getItemCount() == 0) {
                return;
            }
            RecyclerView.ViewHolder first = results.findViewHolderForAdapterPosition(0);
            if (first != null) {
                first.itemView.requestFocus();
            }
        }, delayMs);
    }

    /** Puts the D-pad on the collector list, always at its first row. */
    private void focusSourceList() {
        sourceList.scrollToPosition(0);
        RecyclerView.ViewHolder vh = sourceList.findViewHolderForAdapterPosition(0);
        if (vh != null) {
            vh.itemView.requestFocus();
            return;
        }
        sourceList.postDelayed(() -> {
            RecyclerView.ViewHolder top = sourceList.findViewHolderForAdapterPosition(0);
            if (top != null) {
                top.itemView.requestFocus();
            }
        }, 150);
    }

    // ---------------------------------------------------------------- drawer

    /** The collector list slides in over the shelf; the button in the top bar toggles it. */
    private void toggleDrawer() {
        if (drawerOpen) {
            closeDrawer();
        } else {
            openDrawer();
        }
    }

    void openDrawer() {
        if (drawerOpen) {
            focusSourceList();
            return;
        }
        drawerReturnGridPos = RecyclerView.NO_POSITION;
        drawerReturnView = null;
        if (results != null && results.hasFocus()) {
            View focusedChild = results.getFocusedChild();
            if (focusedChild != null) {
                drawerReturnGridPos = results.getChildAdapterPosition(focusedChild);
            }
        } else {
            drawerReturnView = getCurrentFocus();
        }
        drawerOpen = true;
        dim.animate().cancel();
        drawer.animate().cancel();
        dim.setAlpha(0f);
        dim.setVisibility(View.VISIBLE);
        dim.animate().alpha(1f).setDuration(160).start();
        int width = drawer.getWidth() > 0 ? drawer.getWidth() : dp(380);
        drawer.setTranslationX(width);
        drawer.setVisibility(View.VISIBLE);
        drawer.animate().translationX(0f).setDuration(180).start();
        setBehindFocusable(false);
        sourceAdapter.refresh();
        sourceList.post(() -> focusSourceList());
    }

    void closeDrawer() {
        closeDrawer(true);
    }

    private void closeDrawer(boolean restoreFocus) {
        if (!drawerOpen) {
            return;
        }
        int savedGridPos = drawerReturnGridPos;
        View savedView = drawerReturnView;
        drawerReturnGridPos = RecyclerView.NO_POSITION;
        drawerReturnView = null;
        drawerOpen = false;
        dim.animate().cancel();
        drawer.animate().cancel();
        dim.setAlpha(1f);
        dim.setVisibility(View.GONE);
        drawer.setTranslationX(0f);
        drawer.setVisibility(View.GONE);
        setBehindFocusable(true);
        if (!restoreFocus) {
            return;
        }
        if (savedGridPos != RecyclerView.NO_POSITION
                && results != null && results.getAdapter() != null
                && savedGridPos < results.getAdapter().getItemCount()) {
            focusGridPosition(savedGridPos);
            return;
        }
        if (savedView != null && savedView.isAttachedToWindow()
                && savedView.getVisibility() == View.VISIBLE && savedView.isFocusable()) {
            savedView.requestFocus();
            return;
        }
        focusGrid();
    }

    private int calcPosterSpanCount() {
        int w = results.getWidth();
        return w > 0 ? Math.max(3, w / dp(180)) : 3;
    }

    private void updateGridSpanCount() {
        if (grid == null) {
            return;
        }
        grid.setSpanCount(panel == Panel.LIVE ? 1 : calcPosterSpanCount());
    }

    private void focusGridPosition(int position) {
        if (results == null || position < 0) {
            return;
        }
        RecyclerView.ViewHolder vh = results.findViewHolderForAdapterPosition(position);
        if (vh != null) {
            vh.itemView.requestFocus();
            return;
        }
        results.scrollToPosition(position);
        results.post(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            RecyclerView.ViewHolder target = results.findViewHolderForAdapterPosition(position);
            if (target != null) {
                target.itemView.requestFocus();
            }
        });
    }

    private void maybeTriggerPaging(int anchorPos, int total, int span) {
        if (total <= 0 || anchorPos < total - span * 2) {
            return;
        }
        if (panel == Panel.DOUBAN) {
            if (!doubanLoading && Boolean.TRUE.equals(doubanHasMoreMap.get(doubanTab))) {
                loadDouban(doubanTab, false, true);
            }
            return;
        }
        if (loadingMore || browseSource == null) {
            return;
        }
        boolean pagingMode = panel == Panel.CATEGORY_VIDEOS || (panel == Panel.SHELF && selected != null);
        if (pagingMode && browsePage < browsePageCount) {
            loadMore();
        }
    }

    /** Opens the right-hand drawer at the right edge and prevents DPAD_DOWN from wrapping back to the search bar. */
    boolean handleGridRightEdgeKey(RecyclerView.ViewHolder holder, int itemCount, int keyCode, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) {
            return false;
        }
        int span = Math.max(1, grid.getSpanCount());
        int pos = holder.getBindingAdapterPosition();
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            boolean atRightEdge = pos != RecyclerView.NO_POSITION
                    && ((pos + 1) % span == 0 || pos == itemCount - 1);
            if (atRightEdge) {
                openDrawer();
                return true;
            }
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            maybeTriggerPaging(pos, itemCount, span);
            if (pos != RecyclerView.NO_POSITION && itemCount > 0) {
                int nextPos = pos + span;
                if (nextPos < itemCount) {
                    focusGridPosition(nextPos);
                } else {
                    int lastRowStart = ((itemCount - 1) / span) * span;
                    if (pos < lastRowStart) {
                        focusGridPosition(itemCount - 1);
                    }
                }
                return true;
            }
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (pos != RecyclerView.NO_POSITION && pos >= span) {
                focusGridPosition(pos - span);
                return true;
            }
        }
        return false;
    }

    /** While the drawer is up nothing behind it may take the D-pad. */
    private void setBehindFocusable(boolean enabled) {
        for (int i = 0; i < ((ViewGroup) topBar).getChildCount(); i++) {
            View v = ((ViewGroup) topBar).getChildAt(i);
            v.setFocusable(enabled);
            if (v instanceof EditText) {
                v.setFocusableInTouchMode(enabled && imeOpen);
            }
        }
        if (tabBar != null) {
            for (int i = 0; i < tabBar.getChildCount(); i++) {
                tabBar.getChildAt(i).setFocusable(enabled);
            }
        }
        if (tabBarScroll instanceof ViewGroup) {
            tabBarScroll.setFocusable(false);
            ((ViewGroup) tabBarScroll).setDescendantFocusability(enabled
                    ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }
        results.setFocusable(false);
        results.setDescendantFocusability(enabled
                ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (drawerOpen && event.getAction() == KeyEvent.ACTION_DOWN
                && drawer != null && !drawer.hasFocus()) {
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                closeDrawer(true);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP
                    || code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                focusSourceList();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            toggleDrawer();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    /** Only the first row of the grid jumps up to the tab bar, load-more, or search bar. */
    private void updateGridFocusTarget() {
        int up = gridUpTarget();
        int span = Math.max(1, grid != null ? grid.getSpanCount() : 1);
        results.setNextFocusUpId(up);
        for (int i = 0; i < results.getChildCount(); i++) {
            View child = results.getChildAt(i);
            int pos = results.getChildAdapterPosition(child);
            int target = (pos >= 0 && pos < span) ? up : View.NO_ID;
            child.setNextFocusUpId(target);
            View favBtn = child.findViewById(R.id.fav_btn);
            if (favBtn != null) {
                favBtn.setNextFocusUpId(target);
            }
        }
    }

    int gridUpTargetFor(int position) {
        int span = Math.max(1, grid != null ? grid.getSpanCount() : 1);
        return (position >= 0 && position < span) ? gridUpTarget() : View.NO_ID;
    }

    int gridUpTarget() {
        if (tabBarScroll != null && tabBarScroll.getVisibility() == View.VISIBLE && tabBar != null) {
            for (int i = 0; i < tabBar.getChildCount(); i++) {
                View child = tabBar.getChildAt(i);
                if (child.isSelected() && child.getId() != View.NO_ID) {
                    return child.getId();
                }
            }
            if (tabBar.getChildCount() > 0 && tabBar.getChildAt(0).getId() != View.NO_ID) {
                return tabBar.getChildAt(0).getId();
            }
        }
        if (moreBtn.getVisibility() == View.VISIBLE) {
            return R.id.more_btn;
        }
        if (clearBtn.getVisibility() == View.VISIBLE) {
            return R.id.clear_btn;
        }
        return R.id.search;
    }

    private int dp(int px) {
        return (int) (px * getResources().getDisplayMetrics().density);
    }

    private void showIme(View v) {
        imeOpen = true;
        search.setFocusableInTouchMode(true);
        search.requestFocus();
        imm.showSoftInput(v, InputMethodManager.SHOW_FORCED);
    }

    private void hideIme() {
        imeOpen = false;
        imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
    }

    private void updateSourceCount() {
        int on = 0;
        for (Sources.Source s : Sources.ALL) {
            if (Prefs.isEnabled(this, s)) {
                on++;
            }
        }
        String text = "已启用 " + on + " / " + Sources.ALL.size() + " 个采集站";
        if (!instanceNote.isEmpty()) {
            text += "\n" + instanceNote;
        }
        sourceCount.setText(text);
        sourcesBtn.setContentDescription("采集源 " + on + "/" + Sources.ALL.size());
    }

    // ---------------------------------------------------------------- instance

    private String sourceSignature() {
        StringBuilder sb = new StringBuilder();
        sb.append(Server.viaProxy()).append('|').append(Server.loggedIn());
        for (Sources.Source s : Sources.ALL) {
            sb.append('|').append(s.key).append(':').append(Prefs.isEnabled(this, s));
        }
        return sb.toString();
    }

    /** Pulls the collector list from the LibreTV instance and swaps it in. */
    private void syncSources(boolean force) {
        status.setText("正在从实例同步数据源…");
        AppExecutors.network().execute(() -> {
            final Server.Sync r = Server.syncSources(force);
            AppExecutors.postMain(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (!r.ok) {
                    instanceNote = "实例不可用 · 沿用本地 " + Sources.ALL.size() + " 个源";
                    updateSourceCount();
                    status.setText("实例同步失败：" + r.message);
                    if (!initialLoaded) {
                        initialLoaded = true;
                        startDefaultLanding();
                    }
                    return;
                }
                StringBuilder note = new StringBuilder();
                if (r.notModified) {
                    if (Sources.ALL.isEmpty() && !r.sources.isEmpty()) {
                        Sources.apply(r.sources, Server.mergeBuiltin());
                    }
                    note.append("实例 ").append(r.sources.size()).append(" 个源（缓存有效）");
                } else {
                    if (r.sources.isEmpty()) {
                        Sources.apply(null, false);
                        Prefs.saveRemote(this, r.sources);
                        note.append("实例未配置数据源 · 沿用内置 ").append(Sources.ALL.size()).append(" 个源");
                    } else {
                        Sources.apply(r.sources, Server.mergeBuiltin());
                        Prefs.saveRemote(this, r.sources);
                        note.append("实例 ").append(r.sources.size()).append(" 个源");
                        if (!r.listUrl.isEmpty()) {
                            note.append(r.listUrl.startsWith("https://") ? "（外网清单）" : "（局域网清单）");
                        } else if (r.fromSubscriptions > 0) {
                            note.append("（订阅 ").append(r.fromSubscriptions).append("）");
                        }
                        if (r.subscriptionsFailed > 0) {
                            note.append(" · ").append(r.subscriptionsFailed).append(" 个订阅读取失败");
                        }
                    }
                    Prefs.saveRemoteLive(this, r.liveList);
                    Prefs.loadLiveSources(this);
                    liveCache.clear();
                }
                if (!LiveSources.ALL.isEmpty()) {
                    note.append(" · 直播源 ").append(LiveSources.ALL.size()).append(" 个");
                }
                if (!r.version.isEmpty()) {
                    note.append(" · v").append(r.version);
                }
                if (!r.passwordRequired) {
                    note.append(" · 实例未设 PASSWORD，只能直连");
                } else if (!Server.viaProxy()) {
                    note.append(" · 直连采集站");
                } else if (Server.loggedIn()) {
                    note.append(" · 经实例取数");
                } else {
                    note.append(" · 未登录，直连采集站");
                }
                instanceNote = note.toString();
                Prefs.sync(this);
                int drawerFocusPos = RecyclerView.NO_POSITION;
                if (drawerOpen && sourceList.hasFocus()) {
                    View focusedRow = sourceList.getFocusedChild();
                    if (focusedRow != null) {
                        drawerFocusPos = sourceList.getChildAdapterPosition(focusedRow);
                    }
                }
                sourceAdapter.refresh();
                if (drawerFocusPos != RecyclerView.NO_POSITION) {
                    final int restorePos = Math.min(drawerFocusPos, Math.max(0, sourceAdapter.getItemCount() - 1));
                    sourceList.post(() -> {
                        if (!drawerOpen || isFinishing() || isDestroyed()) {
                            return;
                        }
                        RecyclerView.ViewHolder vh = sourceList.findViewHolderForAdapterPosition(restorePos);
                        if (vh != null) {
                            vh.itemView.requestFocus();
                        }
                    });
                }
                updateSourceCount();
                String nextSignature = sourceSignature();
                boolean firstLoad = !initialLoaded;
                boolean changed = firstLoad || !nextSignature.equals(lastSourceSignature);
                lastSourceSignature = nextSignature;
                initialLoaded = true;
                if (firstLoad) {
                    cache.clear();
                    classCache.clear();
                    selected = null;
                    categorySource = null;
                    startDefaultLanding();
                } else if (changed) {
                    // The collectors or session changed, so refresh the active view if needed.
                    cache.clear();
                    classCache.clear();
                    selected = null;
                    categorySource = null;
                    if (panel == Panel.SHELF) {
                        openShelf();
                        runSearch(query);
                    } else if (panel == Panel.LIVE) {
                        openLive();
                    }
                }
                // Everything the instance proxies needs its session, so ask for the password
                // right away instead of leaving the TV silently on direct connections. With the
                // proxy switch off there is nothing to log in for.
                if (Server.viaProxy() && r.passwordRequired && !Server.loggedIn()) {
                    promptLogin();
                }
            });
        });
    }

    private void startDefaultLanding() {
        if (!query.isEmpty()) {
            openShelf();
            runSearch(query);
        } else {
            openDouban(true);
        }
    }

    private final InstanceDialogs.Host dialogHost = new InstanceDialogs.Host() {
        @Override
        public void setStatusText(String text) {
            status.setText(text);
        }

        @Override
        public void onLoginResult(boolean ok) {
            if (ok) {
                status.setText("已登录");
                updateSourceCount();
                syncSources(true);
            } else {
                status.setText("登录失败：密码错误，或实例没有设置 PASSWORD");
            }
        }

        @Override
        public void onSettingsSaved(boolean reloginStarted, boolean ok) {
            status.setText(ok ? "已登录" : "登录失败：密码错误");
            updateSourceCount();
        }

        @Override
        public void onSourcesCacheReapplied() {
            liveCache.clear();
            sourceAdapter.refresh();
            updateSourceCount();
            if (panel == Panel.LIVE) {
                openLive();
            }
        }

        @Override
        public void onLogoutCleared() {
            instanceNote = "已清除登录信息";
            updateSourceCount();
        }

        @Override
        public void onSyncRequested() {
            syncSources(true);
        }

        @Override
        public void onLoginDialogDismissed() {
            loginShowing = false;
        }
    };

    /** Asks for the instance password; every data request needs that session. */
    private void promptLogin() {
        if (loginShowing || isFinishing() || isDestroyed()) {
            return;
        }
        loginShowing = true;
        InstanceDialogs.showLogin(this, dialogHost);
    }

    /** Instance address, password and the switches that decide how data is fetched. */
    private void openSettings() {
        InstanceDialogs.showSettings(this, dialogHost);
    }

    // ---------------------------------------------------------------- scan helper

    private void openScanHelper() {
        stopLanServer();
        LanHelperServer.Defaults defaults = new LanHelperServer.Defaults();
        defaults.sourcesUrls = Server.sourcesUrlsRaw();
        defaults.url = Server.url();
        defaults.alt = Server.altUrl();
        defaults.liveUrls = Server.customLiveUrlsRaw();

        lanServer = new LanHelperServer(new LanHelperServer.Callback() {
            @Override
            public void onRemoteSearch(String keyword) {
                final String q = keyword == null ? "" : keyword.trim();
                AppExecutors.postMain(() -> {
                    if (isFinishing() || isDestroyed() || q.isEmpty()) {
                        return;
                    }
                    dismissScanDialog();
                    openedFromDouban = false;
                    search.setText(q);
                    selected = null;
                    openShelf();
                    runSearch(q);
                });
            }

            @Override
            public void onRemoteConfig(String sourcesUrls, String url, String alt, String password, String liveUrls) {
                AppExecutors.postMain(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    if (sourcesUrls != null) {
                        Server.setSourcesUrls(sourcesUrls);
                    }
                    if (url != null || alt != null) {
                        Server.setUrls(url == null ? Server.url() : url, alt == null ? Server.altUrl() : alt);
                    }
                    if (liveUrls != null) {
                        Server.setCustomLiveUrls(liveUrls);
                        Prefs.loadLiveSources(MainActivity.this);
                        liveCache.clear();
                    }
                    dismissScanDialog();
                    Toast.makeText(MainActivity.this, "已收到手机推送配置，正在同步…", Toast.LENGTH_SHORT).show();
                    if (password != null && !password.trim().isEmpty()) {
                        final String pwd = password.trim();
                        status.setText("正在登录实例…");
                        AppExecutors.network().execute(() -> {
                            final boolean ok = Server.login(pwd);
                            AppExecutors.postMain(() -> {
                                if (isFinishing() || isDestroyed()) {
                                    return;
                                }
                                status.setText(ok ? "已登录，正在同步数据源…" : "登录失败：密码错误");
                                updateSourceCount();
                                syncSources(true);
                            });
                        });
                    } else {
                        syncSources(true);
                    }
                });
            }
        }, defaults);

        final String helperUrl;
        try {
            helperUrl = lanServer.start();
        } catch (Exception e) {
            stopLanServer();
            status.setText("启动手机扫码服务失败：" + e.getMessage());
            return;
        }

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(2), dp(2), dp(2));

        int qrSize = Math.min(dp(176), Math.max(dp(110),
                Math.round(getResources().getDisplayMetrics().heightPixels * 0.30f)));
        Bitmap qr = QrCodeUtil.generate(helperUrl, qrSize);
        if (qr != null) {
            LinearLayout qrFrame = new LinearLayout(this);
            qrFrame.setBackgroundResource(R.drawable.bg_qr_frame);
            int qrPad = dp(8);
            qrFrame.setPadding(qrPad, qrPad, qrPad, qrPad);
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(qr);
            qrFrame.addView(iv, new LinearLayout.LayoutParams(qrSize, qrSize));
            row.addView(qrFrame, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        LinearLayout infoCol = new LinearLayout(this);
        infoCol.setOrientation(LinearLayout.VERTICAL);
        infoCol.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (qr != null) {
            infoLp.setMarginStart(dp(18));
        }
        row.addView(infoCol, infoLp);

        TextView urlLabel = new TextView(this);
        urlLabel.setText("局域网助手访问地址");
        urlLabel.setTextColor(getColor(R.color.text_dim));
        urlLabel.setTextSize(12f);
        infoCol.addView(urlLabel);

        TextView urlView = new TextView(this);
        urlView.setText(helperUrl);
        urlView.setTextColor(getColor(R.color.accent));
        urlView.setTypeface(null, Typeface.BOLD);
        urlView.setTextSize(15f);
        urlView.setBackgroundResource(R.drawable.bg_input);
        urlView.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        urlLp.topMargin = dp(6);
        infoCol.addView(urlView, urlLp);

        TextView tip = new TextView(this);
        tip.setText("确保 iPhone 与电视在同一 Wi-Fi，用系统相机扫码或在 Safari 打开上方地址，即可远程推片搜索或配置实例与自定义直播源。");
        tip.setTextColor(getColor(R.color.text_dim));
        tip.setTextSize(12f);
        tip.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = dp(10);
        infoCol.addView(tip, tipLp);

        dismissScanDialog();
        scanDialog = TvDialogs.builder(this)
                .title("iPhone 扫码助手")
                .subtitle("手机无线搜片与快速配源（配置生效或推片后将自动关闭）")
                .contentView(row)
                .widthDp(600)
                .negative("关闭", null)
                .onDismiss(() -> {
                    scanDialog = null;
                    stopLanServer();
                })
                .show();
    }

    private void dismissScanDialog() {
        if (scanDialog != null) {
            if (scanDialog.isShowing()) {
                scanDialog.dismiss();
            }
            scanDialog = null;
        }
    }

    private void stopLanServer() {
        if (lanServer != null) {
            lanServer.stop();
            lanServer = null;
        }
    }

    // ---------------------------------------------------------------- panels

    private void hideTabBar() {
        if (tabBarScroll != null) {
            tabBarScroll.setVisibility(View.GONE);
        }
        if (tabBar != null) {
            tabBar.removeAllViews();
        }
    }

    private Button makeTabButton(int viewId, String text, boolean active) {
        Button btn = new Button(this);
        btn.setId(viewId);
        btn.setText(text);
        btn.setTextSize(13f);
        btn.setAllCaps(false);
        btn.setStateListAnimator(null);
        btn.setFocusable(true);
        btn.setSelected(active);
        btn.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        btn.setMinHeight(0);
        btn.setMinWidth(0);
        btn.setHeight(dp(38));
        btn.setPadding(dp(14), 0, dp(14), 0);
        btn.setBackgroundResource(R.drawable.bg_pill);
        btn.setTextColor(getColor(active ? R.color.accent : R.color.text_dim));
        btn.setNextFocusUpId(R.id.search);
        btn.setNextFocusDownId(R.id.results);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(8));
        btn.setLayoutParams(lp);
        return btn;
    }

    /** Home view: Douban trending recommendations by category. */
    private void openDouban(boolean fallbackToShelfOnFail) {
        panel = Panel.DOUBAN;
        moreBtn.setVisibility(View.GONE);
        clearBtn.setVisibility(View.GONE);
        results.setAdapter(doubanAdapter);
        updateGridSpanCount();
        sourceAdapter.rebind();
        renderDoubanTabs();
        loadDouban(doubanTab, fallbackToShelfOnFail, false);
    }

    private void renderDoubanTabs() {
        boolean tabHadFocus = tabBar != null && tabBar.hasFocus();
        tabBar.removeAllViews();
        DoubanApi.Tab[] tabs = DoubanApi.Tab.values();
        Button activeBtn = null;
        for (int i = 0; i < tabs.length; i++) {
            final DoubanApi.Tab t = tabs[i];
            boolean active = t == doubanTab;
            Button btn = makeTabButton(View.generateViewId(), t.label, active);
            if (active) {
                activeBtn = btn;
            }
            btn.setOnClickListener(v -> {
                if (doubanTab == t && doubanCache.containsKey(t)) {
                    return;
                }
                doubanTab = t;
                renderDoubanTabs();
                loadDouban(t, false, false);
            });
            tabBar.addView(btn);
        }
        tabBarScroll.setVisibility(View.VISIBLE);
        attachTabEdgeGuards();
        updateGridFocusTarget();
        if (tabHadFocus && activeBtn != null) {
            activeBtn.requestFocus();
        }
    }

    private void attachTabEdgeGuards() {
        if (tabBar == null) {
            return;
        }
        final int count = tabBar.getChildCount();
        for (int i = 0; i < count; i++) {
            final int index = i;
            tabBar.getChildAt(i).setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) {
                    return false;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && index == 0) {
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && index == count - 1) {
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (results == null || results.getAdapter() == null
                            || results.getAdapter().getItemCount() == 0) {
                        return true;
                    }
                }
                return false;
            });
        }
    }

    private void loadDouban(DoubanApi.Tab tab, boolean fallbackToShelfOnFail, boolean loadMore) {
        List<DoubanApi.Item> cached = doubanCache.get(tab);
        if (!loadMore && cached != null && !cached.isEmpty()) {
            doubanLoading = false;
            doubanAdapter.setItems(cached);
            status.setText("豆瓣 · " + tab.label + " · 已显示 " + cached.size() + " 部（点海报一键全网找片）");
            updateGridFocusTarget();
            focusGridIfInitial();
            return;
        }
        final int start = loadMore && cached != null ? cached.size() : 0;
        final int gen = ++doubanGeneration;
        doubanLoading = true;
        status.setText(loadMore ? "正在加载更多豆瓣" + tab.label + "…" : "正在加载豆瓣" + tab.label + "…");

        AppExecutors.network().execute(() -> {
            List<DoubanApi.Item> fetched = DoubanApi.fetch(tab, start, DOUBAN_PAGE_SIZE);
            AppExecutors.postMain(() -> {
                if (isFinishing() || isDestroyed() || gen != doubanGeneration || panel != Panel.DOUBAN || doubanTab != tab) {
                    return;
                }
                doubanLoading = false;
                if (fetched.isEmpty() && start == 0) {
                    if (fallbackToShelfOnFail) {
                        status.setText("豆瓣榜单暂不可用，已切换为聚合片库");
                        openShelf();
                        runSearch(query);
                    } else {
                        doubanAdapter.setItems(new ArrayList<>());
                        status.setText("豆瓣" + tab.label + "暂无数据");
                    }
                    return;
                }
                List<DoubanApi.Item> combined = new ArrayList<>();
                boolean append = start > 0 && cached != null;
                if (append) {
                    combined.addAll(cached);
                }
                combined.addAll(fetched);
                doubanCache.put(tab, combined);
                doubanHasMoreMap.put(tab, fetched.size() >= DOUBAN_PAGE_SIZE);
                if (append) {
                    doubanAdapter.appendItems(fetched);
                    status.setText("豆瓣 · " + tab.label + " · 已显示 " + combined.size() + " 部（点海报一键全网找片）");
                    updateGridFocusTarget();
                } else {
                    doubanAdapter.setItems(combined);
                    status.setText("豆瓣 · " + tab.label + " · 已显示 " + combined.size() + " 部（点海报一键全网找片）");
                    updateGridFocusTarget();
                    focusGridIfInitial();
                }
            });
        });
    }

    /** Live TV panel backed by gateway liveSources and custom M3U URLs. */
    private void openLive() {
        panel = Panel.LIVE;
        moreBtn.setVisibility(View.GONE);
        clearBtn.setVisibility(View.GONE);
        results.setAdapter(liveAdapter);
        updateGridSpanCount();
        sourceAdapter.rebind();

        List<LiveSources.LiveSource> sources = LiveSources.ALL;
        if (sources.isEmpty()) {
            hideTabBar();
            liveChannels = new ArrayList<>();
            liveAdapter.setItems(liveChannels);
            status.setText("暂无直播源，请在「实例设置」或「手机扫码」中添加 M3U 地址");
            updateGridFocusTarget();
            return;
        }
        if (liveSourceIndex < 0 || liveSourceIndex >= sources.size()) {
            liveSourceIndex = 0;
        }
        loadLiveSource(sources.get(liveSourceIndex));
    }

    private void loadLiveSource(LiveSources.LiveSource src) {
        List<LiveSources.Channel> cached = liveCache.get(src.key);
        if (cached != null) {
            liveChannels = cached;
            renderLiveTabs();
            applyLiveFilter();
            return;
        }
        final int gen = ++liveGeneration;
        liveChannels = new ArrayList<>();
        liveAdapter.setItems(liveChannels);
        renderLiveTabs();
        status.setText("正在加载直播源「" + src.name + "」…");

        AppExecutors.network().execute(() -> {
            LiveSources.FetchResult res = LiveSources.fetchChannelsResult(src);
            AppExecutors.postMain(() -> {
                if (isFinishing() || isDestroyed() || gen != liveGeneration || panel != Panel.LIVE) {
                    return;
                }
                if (res.error != null) {
                    status.setText("直播源「" + src.name + "」加载失败：" + res.error);
                    return;
                }
                liveCache.put(src.key, res.channels);
                liveChannels = res.channels;
                liveGroup = "全部";
                renderLiveTabs();
                applyLiveFilter();
                focusGridIfInitial();
            });
        });
    }

    private void renderLiveTabs() {
        boolean tabHadFocus = tabBar != null && tabBar.hasFocus();
        View focusedTab = tabBar != null ? tabBar.findFocus() : null;
        String focusedTabText = (focusedTab instanceof Button) ? ((Button) focusedTab).getText().toString() : null;
        tabBar.removeAllViews();
        Button matchedFocusBtn = null;
        Button activeGroupBtn = null;
        Button activeSourceBtn = null;
        List<LiveSources.LiveSource> sources = LiveSources.ALL;
        if (sources.size() > 1) {
            for (int i = 0; i < sources.size(); i++) {
                final int idx = i;
                LiveSources.LiveSource src = sources.get(i);
                String label = "源:" + src.name;
                boolean active = i == liveSourceIndex;
                Button btn = makeTabButton(View.generateViewId(), label, active);
                if (active) {
                    activeSourceBtn = btn;
                }
                if (label.equals(focusedTabText)) {
                    matchedFocusBtn = btn;
                }
                btn.setOnClickListener(v -> {
                    if (liveSourceIndex == idx) {
                        return;
                    }
                    liveSourceIndex = idx;
                    liveGroup = "全部";
                    loadLiveSource(sources.get(idx));
                });
                tabBar.addView(btn);
            }
        }
        Set<String> groups = new LinkedHashSet<>();
        groups.add("全部");
        groups.add("★ 收藏");
        for (LiveSources.Channel c : liveChannels) {
            groups.add(TextUtils.isEmpty(c.group) ? "未分组" : c.group);
        }
        if (!groups.contains(liveGroup)) {
            liveGroup = "全部";
        }
        for (final String grp : groups) {
            boolean active = grp.equals(liveGroup);
            Button btn = makeTabButton(View.generateViewId(), grp, active);
            if (active) {
                activeGroupBtn = btn;
            }
            if (grp.equals(focusedTabText)) {
                matchedFocusBtn = btn;
            }
            btn.setOnClickListener(v -> {
                liveGroup = grp;
                renderLiveTabs();
                applyLiveFilter();
            });
            tabBar.addView(btn);
        }
        tabBarScroll.setVisibility(tabBar.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        attachTabEdgeGuards();
        updateGridFocusTarget();
        if (tabHadFocus) {
            Button toFocus = matchedFocusBtn != null ? matchedFocusBtn
                    : (activeGroupBtn != null ? activeGroupBtn : activeSourceBtn);
            if (toFocus != null) {
                toFocus.requestFocus();
            }
        }
    }

    private void applyLiveFilter() {
        List<LiveSources.Channel> filtered = new ArrayList<>();
        if ("★ 收藏".equals(liveGroup)) {
            for (LiveSources.Channel c : liveChannels) {
                if (Prefs.isLiveFavorite(this, c.url)) {
                    filtered.add(c);
                }
            }
        } else if ("全部".equals(liveGroup)) {
            filtered.addAll(liveChannels);
        } else {
            for (LiveSources.Channel c : liveChannels) {
                String g = TextUtils.isEmpty(c.group) ? "未分组" : c.group;
                if (liveGroup.equals(g)) {
                    filtered.add(c);
                }
            }
        }
        boolean gridHadFocus = results != null && results.hasFocus();
        int focusedPos = RecyclerView.NO_POSITION;
        if (gridHadFocus) {
            View focusedChild = results.getFocusedChild();
            if (focusedChild != null) {
                focusedPos = results.getChildAdapterPosition(focusedChild);
            }
        }
        liveAdapter.setItems(filtered);
        String srcName = LiveSources.ALL.isEmpty() || liveSourceIndex >= LiveSources.ALL.size()
                ? "" : LiveSources.ALL.get(liveSourceIndex).name;
        if (filtered.isEmpty()) {
            status.setText(srcName + " · " + liveGroup + " · 暂无频道");
        } else {
            status.setText("直播 · " + srcName + " · " + liveGroup + " · " + filtered.size() + " 个频道（右键★收藏）");
        }
        updateGridFocusTarget();
        if (gridHadFocus) {
            if (!filtered.isEmpty()) {
                int targetPos = focusedPos == RecyclerView.NO_POSITION
                        ? 0 : Math.min(focusedPos, filtered.size() - 1);
                focusGridPosition(targetPos);
            } else {
                focusSelectedTab();
            }
        }
    }

    private void focusSelectedTab() {
        if (tabBar == null) {
            return;
        }
        for (int i = 0; i < tabBar.getChildCount(); i++) {
            View child = tabBar.getChildAt(i);
            if (child.isSelected()) {
                child.requestFocus();
                return;
            }
        }
        if (tabBar.getChildCount() > 0) {
            tabBar.getChildAt(0).requestFocus();
        }
    }

    /** Back to the merged or single source shelf. */
    private void openShelf() {
        panel = Panel.SHELF;
        hideTabBar();
        clearBtn.setVisibility(View.GONE);
        results.setAdapter(posterAdapter);
        updateGridSpanCount();
        sourceAdapter.rebind();
    }

    /** The right panel lists the titles that were watched. */
    private void openHistory() {
        panel = Panel.HISTORY;
        hideTabBar();
        moreBtn.setVisibility(View.GONE);
        clearBtn.setVisibility(View.VISIBLE);
        sourceAdapter.rebind();
        showHistory();
    }

    private void showHistory() {
        results.setAdapter(historyAdapter);
        updateGridSpanCount();
        List<History.Entry> list = new ArrayList<>(historyIndex.values());
        historyAdapter.setItems(list);
        if (list.isEmpty()) {
            status.setText("还没有播放记录，看完一部就会出现在这里");
        } else {
            status.setText("播放记录 " + list.size() + " 条 · 点一下接着看");
        }
        updateGridFocusTarget();
        focusGrid();
    }

    private void reloadHistory() {
        historyIndex.clear();
        for (History.Entry e : History.list(this)) {
            historyIndex.put(e.key, e);
        }
        if (panel == Panel.HISTORY) {
            historyAdapter.setItems(new ArrayList<>(historyIndex.values()));
        } else if (posterAdapter != null) {
            posterAdapter.refreshBadges();
        }
    }

    /** Starts the title again where it was left, straight from the history grid. */
    private void resume(History.Entry e) {
        if (e == null || e.episodeUrl == null || e.episodeUrl.isEmpty()) {
            status.setText("这条记录没有播放地址");
            return;
        }
        startActivity(MovieExtras.playIntentFromHistory(this, e, Sources.byKey(e.sourceKey)));
    }

    /** The right panel lists the categories of one collector. */
    private void openCategories() {
        panel = Panel.CATEGORIES;
        hideTabBar();
        categoryParent = null;
        moreBtn.setVisibility(View.GONE);
        clearBtn.setVisibility(View.GONE);
        sourceAdapter.rebind();
        loadCategories();
    }

    private void loadCategories() {
        results.setAdapter(categoryAdapter);
        categoryAdapter.setItems(new ArrayList<>());
        updateGridSpanCount();
        if (categorySource != null) {
            fetchCategories(categorySource);
        } else {
            detectCategories();
        }
    }

    /** Asks the enabled collectors for their categories and keeps the first that answers. */
    private void detectCategories() {
        final int gen = ++categoryGeneration;
        final List<Sources.Source> probes = new ArrayList<>();
        for (Sources.Source s : Sources.ALL) {
            if (Prefs.isEnabled(this, s) && probes.size() < CATEGORY_PROBES) {
                probes.add(s);
            }
        }
        if (probes.isEmpty()) {
            status.setText("没有启用任何采集站");
            return;
        }
        status.setText("正在找能用的分类…");
        final int[] done = {0};
        for (final Sources.Source s : probes) {
            AppExecutors.network().execute(() -> {
                List<Api.Category> cats = Api.classes(s);
                AppExecutors.postMain(() -> {
                    if (gen != categoryGeneration) {
                        return;
                    }
                    if (!cats.isEmpty()) {
                        classCache.put(s.key, cats);
                        showCategories(cats, s);
                    } else {
                        done[0]++;
                        if (done[0] == probes.size()) {
                            status.setText("没有读到分类，换一个采集站再试");
                        }
                    }
                });
            });
        }
    }

    private void fetchCategories(Sources.Source s) {
        final int gen = ++categoryGeneration;
        List<Api.Category> cached = classCache.get(s.key);
        if (cached != null) {
            showCategories(cached, s);
            return;
        }
        status.setText("正在读取 " + s.name + " 的分类…");
        AppExecutors.network().execute(() -> {
            List<Api.Category> cats = Api.classes(s);
            AppExecutors.postMain(() -> {
                if (gen != categoryGeneration) {
                    return;
                }
                if (cats.isEmpty()) {
                    status.setText(s.name + " · 没读到分类（连不上或该站不提供分类）");
                    return;
                }
                classCache.put(s.key, cats);
                showCategories(cats, s);
            });
        });
    }

    private void showCategories(List<Api.Category> cats, Sources.Source s) {
        categorySource = s;
        categoryParent = null;
        showCategoryList(topLevel(cats), s.name + " · 点一个分类");
        resolveFlatTree(cats, s);
    }

    /**
     * Collectors that publish a flat category list hide their groups; their titles only carry the
     * leaf category, so the tree has to be worked out with one probe per category. The result is
     * kept, the collector is only ever asked once.
     */
    private void resolveFlatTree(List<Api.Category> cats, Sources.Source s) {
        if (cats.size() < 2 || resolvingSources.contains(s.key)) {
            return;
        }
        for (Api.Category c : cats) {
            if (c.typePid != 0) {
                return;
            }
        }
        String cached = Prefs.categoryTree(this, s.key);
        if (cached != null) {
            Api.applyTree(cats, cached);
            showCategoryList(topLevel(cats), s.name + " · 点一个分类");
            return;
        }
        resolvingSources.add(s.key);
        status.setText("正在分析 " + s.name + " 的分类层级…");
        AppExecutors.network().execute(() -> {
            Api.resolveParents(s, cats);
            Prefs.saveCategoryTree(MainActivity.this, s.key, Api.encodeTree(cats));
            AppExecutors.postMain(() -> {
                resolvingSources.remove(s.key);
                if (categorySource == s && panel == Panel.CATEGORIES) {
                    showCategoryList(topLevel(cats), s.name + " · 点一个分类");
                }
            });
        });
    }

    /** The collectors list their categories as a tree: the top level ones have no parent. */
    private List<Api.Category> topLevel(List<Api.Category> cats) {
        List<Api.Category> out = new ArrayList<>();
        for (Api.Category c : cats) {
            if (c.typePid == 0) {
                out.add(c);
            }
        }
        if (out.isEmpty()) {
            return cats;
        }
        return out;
    }

    /** The sub categories of one top level category. */
    private List<Api.Category> childrenOf(Api.Category parent) {
        List<Api.Category> out = new ArrayList<>();
        List<Api.Category> cats = categorySource == null ? null : classCache.get(categorySource.key);
        if (cats == null) {
            return out;
        }
        for (Api.Category c : cats) {
            if (c.typePid == parent.typeId) {
                out.add(c);
            }
        }
        return out;
    }

    private void showCategoryList(List<Api.Category> cats, String hint) {
        categoryAdapter.setItems(cats);
        if (cats.isEmpty()) {
            status.setText("这个分类下面没有子类");
        } else {
            status.setText(hint + " · " + cats.size() + " 项");
        }
        updateGridFocusTarget();
        focusGrid();
    }

    /** Opens one category: a parent shows its sub categories, a leaf lists its titles. */
    private void openCategory(Api.Category c) {
        if (c == null || categorySource == null) {
            status.setText("先选一个采集站再浏览它的分类");
            return;
        }
        List<Api.Category> kids = childrenOf(c);
        if (!kids.isEmpty()) {
            categoryParent = c;
            showCategoryList(kids, c.typeName + " · 子类");
            return;
        }
        panel = Panel.CATEGORY_VIDEOS;
        currentCategory = c;
        browseSource = categorySource;
        browseType = BROWSE_CATEGORY;
        browseLabel = c.typeName + " · " + (categorySource == null ? "" : categorySource.name);
        browsePage = 1;
        browsePageCount = 1;
        browseTotal = 0;
        browsed.clear();
        results.setAdapter(posterAdapter);
        updateGridSpanCount();
        posterAdapter.setItems(new ArrayList<>());
        moreBtn.setVisibility(View.GONE);
        clearBtn.setVisibility(View.GONE);
        updateGridFocusTarget();

        final int gen = ++generation;
        status.setText("正在读取 " + c.typeName + "…");
        AppExecutors.network().execute(() -> {
            Api.Page p = Api.categoryPage(categorySource, c.typeId, 1);
            AppExecutors.postMain(() -> {
                if (gen != generation) {
                    return;
                }
                applyPage(p, true);
            });
        });
    }

    /** Picks a collector: the shelf shows its contents and its categories become the default. */
    private void selectSource(Sources.Source s) {
        selected = s;
        if (s != null) {
            categorySource = s;
        }
        openShelf();
        runSearch(query);
    }

    // ---------------------------------------------------------------- shelf

    private void runSearch(String q) {
        String next = q == null ? "" : q.trim();
        query = next;
        if (selected == null) {
            mergedSearch(next);
        } else {
            browseReset(next);
        }
    }

    /** The shelf: every enabled collector, merged. */
    private void mergedSearch(String next) {
        final int gen = ++generation;
        found.clear();
        posterAdapter.setItems(new ArrayList<>());
        moreBtn.setVisibility(View.GONE);
        clearBtn.setVisibility(View.GONE);
        updateGridFocusTarget();

        final List<Sources.Source> active = new ArrayList<>();
        for (Sources.Source s : Sources.ALL) {
            if (Prefs.isEnabled(this, s)) {
                active.add(s);
            }
        }
        if (active.isEmpty()) {
            status.setText("没有启用任何采集站");
            return;
        }
        if (!next.isEmpty() && Server.viaProxy() && Server.loggedIn()) {
            status.setText("正在通过实例聚合搜索 " + active.size() + " 个源…");
            AppExecutors.network().execute(() -> {
                final Api.AggregateResult agg = Api.aggregateSearch(next, active);
                AppExecutors.postMain(() -> {
                    if (gen != generation) {
                        return;
                    }
                    if (!agg.ok) {
                        mergedSearchPerSource(gen, next, active);
                        return;
                    }
                    for (Api.Movie m : agg.items) {
                        add(m);
                    }
                    posterAdapter.syncMerged(new ArrayList<>(found.values()));
                    int usable = agg.succeededSourceKeys.size();
                    int failedCount = agg.failedCount;
                    int emptyCount = Math.max(0, active.size() - usable - failedCount);
                    status.setText("已返回 " + found.size() + " 条 · " + usable + "/" + active.size()
                            + " 个源可用" + (emptyCount > 0 ? " · " + emptyCount + " 个源无结果" : "")
                            + (failedCount > 0 ? " · " + failedCount + " 个源连不上" : ""));
                    if (!found.isEmpty()) {
                        focusGridIfInitial();
                    }
                    View current = getCurrentFocus();
                    if (!imeOpen && !drawerOpen && (current == null || current == search)) {
                        focusGrid();
                    }
                });
            });
            return;
        }
        status.setText((next.isEmpty() ? "正在加载 " : "正在搜索 ") + active.size() + " 个源…");
        mergedSearchPerSource(gen, next, active);
    }

    private void mergedSearchPerSource(int gen, String next, List<Sources.Source> active) {

        final int[] done = {0};
        final int[] empty = {0};
        final int[] failed = {0};
        for (final Sources.Source s : active) {
            AppExecutors.network().execute(() -> {
                Api.Page p = cached(next, s);
                AppExecutors.postMain(() -> {
                    if (gen != generation) {
                        return;
                    }
                    if (p.failed) {
                        failed[0]++;
                    } else if (p.items.isEmpty()) {
                        empty[0]++;
                    } else {
                        for (Api.Movie m : p.items) {
                            add(m);
                        }
                        posterAdapter.syncMerged(new ArrayList<>(found.values()));
                        if (!found.isEmpty()) {
                            focusGridIfInitial();
                        }
                    }
                    done[0]++;
                    int usable = done[0] - empty[0] - failed[0];
                    status.setText("已返回 " + found.size() + " 条 · " + usable + "/" + active.size()
                            + " 个源可用" + (empty[0] > 0 ? " · " + empty[0] + " 个源无结果" : "")
                            + (failed[0] > 0 ? " · " + failed[0] + " 个源连不上" : ""));
                    if (done[0] == active.size()) {
                        focusGridIfInitial();
                        // Rebinding the grid drops the focused card, so hand the focus back.
                        View current = getCurrentFocus();
                        if (!imeOpen && !drawerOpen && (current == null || current == search)) {
                            focusGrid();
                        }
                    }
                });
            });
        }
    }

    /** One collector's own catalogue, page by page, so its contents can be browsed. */
    private void browseReset(String next) {
        final Sources.Source s = selected;
        final int gen = ++generation;
        browsed.clear();
        browsePage = 1;
        browsePageCount = 1;
        browseTotal = 0;
        browseSource = s;
        browseType = BROWSE_SEARCH;
        browseLabel = s.name;
        posterAdapter.setItems(new ArrayList<>());
        moreBtn.setVisibility(View.GONE);
        moreBtn.setEnabled(true);
        updateGridFocusTarget();
        status.setText("正在读取 " + s.name + "…");

        AppExecutors.network().execute(() -> {
            Api.Page p = next.isEmpty() ? Api.catalogue(s, 1) : Api.searchPage(s, next, 1);
            AppExecutors.postMain(() -> {
                if (gen != generation) {
                    return;
                }
                applyPage(p, true);
            });
        });
    }

    private void loadMore() {
        final Sources.Source s = browseSource;
        if (s == null || loadingMore) {
            return;
        }
        final int next = browsePage + 1;
        if (next > browsePageCount) {
            return;
        }
        final String q = query;
        final int gen = generation;
        // The button stays enabled so it keeps the D-pad focus while the page loads.
        loadingMore = true;
        status.setText("正在读取 " + browseLabel + " 第 " + next + " 页…");

        AppExecutors.network().execute(() -> {
            Api.Page p;
            if (browseType == BROWSE_CATEGORY) {
                p = Api.categoryPage(s, currentCategory.typeId, next);
            } else {
                p = q.isEmpty() ? Api.catalogue(s, next) : Api.searchPage(s, q, next);
            }
            AppExecutors.postMain(() -> {
                if (gen != generation) {
                    return;
                }
                applyPage(p, false);
            });
        });
    }

    private void applyPage(Api.Page p, boolean replace) {
        loadingMore = false;
        if (p.failed) {
            boolean moreHadFocus = moreBtn.hasFocus();
            moreBtn.setVisibility(View.GONE);
            updateGridFocusTarget();
            if (moreHadFocus && !browsed.isEmpty()) {
                focusGrid();
            }
            status.setText(browseLabel + " · 连不上（网络被阻断或站点已下线）"
                    + (p.error.isEmpty() ? "" : " · " + p.error));
            return;
        }
        int focusedPos = RecyclerView.NO_POSITION;
        if (!replace && results != null) {
            View focusedChild = results.getFocusedChild();
            if (focusedChild != null) {
                focusedPos = results.getChildAdapterPosition(focusedChild);
            }
        }
        if (replace) {
            browsed.clear();
        }
        browsed.addAll(p.items);
        int trimmed = 0;
        while (browsed.size() > MAX_BROWSE) {
            browsed.remove(0);
            trimmed++;
        }
        if (p.page > 0) {
            browsePage = p.page;
        }
        browsePageCount = Math.max(1, p.pageCount);
        browseTotal = p.total;
        if (replace) {
            posterAdapter.setItems(new ArrayList<>(browsed));
        } else if (trimmed > 0) {
            posterAdapter.setItems(new ArrayList<>(browsed));
            if (focusedPos != RecyclerView.NO_POSITION) {
                focusGridPosition(Math.max(0, focusedPos - trimmed));
            }
        } else {
            posterAdapter.appendItems(p.items);
        }

        StringBuilder sb = new StringBuilder(browseLabel);
        sb.append(" · 已显示 ").append(browsed.size()).append(" 条");
        if (browseTotal > 0) {
            sb.append(" · 共 ").append(browseTotal).append(" 条");
        }
        sb.append(" · 第 ").append(browsePage).append("/").append(browsePageCount).append(" 页");
        if (browsed.isEmpty()) {
            sb.append(browseType == BROWSE_CATEGORY ? " · 该分类没有内容" : " · 该源没有内容");
        }
        status.setText(sb.toString());

        boolean moreHadFocus = moreBtn.hasFocus();
        moreBtn.setEnabled(true);
        if (browsePage < browsePageCount) {
            moreBtn.setVisibility(View.VISIBLE);
            moreBtn.setText("更多 (" + browsePage + "/" + browsePageCount + ")");
        } else {
            moreBtn.setVisibility(View.GONE);
            if (moreHadFocus && !browsed.isEmpty()) {
                focusGrid();
            }
        }
        updateGridFocusTarget();
        initialFocusDone = true;

        View current = getCurrentFocus();
        if (replace && !imeOpen && !drawerOpen && (current == null || current == search)) {
            focusGrid();
        }
    }

    /** Per-source results of the current query, kept so switching back and forth is instant. */
    private Api.Page cached(String q, Sources.Source s) {
        String key = q + "\u0000" + s.key;
        Api.Page hit = cache.get(key);
        if (hit != null) {
            return hit;
        }
        Api.Page page = q.isEmpty() ? Api.catalogue(s, 1) : Api.searchPage(s, q, 1);
        if (!page.failed) {
            cache.put(key, page);
        }
        return page;
    }

    private void add(Api.Movie m) {
        if (m == null || TextUtils.isEmpty(m.name)) {
            return;
        }
        String norm = Api.normalizeTitle(m.name);
        if (norm.isEmpty()) {
            norm = m.name.trim();
        }
        Api.Movie existing = found.get(norm);
        String key = norm;
        if (existing != null && isDistinctYear(existing.year, m.year)) {
            key = norm + "|" + m.year.trim();
            existing = found.get(key);
        }
        if (existing != null) {
            appendMirror(existing, copyMovie(m));
            return;
        }
        if (found.size() >= MAX_RESULTS) {
            return;
        }
        Api.Movie hostItem = copyMovie(m);
        appendMirror(hostItem, hostItem);
        found.put(key, hostItem);
    }

    private static Api.Movie copyMovie(Api.Movie src) {
        Api.Movie m = new Api.Movie();
        m.id = src.id;
        m.name = src.name;
        m.pic = src.pic;
        m.content = src.content;
        m.year = src.year;
        m.area = src.area;
        m.type = src.type;
        m.remarks = src.remarks;
        m.playUrl = src.playUrl;
        m.playFrom = src.playFrom;
        m.sourceKey = src.sourceKey;
        m.sourceName = src.sourceName;
        m.sourceUrl = src.sourceUrl;
        m.director = src.director;
        m.actor = src.actor;
        m.typeName = src.typeName;
        m.typeId = src.typeId;
        m.parentTypeId = src.parentTypeId;
        return m;
    }

    private static boolean isDistinctYear(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        String ya = a.trim();
        String yb = b.trim();
        return YEAR_4.matcher(ya).matches() && YEAR_4.matcher(yb).matches() && !ya.equals(yb);
    }

    private static void appendMirror(Api.Movie target, Api.Movie candidate) {
        for (Api.Movie have : target.mirrors) {
            if (have.sourceKey.equals(candidate.sourceKey) && have.id.equals(candidate.id)) {
                return;
            }
        }
        target.mirrors.add(candidate);
    }

    private void openDetail(Api.Movie m) {
        startActivity(MovieExtras.detailIntent(this, m));
    }

    @Override
    public void onBackPressed() {
        if (drawerOpen) {
            closeDrawer();
            return;
        }
        if (panel == Panel.CATEGORY_VIDEOS) {
            if (categoryParent != null) {
                panel = Panel.CATEGORIES;
                Api.Category parent = categoryParent;
                showCategoryList(childrenOf(parent), parent.typeName + " · 子类");
                return;
            }
            openCategories();
            return;
        }
        if (panel == Panel.CATEGORIES) {
            if (categoryParent != null) {
                categoryParent = null;
                List<Api.Category> cats = categorySource == null
                        ? null : classCache.get(categorySource.key);
                showCategoryList(topLevel(cats == null ? new ArrayList<>() : cats),
                        categorySource == null ? "分类" : categorySource.name + " · 点一个分类");
                return;
            }
            openDouban(false);
            return;
        }
        if (panel == Panel.HISTORY || panel == Panel.LIVE) {
            openDouban(false);
            return;
        }
        if (panel == Panel.SHELF && openedFromDouban) {
            openedFromDouban = false;
            openDouban(false);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        dismissScanDialog();
        stopLanServer();
        Server.setListener(null);
    }
}
