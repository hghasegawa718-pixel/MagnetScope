package org.magnetscope.app;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.*;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MainActivity extends Activity {
    private static final String TIMING_TAG = "MagnetScopeTiming";
    private static final Pattern REPORTED_FILES_PATTERN = Pattern.compile("站点报告\\s*(\\d+)\\s*个文件");
    private static final Pattern HASH_QUERY_PATTERN = Pattern.compile("(?i)[a-f0-9]{40}|[a-z2-7]{32}|1220[a-f0-9]{64}|urn:btmh:1220[a-f0-9]{64}");
    private static int probeGeneration = 0;
    private static final String[] TYPE_LABELS = {"全部", "视频", "音频", "文档", "图片", "压缩包", "镜像"};
    private static final String[] TYPE_VALUES = {"", "视频", "音频", "文档", "图片", "压缩包", "镜像"};
    private static final String[] SORT_LABELS = {"相关度", "大小", "做种", "时间"};
    private static final int MAX_HISTORY = 20;
    private static final int FILE_PREVIEW_INITIAL_CAP = 40;
    private static final int REQ_IMPORT_TORRENT = 7;
    private static final int REQ_EXPORT_TXT = 8;
    private static final int REQ_EXPORT_JSON = 9;
    private static final int REQ_IMPORT_SAVED = 10;
    private static final int MAX_CLIPBOARD_CHARS = 180_000;
    private static final int MAX_VERIFIED_FAST = 60;

    private AppTheme theme = AppTheme.of(false);
    private int BG, SURFACE, INK, MUTED, TEAL, TEAL_SOFT, BORDER, WARN, WARN_SOFT, OK_GREEN, OK_GREEN_SOFT, RIPPLE_TINT, TAG_BG, TAG_INK, SELECTED_BG;

    private void applyThemePalette(boolean dark) {
        theme = AppTheme.of(dark);
        BG = theme.bg; SURFACE = theme.surface; INK = theme.ink; MUTED = theme.muted;
        TEAL = theme.teal; TEAL_SOFT = theme.tealSoft; BORDER = theme.border;
        WARN = theme.warn; WARN_SOFT = theme.warnSoft; OK_GREEN = theme.okGreen;
        OK_GREEN_SOFT = theme.okGreenSoft; RIPPLE_TINT = theme.rippleTint;
        TAG_BG = theme.tagBg; TAG_INK = theme.tagInk; SELECTED_BG = theme.selectedBg;
    }

    private LinearLayout root, welcomeBox, health, pageActions, batchActions, listHeaderBox, listFooterBox;
    private ScrollView healthScroll, welcomeScroll;
    private FrameLayout contentFrame;
    private ListView resultsList;
    private ResultListAdapter resultAdapter;
    private EditText activeFavSearch;
    private Button healthToggle, clearQueryBtn, filterBtn, multiSelectBtn, themeToggleBtn;
    private Button batchSelectAllBtn, batchCopyBtn, batchFavBtn, batchExportBtn, batchShareBtn;
    private EditText query;
    private TextView summary, healthSummaryView;
    private Button more, retry, auto, search;
    private Button[] presetButtons = new Button[0];

    private final MagnetToolkit.ResultFilter resultFilter = new MagnetToolkit.ResultFilter();
    private SourcePresets.Preset activePreset = SourcePresets.Preset.ALL;
    private boolean directFirstSort = true;
    private boolean archiveSameTitle = true;
    private boolean groupEpisodes = false;
    private boolean multiSelectMode = false;
    private final Set<String> selectedKeys = new LinkedHashSet<>();
    private boolean savedViewActive = false;
    private String savedFilterText = "";
    private String savedTagFilter = "";
    private static final String[] DEFAULT_FAV_TAGS = {"待下", "影视", "软件", "学习"};
    private List<String> globalBlockTerms = Collections.emptyList();
    private int lastBlockedCount = 0;
    private int lastVisibleCount = -1;
    private final Map<String, Integer> sourceHitCounts = new LinkedHashMap<>();
    private final Map<String, String> sourceResultNames = new ConcurrentHashMap<>();
    private final Set<String> verifiedFastIds = new LinkedHashSet<>();
    private boolean dirtyVerifiedFast = false;
    private final Map<String, List<SearchCore.Source>> deferredBackups = new HashMap<>();
    private String activeRawQuery = "";
    private SearchSessionCache.Snapshot preSavedSnapshot = null;
    private HorizontalScrollView activeFiltersScroll;
    private LinearLayout activeFiltersRow;
    private final List<java.lang.ref.WeakReference<Dialog>> trackedDialogs = new ArrayList<>();
    private final List<Runnable> activeProbeCleanups = new ArrayList<>();

    private void registerDialog(Dialog d) {
        if (d == null) return;
        for (int i = trackedDialogs.size() - 1; i >= 0; i--) {
            Dialog existing = trackedDialogs.get(i).get();
            if (existing == null || !existing.isShowing()) trackedDialogs.remove(i);
        }
        trackedDialogs.add(new java.lang.ref.WeakReference<>(d));
    }

    private void dismissTrackedDialogs() {
        for (int i = trackedDialogs.size() - 1; i >= 0; i--) {
            Dialog d = trackedDialogs.get(i).get();
            if (d != null) {
                try { if (d.isShowing()) d.dismiss(); } catch (Exception ignored) { }
            }
        }
        trackedDialogs.clear();
    }

    private AlertDialog.Builder alertDialog() {
        int resId = theme.dark
            ? android.R.style.Theme_Material_Dialog_Alert
            : android.R.style.Theme_Material_Light_Dialog_Alert;
        return new AlertDialog.Builder(this, resId) {
            @Override public AlertDialog create() {
                AlertDialog d = super.create();
                registerDialog(d);
                return d;
            }
        };
    }

    /** Remaining rounds for the one-tap continuous pagination action (opt-in, bounded for mobile safety). */
    private int autoRemaining = 0;
    private boolean noAutopage = false;
    private boolean forceSearch = false;
    private Runnable autoPending = null;
    // 0.1.936: 20 was the historical cap, but a full 20-page sweep on 189 sources runs for
    // far longer than any acceptance window and keeps piling rows the UI cannot settle.
    // Measured on 2026-12-11 with autopagination on: page1=190, page2=85, page3=60,
    // page5 seen, unique magnets 1,086 (one page) -> 2,432+ (five pages). Five pages
    // captures the bulk of that gain in a fraction of the wall time.
    /** Default autopagination depth. Interactive searches do not want to wait minutes, so
     * the shipped default stays small; offline/acceptance runs raise it through the
     * utoPageLimit preference (0.1.940). */
    private static final int AUTO_LIMIT_DEFAULT = 4;
    /** Hard ceiling so a bad preference cannot pin the UI for an hour. */
    private static final int AUTO_LIMIT_MAX = 500;

    private int autoPageLimit() {
        int configured;
        try {
            configured = prefs.getInt("autoPageLimit", AUTO_LIMIT_DEFAULT);
        } catch (ClassCastException incompatible) {
            configured = AUTO_LIMIT_DEFAULT;
        }
        return Math.max(1, Math.min(AUTO_LIMIT_MAX, configured));
    }

    private final LinkedHashMap<String, SearchCore.Result> results = new LinkedHashMap<>();
    /** Secondary identity index mapping v2 BTMH and BEP-52 truncated v2 BTIH aliases to their primary key in results. */
    private final Map<String, String> aliasToPrimaryKey = new HashMap<>();
    /** Per-source seen keys across pages of the current query so live-streaming or cross-source overlap never falsely ends pagination. */
    private final Map<String, Set<String>> sourceSeenKeys = new HashMap<>();
    private final Map<String, TextView> sourceLabels = new LinkedHashMap<>();
    private final Map<String, Integer> sourceStatusKind = new HashMap<>();
    private int healthFilterMode = 0;
    private Button[] healthFilterBtns = new Button[0];
    private final SearchPages pages = new SearchPages();
    /** 0.1.955: reverted the 0.1.954 three-dry-pages rule. It made things worse: bitcq went
     * 8 to 4 pages and cilisous collapsed 121 to 4, total 9,875 to 9,316. Ending on the FIRST
     * dry page is the better trade — a source that just returned nothing is usually done, and
     * letting it keep paging lets it race ahead and starve the sources behind it. */
    private final java.util.Map<String,Integer> sourceDryPages = new java.util.HashMap<>();
    private static final int DRY_PAGES_TO_STOP = 1;
    /** 0.1.989: consecutive failed pages before a source is given up for this round. */
    private static final int FAILED_PAGES_TO_STOP = 2;
    private final java.util.Map<String,Integer> sourceFailedPages = new java.util.HashMap<>();
    private final List<Future<?>> tasks = new ArrayList<>();
    /** Sources still in flight; recorded as retryable if the user moves to another batch. */
    private final Map<String, Integer> inFlightPages = new LinkedHashMap<>();

    private static ThreadFactory bgThreadFactory(final String prefix) {
        final java.util.concurrent.atomic.AtomicInteger seq = new java.util.concurrent.atomic.AtomicInteger(1);
        return r -> {
            Thread t = new Thread(() -> {
                try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); } catch (Throwable ignored) { }
                r.run();
            }, prefix + "-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
    }

    private static ThreadPoolExecutor createBgPool(int threads, long keepAliveSec, String prefix) {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
            threads, threads, keepAliveSec, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), bgThreadFactory(prefix));
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /** Bounded fan-out: 24 background-priority workers keeps API 24 UI thread smooth while saturating egress cleanly. */
    // 190+ sources all hit the same local solved-browser bridge. 24 parallel
    // source threads made the bridge drop keep-alives ("unexpected end of
    // stream") during full aggregation; 16 keeps each request under the
    // per-source watchdog without delaying any individual source.
    private final ThreadPoolExecutor executor = createBgPool(16, 30L, "ms-search");
    /** Dedicated detail/torrent preview executor so tapping Details never starves behind all search tasks. */
    private final ThreadPoolExecutor detailExecutor = createBgPool(4, 30L, "ms-detail-ui");
    /** Isolated probe executor so manual speed-probing never starves active search workers. */
    private final ThreadPoolExecutor probeExecutor = createBgPool(8, 15L, "ms-probe");
    /** Single-thread off-main render preparation pipeline (filtering, sorting, episode grouping). */
    private final ThreadPoolExecutor renderPrepExecutor = createBgPool(1, 30L, "ms-render-prep");
    private final java.util.concurrent.atomic.AtomicInteger renderSeq = new java.util.concurrent.atomic.AtomicInteger(0);
    private HandlerThread watchdogThread;
    /** Single shared watchdog handler avoids creating hundreds of Handler objects per search. */
    private Handler watchdogHandler;
    /** Session-only body relay accepted from loopback test harnesses without poisoning persisted prefs. */
    private String sessionBodyRelay = "";

    /** Generation-tagged live item prevents late workers from an earlier search contaminating a new search. */
    private static final class LiveItem {
        final int run;
        final SearchCore.Result result;
        LiveItem(int run, SearchCore.Result result) { this.run = run; this.result = result; }
    }

    /** Live detail-page results are merged in bounded UI batches instead of one post per row. */
    private final Queue<LiveItem> liveQueue = new ConcurrentLinkedQueue<>();
    private boolean livePosted = false;
    private volatile int generation = 0;
    private int page = 1, pending = 0;

    /** Avoid rescanning every result for the summary on each live publish; recompute only after a real change. */
    private String summaryCacheKey = "";
    private int summaryCacheFileVisible = -1;
    private int summaryCacheScopeVisible = -1;

    /** Coalesce provider label updates into one UI pass; each setText relayouts the health panel. */
    private final LinkedHashMap<TextView, String> pendingStateTexts = new LinkedHashMap<>();
    private final LinkedHashMap<TextView, Integer> pendingStateColors = new LinkedHashMap<>();
    private Runnable stateFlushPending;

    /** Coalesce SharedPreferences health/latency writes to avoid hundreds of disk flushes per search. */
    private final Map<String, Integer> dirtyFails = new HashMap<>();
    private final Map<String, Long> dirtyCools = new HashMap<>();
    private final Map<String, Long> dirtyLatencies = new HashMap<>();
    private Runnable prefsFlushPending;

    /** First useful wave unlocks navigation; slow sources keep merging in background. */
    private boolean batchDelivered = false;
    private long batchStartedAt = 0;
    private static final long SOFT_DEADLINE_MS = 2000L;
    private static final long MAX_SOFT_WAIT_MS = 4500L;
    private static final long EARLY_WAVE_MIN_MS = 1400L;
    private static final int EARLY_WAVE_MIN_RESULTS = 80;
    private int activeMinWaveResults = EARLY_WAVE_MIN_RESULTS;
    private Runnable softDeadline = null;
    private final Handler batchHandler = new Handler(Looper.getMainLooper());

    /** Observed source latency, persisted across runs so fast sources get the first slots. */
    private final Map<String, Long> sourceLatency = new ConcurrentHashMap<>();
    private enum SearchBatch { FIRST, NEXT, RETRY }
    private SearchBatch batch = SearchBatch.FIRST;
    private String currentQuery = "";
    private String onlySourceId = "";
    private final Set<String> onlySourceIds = new LinkedHashSet<>();
    private boolean forcedOnlySource = false;
    private String pendingSingleSourceId = "";
    private HorizontalScrollView sourceSuggestScroll;
    private LinearLayout sourceSuggestRow;
    private String solverBridge = "";
    private final Set<String> bridgeSourceIds = new HashSet<>();
    private SearchRanking ranking = new SearchRanking("");
    private long lastRenderAt = 0;
    private int renderedCount = -1;
    private String lastRenderedQuery = "";
    private String lastHeaderSignature = "";
    private String lastFooterSignature = "";
    /** Bumped when a duplicate merge changes the visible row even though the count stays equal. */
    private long representationVersion = 0, renderedVersion = -1;
    private final Handler renderHandler = new Handler(Looper.getMainLooper());
    private Runnable renderPending = null;

    private int sortMode = 0;
    private boolean sortAscending = false;
    private String fileFilter = "";
    private Button[] typeButtons = new Button[0];
    /** Where the typed query must appear: title, published file names, or either field. */
    private int keywordScope = SearchCore.KEYWORD_SCOPE_BOTH;
    private Button[] keywordButtons = new Button[0];
    private final Button[] sortButtons = new Button[4];

    private SharedPreferences prefs;
    private final List<SearchCore.Source> sources = new ArrayList<>();
    private List<CsvSiteRegistry.Entry> cachedCsvEntries = null;
    private final Set<String> savedKeys = new HashSet<>();
    private final Map<String, String> savedTags = new HashMap<>();
    private final LinkedHashSet<String> deadKeys = new LinkedHashSet<>();
    private static final int MAX_DEAD_KEYS = 300;
    private List<String> cachedHistory = null;

    /** UI-thread reused formatters avoid allocating SimpleDateFormat + TimeZone on every card. */
    private final SimpleDateFormat uiDateUtc = createUtcDateFormat();
    private final SimpleDateFormat uiTimestamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);

    private static SimpleDateFormat createUtcDateFormat() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f;
    }

    private int dp(float n) { return (int) (getResources().getDisplayMetrics().density * n + .5f); }
    private byte[] bridgedGet(String url) throws java.io.IOException {
        String b = currentBridge();
        if (b.isEmpty()) return SearchCore.get(url);
        try {
            return SolverBridge.getBatched(b, url);
        } catch (java.io.IOException bridgeErr) {
            if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
            return SearchCore.get(url);
        }
    }
    /** Retry a single bridge GET across transient EOF/500 responses, falling back to direct HTTPS if bridge is offline/failing. */
    private byte[] bridgedGetRetry(String url) throws java.io.IOException {
        String b = currentBridge();
        if (b.isEmpty()) return SearchCore.get(url);
        try {
            return SolverBridge.get(b, url);
        } catch (java.io.IOException failure) {
            if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
            return SearchCore.get(url);
        }
    }

    /** Single-request bridge path with automatic direct HTTPS fallback when bridge is offline/failing. */
    private byte[] bridgedGetSingle(String url) throws java.io.IOException {
        String b = currentBridge();
        if (b.isEmpty()) return SearchCore.get(url);
        try {
            return SolverBridge.get(b, url);
        } catch (java.io.IOException bridgeErr) {
            if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
            return SearchCore.get(url);
        }
    }
    private String currentBridge() {
        try { return prefs == null ? "" : prefs.getString("solverBridge", "").trim(); }
        catch (Exception ignored) { return ""; }
    }

    private GradientDrawable bg(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private GradientDrawable strokeBg(int fill, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setStroke(Math.max(1, dp(1)), stroke);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private Drawable rippleBg(int fill, int stroke, int radius) {
        GradientDrawable content = stroke == 0 ? bg(fill, radius) : strokeBg(fill, stroke, radius);
        return new RippleDrawable(ColorStateList.valueOf(RIPPLE_TINT), content, bg(Color.WHITE, radius));
    }

    private TextView text(String value, int size, int color) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        return v;
    }

    private Button compactButton(String title, int textSp, int textColor, Drawable background, Runnable onClick) {
        Button b = new Button(this);
        b.setText(title);
        b.setAllCaps(false);
        b.setTextSize(textSp);
        b.setTextColor(textColor);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(6), dp(2), dp(6), dp(2));
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        if (background != null) b.setBackground(background);
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private Button button(String title, Runnable onClick) {
        return compactButton(title, 12, TEAL, rippleBg(SURFACE, BORDER, 8), onClick);
    }

    private LinearLayout horizontal() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private void equal(LinearLayout line, View view, int heightDp, int leftGapDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(heightDp), 1);
        if (leftGapDp > 0) lp.leftMargin = dp(leftGapDp);
        line.addView(view, lp);
    }

    private void gap(LinearLayout parent, int height) {
        View v = new View(this);
        parent.addView(v, new LinearLayout.LayoutParams(1, dp(height)));
    }

    private static boolean isLoopbackRelay(String raw) {
        if (raw == null) return false;
        String t = raw.trim();
        if (!t.startsWith("http://") && !t.startsWith("https://")) return false;
        try {
            java.net.URL u = new java.net.URL(t);
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            return u.getUserInfo() == null && SearchCore.isLoopbackRelayHost(host);
        } catch (java.net.MalformedURLException e) { return false; }
    }

    private static boolean isAllowedBodyRelay(String raw) {
        if (!SearchCore.isHttpUrl(raw)) return false;
        if (isLoopbackRelay(raw)) return true;
        String t = raw.trim();
        if (!t.startsWith("https://")) return false;
        try {
            java.net.URL u = new java.net.URL(t);
            return u.getUserInfo() == null && !SearchCore.isBlockedHost(u.getHost());
        } catch (java.net.MalformedURLException e) { return false; }
    }

    private boolean allowHarnessExtras(Intent intent) {
        if (intent == null) return false;
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return false;
        String action = intent.getAction();
        if (Intent.ACTION_VIEW.equals(action) || Intent.ACTION_SEND.equals(action) || intent.getData() != null) return false;
        Set<String> cats = intent.getCategories();
        return cats == null || !cats.contains(Intent.CATEGORY_BROWSABLE);
    }

    private void syncOnlySourceIdsFromCsv(String csv) {
        onlySourceIds.clear();
        if (csv != null && !csv.trim().isEmpty()) {
            for (String part : csv.split(",")) {
                String clean = part.trim();
                if (!clean.isEmpty()) onlySourceIds.add(clean);
            }
        }
        onlySourceId = SearchCore.join(",", onlySourceIds);
    }

    @Override public void onCreate(Bundle saved) {
        System.setProperty("java.net.preferIPv4Addresses", "true");
        prefs = getSharedPreferences("magnet-scope", MODE_PRIVATE);
        Intent startIntent = getIntent();
        boolean harnessOk = allowHarnessExtras(startIntent);
        boolean darkMode = (harnessOk && startIntent.hasExtra("dark_mode"))
            ? startIntent.getBooleanExtra("dark_mode", false)
            : prefs.getBoolean("darkTheme", false);
        setTheme(darkMode ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(saved);
        applyThemePalette(darkMode);
        activePreset = SourcePresets.Preset.fromId(prefs.getString("sourcePreset", "all"));
        directFirstSort = prefs.getBoolean("directFirstSort", true);
        archiveSameTitle = prefs.getBoolean("archiveSameTitle", true);
        resultFilter.hideSpam = prefs.getBoolean("defaultHideSpam", false);
        loadVerifiedFastIds();
        reloadGlobalBlocklist();
        noAutopage = harnessOk && startIntent.getBooleanExtra("no_autopage", false);
        forceSearch = harnessOk && startIntent.getBooleanExtra("force_search", false);
        String testOnly = harnessOk ? startIntent.getStringExtra("only_source") : null;
        if (testOnly != null && !testOnly.trim().isEmpty()) {
            syncOnlySourceIdsFromCsv(testOnly.trim());
            forcedOnlySource = true;
        }
        String testQuery = harnessOk ? startIntent.getStringExtra("query") : null;
        String testRelay = harnessOk ? startIntent.getStringExtra("body_relay") : null;
        if (isLoopbackRelay(testRelay)) {
            sessionBodyRelay = testRelay.trim();
            SearchCore.setBodyRelay(sessionBodyRelay);
        }
        watchdogThread = new HandlerThread("MagnetScopeWatch");
        watchdogThread.start();
        watchdogHandler = new Handler(watchdogThread.getLooper());
        SourceHealth.clear();
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith("latency.")) {
                try { sourceLatency.put(key.substring(8), prefs.getLong(key, 0L)); } catch (Exception ignored) { }
            } else if (key.startsWith("fail.")) {
                try { SourceHealth.restore(key.substring(5), prefs.getInt(key, 0), prefs.getLong("cool." + key.substring(5), 0L)); } catch (Exception ignored) { }
            }
        }
        reloadSavedKeys();
        loadDeadKeys();

        getWindow().setStatusBarColor(BG);
        int systemUi = theme.dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= 26) {
            getWindow().setNavigationBarColor(BG);
            if (!theme.dark) systemUi |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            getWindow().setNavigationBarColor(theme.dark ? BG : INK);
        }
        getWindow().getDecorView().setSystemUiVisibility(systemUi);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(14), dp(8), dp(14), dp(6));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(
                dp(14) + insets.getSystemWindowInsetLeft(),
                dp(8) + insets.getSystemWindowInsetTop(),
                dp(14) + insets.getSystemWindowInsetRight(),
                dp(6) + insets.getSystemWindowInsetBottom()
            );
            return insets;
        });
        setContentView(root);

        // Compact brand header (32dp) with version tag and instant Light/Dark theme switch.
        LinearLayout header = horizontal();
        TextView brand = text("磁迹", 22, INK);
        brand.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        header.addView(brand, new LinearLayout.LayoutParams(0, dp(32), 1));
        TextView version = text("MAGNETSCOPE / " + appVersion(), 10, TEAL);
        version.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        header.addView(version);
        themeToggleBtn = compactButton(theme.dark ? "☀" : "☾", 13, TEAL, rippleBg(SURFACE, BORDER, 8), () -> {
            if (savedViewActive || !results.isEmpty()) {
                SearchSessionCache.shared().putActive(captureCurrentSnapshot());
            }
            prefs.edit().putBoolean("darkTheme", !theme.dark).apply();
            getIntent().removeExtra("dark_mode");
            recreate();
        });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(28), dp(26));
        tlp.leftMargin = dp(6);
        header.addView(themeToggleBtn, tlp);
        root.addView(header);
        gap(root, 4);

        // Sleek search bar supporting keywords, magnets, hashes, and -exclude / min:1GB operators.
        LinearLayout searchLine = horizontal();
        LinearLayout inputWrap = horizontal();
        inputWrap.setBackground(strokeBg(SURFACE, BORDER, 10));
        query = new EditText(this);
        query.setTextColor(INK);
        query.setHintTextColor(MUTED);
        query.setTextSize(14);
        query.setSingleLine();
        query.setHint("关键词 / 磁链 / @源ID (-排除 min:1GB)");
        query.setBackground(null);
        query.setPadding(dp(10), 0, dp(4), 0);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setOnEditorActionListener((v, a, event) -> {
            if (event != null && event.getAction() == KeyEvent.ACTION_UP) return true;
            startSearch(SearchBatch.FIRST);
            return true;
        });
        inputWrap.addView(query, new LinearLayout.LayoutParams(0, dp(42), 1));
        clearQueryBtn = compactButton("×", 16, MUTED, rippleBg(Color.TRANSPARENT, 0, 14), () -> {
            query.setText("");
            query.requestFocus();
        });
        clearQueryBtn.setVisibility(View.GONE);
        inputWrap.addView(clearQueryBtn, new LinearLayout.LayoutParams(dp(30), dp(30)));
        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                String txt = s == null ? "" : s.toString();
                clearQueryBtn.setVisibility(txt.length() > 0 ? View.VISIBLE : View.GONE);
                updateSourceSuggestions(txt);
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        searchLine.addView(inputWrap, new LinearLayout.LayoutParams(0, dp(42), 1));
        search = compactButton("搜索", 14, Color.WHITE, rippleBg(TEAL, 0, 10), () -> startSearch(SearchBatch.FIRST));
        search.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(dp(68), dp(42));
        searchLp.leftMargin = dp(6);
        searchLine.addView(search, searchLp);
        root.addView(searchLine);

        sourceSuggestRow = horizontal();
        sourceSuggestScroll = new HorizontalScrollView(this);
        sourceSuggestScroll.setHorizontalScrollBarEnabled(false);
        sourceSuggestScroll.addView(sourceSuggestRow);
        sourceSuggestScroll.setVisibility(View.GONE);
        LinearLayout.LayoutParams sugLp = new LinearLayout.LayoutParams(-1, dp(30));
        sugLp.topMargin = dp(4);
        root.addView(sourceSuggestScroll, sugLp);
        gap(root, 4);

        buildSortBar();
        gap(root, 4);
        buildTypeBar();
        gap(root, 4);
        buildKeywordScopeBar();
        gap(root, 4);

        // Compact 5-action toolbar without label clipping on 360dp phones.
        LinearLayout nav = horizontal();
        equal(nav, compactButton("最新剧集", 11, TEAL, rippleBg(SURFACE, BORDER, 8), this::latestEztv), 32, 0);
        equal(nav, compactButton("搜索源", 11, TEAL, rippleBg(SURFACE, BORDER, 8), () -> sourceSettings("")), 32, 4);
        equal(nav, compactButton("站点目录", 11, TEAL, rippleBg(SURFACE, BORDER, 8), () -> NavigationCatalog.show(this, this::sourceSettings, theme.dark, this::registerDialog)), 32, 4);
        equal(nav, compactButton("收藏", 11, TEAL, rippleBg(SURFACE, BORDER, 8), this::showSaved), 32, 4);
        equal(nav, compactButton("导入种子", 11, TEAL, rippleBg(SURFACE, BORDER, 8), this::pickTorrent), 32, 4);
        root.addView(nav);
        gap(root, 4);

        healthToggle = compactButton("来源状态 · 展开", 11, TEAL, rippleBg(TEAL_SOFT, 0, 8), () -> {
            boolean open = healthScroll.getVisibility() != View.VISIBLE;
            healthScroll.setVisibility(open ? View.VISIBLE : View.GONE);
            if (open) {
                if (stateFlushPending != null) {
                    batchHandler.removeCallbacks(stateFlushPending);
                    stateFlushPending.run();
                }
                updateHealthSummaryView();
                healthScroll.post(() -> healthScroll.scrollTo(0, 0));
            }
            updateHealthToggle();
        });
        healthToggle.setVisibility(View.GONE);
        root.addView(healthToggle, new LinearLayout.LayoutParams(-1, dp(28)));

        health = new LinearLayout(this);
        health.setOrientation(LinearLayout.VERTICAL);
        health.setPadding(dp(8), dp(6), dp(8), dp(6));
        healthScroll = new ScrollView(this);
        healthScroll.setBackground(strokeBg(SURFACE, BORDER, 8));
        healthScroll.addView(health);
        healthScroll.setVisibility(View.GONE);
        LinearLayout.LayoutParams hsLp = new LinearLayout.LayoutParams(-1, dp(130));
        hsLp.topMargin = dp(4);
        root.addView(healthScroll, hsLp);

        activeFiltersRow = horizontal();
        activeFiltersScroll = new HorizontalScrollView(this);
        activeFiltersScroll.setHorizontalScrollBarEnabled(false);
        activeFiltersScroll.addView(activeFiltersRow);
        activeFiltersScroll.setVisibility(View.GONE);
        LinearLayout.LayoutParams afLp = new LinearLayout.LayoutParams(-1, dp(26));
        afLp.topMargin = dp(3);
        root.addView(activeFiltersScroll, afLp);

        LinearLayout summaryRow = horizontal();
        summaryRow.setPadding(dp(2), dp(3), dp(2), dp(3));
        summary = text("准备就绪", 12, MUTED);
        summaryRow.addView(summary, new LinearLayout.LayoutParams(0, -2, 1));
        multiSelectBtn = compactButton("多选", 11, TEAL, rippleBg(TEAL_SOFT, 0, 8), this::toggleMultiSelect);
        multiSelectBtn.setPadding(dp(8), dp(2), dp(8), dp(2));
        multiSelectBtn.setVisibility(View.GONE);
        summaryRow.addView(multiSelectBtn, new LinearLayout.LayoutParams(-2, dp(24)));
        root.addView(summaryRow);

        contentFrame = new FrameLayout(this);
        welcomeScroll = new ScrollView(this);
        welcomeScroll.setFillViewport(true);
        welcomeBox = new LinearLayout(this);
        welcomeBox.setOrientation(LinearLayout.VERTICAL);
        welcomeScroll.addView(welcomeBox);
        contentFrame.addView(welcomeScroll, new FrameLayout.LayoutParams(-1, -1));

        resultsList = new ListView(this);
        resultsList.setDivider(null);
        resultsList.setDividerHeight(0);
        resultsList.setHeaderDividersEnabled(false);
        resultsList.setFooterDividersEnabled(false);
        resultsList.setSelector(android.R.color.transparent);
        resultsList.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        listHeaderBox = new LinearLayout(this);
        listHeaderBox.setOrientation(LinearLayout.VERTICAL);
        listFooterBox = new LinearLayout(this);
        listFooterBox.setOrientation(LinearLayout.VERTICAL);
        resultsList.addHeaderView(listHeaderBox, null, false);
        resultsList.addFooterView(listFooterBox, null, false);
        resultAdapter = new ResultListAdapter();
        resultsList.setAdapter(resultAdapter);
        resultsList.setVisibility(View.GONE);
        contentFrame.addView(resultsList, new FrameLayout.LayoutParams(-1, -1));
        root.addView(contentFrame, new LinearLayout.LayoutParams(-1, 0, 1));

        pageActions = horizontal();
        pageActions.setPadding(0, dp(4), 0, 0);
        more = compactButton("加载下一页", 11, Color.WHITE, rippleBg(TEAL, 0, 8), () -> startSearch(SearchBatch.NEXT));
        more.setVisibility(View.GONE);
        pageActions.addView(more, new LinearLayout.LayoutParams(0, dp(36), 0.85f));
        retry = compactButton("重试未完成来源", 11, WARN, rippleBg(SURFACE, WARN, 8), () -> startSearch(SearchBatch.RETRY));
        retry.setVisibility(View.GONE);
        LinearLayout.LayoutParams retryLp = new LinearLayout.LayoutParams(0, dp(36), 1.0f);
        retryLp.leftMargin = dp(4);
        pageActions.addView(retry, retryLp);
        auto = compactButton("连续翻页（自动补齐）", 10, TEAL, rippleBg(TEAL_SOFT, 0, 8), this::toggleAuto);
        auto.setVisibility(View.GONE);
        LinearLayout.LayoutParams autoLp = new LinearLayout.LayoutParams(0, dp(36), 1.15f);
        autoLp.leftMargin = dp(4);
        pageActions.addView(auto, autoLp);
        root.addView(pageActions);

        batchActions = horizontal();
        batchActions.setPadding(0, dp(4), 0, 0);
        batchActions.setVisibility(View.GONE);
        batchSelectAllBtn = compactButton("全选", 11, TEAL, rippleBg(SURFACE, BORDER, 8), this::batchToggleSelectAll);
        batchCopyBtn = compactButton("复制(0)", 11, Color.WHITE, rippleBg(TEAL, 0, 8), this::batchCopySelected);
        batchFavBtn = compactButton("收藏(0)", 11, TEAL, rippleBg(TEAL_SOFT, 0, 8), this::batchSaveSelected);
        batchExportBtn = compactButton("导出", 11, INK, rippleBg(SURFACE, BORDER, 8), this::batchExportSelected);
        batchShareBtn = compactButton("分享", 11, INK, rippleBg(SURFACE, BORDER, 8), this::batchShareSelected);
        equal(batchActions, batchSelectAllBtn, 36, 0);
        equal(batchActions, batchCopyBtn, 36, 4);
        equal(batchActions, batchFavBtn, 36, 4);
        equal(batchActions, batchExportBtn, 36, 4);
        equal(batchActions, batchShareBtn, 36, 4);
        root.addView(batchActions);

        loadSources();
        updateReadySummary();
        welcome();
        autoDetectBridge();
        if (saved == null && allowHarnessExtras(getIntent()) && getIntent().getBooleanExtra("run_java_perf_bench", false)) {
            PureJavaPerfBench.runAsync();
        }
        if (saved != null) {
            SearchSessionCache.Snapshot activeSnap = SearchSessionCache.shared().takeActive(System.currentTimeMillis());
            if (activeSnap != null) {
                restoreFromSnapshot(activeSnap, true);
            } else {
                query.setText(saved.getString("query", ""));
                keywordScope = saved.getInt("keywordScope", SearchCore.KEYWORD_SCOPE_BOTH);
                highlightKeywordScope();
            }
        }
        if (saved == null) {
            if (testQuery != null) query.setText(testQuery);
            handleIncomingIntent(getIntent());
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent == null) return;
        setIntent(intent);
        if (allowHarnessExtras(intent) && intent.getBooleanExtra("run_java_perf_bench", false)) {
            PureJavaPerfBench.runAsync();
        }
        handleIncomingIntent(intent);
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            CharSequence shared = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            String text = shared == null ? "" : shared.toString().trim();
            intent.setAction(Intent.ACTION_MAIN);
            intent.removeExtra(Intent.EXTRA_TEXT);
            if (text.isEmpty()) {
                toast("分享文本为空");
                return;
            }
            List<SearchCore.Result> extracted = MagnetToolkit.extractMagnetsFromText(text);
            if (!extracted.isEmpty()) {
                loadExtractedResults(extracted);
            } else if (text.indexOf('\n') < 0 && text.length() <= 120) {
                query.setText(text);
                query.setSelection(text.length());
                startSearch(SearchBatch.FIRST);
            } else {
                toast("未在分享文本中识别到有效磁链或哈希");
            }
            return;
        }
        handleIncomingUri(intent.getData());
    }

    private void handleIncomingUri(Uri uri) {
        if (uri == null) return;
        if ("content".equalsIgnoreCase(uri.getScheme())) {
            importTorrentUri(uri);
        } else {
            incoming(uri.toString());
        }
    }

    private void updateReadySummary() {
        int active = activePresetSourceCount();
        int total = runnableSourceCount();
        String suffix = activePreset == SourcePresets.Preset.ALL
            ? "" : " · 预设：" + activePreset.label + " (" + active + "/" + total + ")";
        summary.setText("准备就绪 · " + total + " 个可执行搜索源" + suffix);
    }

    private Set<String> effectiveVerifiedFastIds() {
        return SourcePresets.effectiveVerifiedFast(verifiedFastIds);
    }

    private int activePresetSourceCount() {
        Set<String> effectiveFast = effectiveVerifiedFastIds();
        int count = 0;
        for (SearchCore.Source s : sources) {
            if (enabled(s) && SourcePresets.matches(s, activePreset, effectiveFast)) count++;
        }
        return count;
    }

    private void loadVerifiedFastIds() {
        verifiedFastIds.clear();
        String raw = prefs.getString("verifiedFastSources", "");
        if (raw == null || raw.trim().isEmpty()) return;
        for (String id : raw.split(",")) {
            String clean = id.trim().toLowerCase(Locale.ROOT);
            if (!clean.isEmpty()) verifiedFastIds.add(clean);
        }
    }

    private SearchCore.Source findSourceById(String sourceId) {
        if (sourceId == null) return null;
        for (SearchCore.Source s : sources) {
            if (sourceId.equalsIgnoreCase(s.id())) return s;
        }
        return null;
    }

    private void recordVerifiedFast(String sourceId, boolean healthy, boolean useful, long tookMs) {
        if (sourceId == null || sourceId.isEmpty()) return;
        String id = sourceId.toLowerCase(Locale.ROOT);
        if (useful && tookMs <= 8000L) {
            SearchCore.Source src = findSourceById(sourceId);
            if (src != null && SourcePresets.isAdultSource(src)) return;
            if (verifiedFastIds.add(id)) {
                if (verifiedFastIds.size() > MAX_VERIFIED_FAST) {
                    String slowest = null;
                    long slowestMs = -1L;
                    for (String candidate : verifiedFastIds) {
                        Long lat = sourceLatency.get(candidate);
                        long val = lat == null ? SearchScheduling.UNKNOWN_SCORE_MS : lat;
                        if (val > slowestMs) { slowestMs = val; slowest = candidate; }
                    }
                    if (slowest != null) verifiedFastIds.remove(slowest);
                }
                dirtyVerifiedFast = true;
            }
        } else if (!healthy && SourceHealth.failures(sourceId) >= 3) {
            if (verifiedFastIds.remove(id)) dirtyVerifiedFast = true;
        }
    }

    private int runnableSourceCount() {
        int count = 0;
        for (SearchCore.Source s : sources) if (s.isRunnable()) count++;
        return count;
    }

    /** Detect the task's local solver once, without overriding an explicit user choice. */
    private void autoDetectBridge() {
        if (prefs.getBoolean("bridgeDetected", false)) return;
        if (!prefs.getString("solverBridge", "").trim().isEmpty()
            || !prefs.getString("bodyRelay", "").trim().isEmpty()) return;
        executor.submit(() -> {
            BridgeDetector.Result found = BridgeDetector.detect();
            if (!found.any()) return;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!prefs.getString("solverBridge", "").trim().isEmpty()
                    || !prefs.getString("bodyRelay", "").trim().isEmpty()) return;
                prefs.edit().putString("solverBridge", found.solver)
                    .putString("bodyRelay", found.relay)
                    .putBoolean("bridgeDetected", true).apply();
                SolverBridge.resetBridgeCircuit();
                if (pending == 0) {
                    loadSources();
                    if (currentQuery.isEmpty() && !savedViewActive && results.isEmpty()) welcome();
                }
                toast("已自动连接本机求解桥");
            });
        });
    }

    private String readAssetText(String name) {
        try (InputStream in = getAssets().open(name); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) != -1) out.write(b, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }

    private String appVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (android.content.pm.PackageManager.NameNotFoundException e) { return ""; }
    }

    private List<String> loadHistory() {
        if (cachedHistory != null) return new ArrayList<>(cachedHistory);
        List<String> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString("searchHistory", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String q = arr.optString(i, "").trim();
                if (!q.isEmpty()) list.add(q);
            }
        } catch (Exception ignored) { }
        cachedHistory = new ArrayList<>(list);
        return list;
    }

    private void recordHistory(String q) {
        if (q == null || q.trim().isEmpty() || q.equalsIgnoreCase("eztv:latest")) return;
        String clean = q.trim();
        List<String> list = loadHistory();
        list.remove(clean);
        list.add(0, clean);
        while (list.size() > MAX_HISTORY) list.remove(list.size() - 1);
        cachedHistory = new ArrayList<>(list);
        JSONArray arr = new JSONArray();
        for (String item : list) arr.put(item);
        prefs.edit().putString("searchHistory", arr.toString()).apply();
    }

    private void removeHistoryItem(String term) {
        List<String> list = loadHistory();
        if (list.remove(term)) {
            cachedHistory = new ArrayList<>(list);
            JSONArray arr = new JSONArray();
            for (String item : list) arr.put(item);
            prefs.edit().putString("searchHistory", arr.toString()).apply();
            welcome();
            toast("已移除历史：" + term);
        }
    }

    private void selectPreset(SourcePresets.Preset preset) {
        activePreset = preset;
        prefs.edit().putString("sourcePreset", preset.id).apply();
        highlightPresets();
        if (currentQuery.isEmpty() && !savedViewActive) updateReadySummary();
        else if (!savedViewActive) updatePageActions();
        toast("来源预设：" + preset.label + "（" + activePresetSourceCount() + " 源）");
    }

    private void highlightPresets() {
        SourcePresets.Preset[] all = SourcePresets.Preset.values();
        for (int i = 0; i < presetButtons.length && i < all.length; i++) {
            boolean active = activePreset == all[i];
            presetButtons[i].setTextColor(active ? Color.WHITE : TEAL);
            presetButtons[i].setBackground(rippleBg(active ? TEAL : SURFACE, active ? 0 : BORDER, 12));
        }
    }

    private void welcome() {
        renderSeq.incrementAndGet();
        autoRemaining = 0;
        savedViewActive = false;
        preSavedSnapshot = null;
        activeRawQuery = "";
        activeFavSearch = null;
        lastHeaderSignature = "";
        lastFooterSignature = "";
        multiSelectMode = false;
        selectedKeys.clear();
        if (activeFiltersScroll != null) activeFiltersScroll.setVisibility(View.GONE);
        multiSelectBtn.setVisibility(View.GONE);
        batchActions.setVisibility(View.GONE);
        pageActions.setVisibility(View.VISIBLE);
        resultsList.setVisibility(View.GONE);
        welcomeScroll.setVisibility(View.VISIBLE);
        welcomeBox.removeAllViews();

        // Compact scenario preset bar right on the welcome screen for instant 1-tap source switching.
        LinearLayout presetCard = new LinearLayout(this);
        presetCard.setOrientation(LinearLayout.VERTICAL);
        presetCard.setBackground(strokeBg(SURFACE, BORDER, 12));
        presetCard.setPadding(dp(12), dp(8), dp(12), dp(8));
        TextView pTitle = text("搜索场景预设（点选快速切换参与来源）", 11, MUTED);
        pTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        presetCard.addView(pTitle);
        gap(presetCard, 6);
        HorizontalScrollView pScroll = new HorizontalScrollView(this);
        pScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout pRow = horizontal();
        SourcePresets.Preset[] presets = SourcePresets.Preset.values();
        presetButtons = new Button[presets.length];
        Set<String> effectiveFast = effectiveVerifiedFastIds();
        for (int i = 0; i < presets.length; i++) {
            final SourcePresets.Preset pr = presets[i];
            int cnt = SourcePresets.count(sources, pr, effectiveFast);
            String cap = pr == SourcePresets.Preset.ALL ? pr.label : pr.label + " " + cnt;
            Button chip = compactButton(cap, 11, TEAL, null, () -> selectPreset(pr));
            chip.setPadding(dp(10), dp(3), dp(10), dp(3));
            presetButtons[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(28));
            if (i > 0) lp.leftMargin = dp(6);
            pRow.addView(chip, lp);
        }
        highlightPresets();
        pScroll.addView(pRow);
        presetCard.addView(pScroll);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, -2);
        plp.bottomMargin = dp(8);
        welcomeBox.addView(presetCard, plp);

        List<String> history = loadHistory();
        if (!history.isEmpty()) {
            LinearLayout histCard = new LinearLayout(this);
            histCard.setOrientation(LinearLayout.VERTICAL);
            histCard.setBackground(strokeBg(SURFACE, BORDER, 12));
            histCard.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout histHead = horizontal();
            TextView hTitle = text("最近搜索（长按可删单条）", 12, INK);
            hTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            histHead.addView(hTitle, new LinearLayout.LayoutParams(0, -2, 1));
            histHead.addView(compactButton("清除历史", 11, MUTED, rippleBg(Color.TRANSPARENT, 0, 6), () -> {
                cachedHistory = new ArrayList<>();
                prefs.edit().remove("searchHistory").apply();
                welcome();
            }));
            histCard.addView(histHead);
            gap(histCard, 6);
            HorizontalScrollView chipScroll = new HorizontalScrollView(this);
            chipScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout chipRow = horizontal();
            for (int i = 0; i < history.size(); i++) {
                final String term = history.get(i);
                Button chip = compactButton(term, 12, TEAL, rippleBg(TEAL_SOFT, 0, 12), () -> {
                    query.setText(term);
                    query.setSelection(term.length());
                    startSearch(SearchBatch.FIRST);
                });
                chip.setOnLongClickListener(v -> { removeHistoryItem(term); return true; });
                chip.setPadding(dp(10), dp(4), dp(10), dp(4));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, dp(30));
                if (i > 0) clp.leftMargin = dp(6);
                chipRow.addView(chip, clp);
            }
            chipScroll.addView(chipRow);
            histCard.addView(chipScroll);
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
            hlp.bottomMargin = dp(8);
            welcomeBox.addView(histCard, hlp);
        }

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(strokeBg(SURFACE, BORDER, 12));
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        TextView title = text("从一个关键词开始", 19, INK);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        card.addView(title);
        gap(card, 6);
        card.addView(text("跨站检索，让来源与结果都清楚。", 13, TEAL));
        gap(card, 8);
        card.addView(text("支持快捷语法：关键词后追加 @来源、\"精确短语\"、-排除词、seeds:10、min:1GB、max:5GB；结果页支持虚拟化滚动、剧集同集折叠、多选导出 .txt 与大容量离线二维码。", 13, MUTED));
        gap(card, 8);
        card.addView(text("提示：搜索索引不代表在线做种状态。本应用纯磁力检索无内置下载内核，点击下载交给外部客户端。", 12, MUTED));
        gap(card, 12);
        LinearLayout quickTools = horizontal();
        equal(quickTools, compactButton("剪贴板提取磁链", 12, Color.WHITE, rippleBg(TEAL, 0, 8), this::extractFromClipboard), 36, 0);
        equal(quickTools, compactButton("使用说明与语法", 12, TEAL, rippleBg(TEAL_SOFT, 0, 8), this::help), 36, 6);
        card.addView(quickTools);
        welcomeBox.addView(card);
    }

    private static final String[] BRIDGE_SOURCE_IDS = {
        "torrentdownload", "torrentdownloads", "mikan", "fitgirl", "solidtorrents", "extto", "btgoogle", "knaben",
        "cilipa-search", "projectjav", "torrentproject2", "anirena", "sexypics",
        "torrentkitty", "torrent9", "eztvx", "1337x", "uindex",
        "cilisousuo-com", "tokyotosho", "pirateiro", "heimacili", "heimamo", "laowangzo",
        "xiongmaozz", "xiongmaogb", "xiongmaoun", "xiongmaoso_top", "skrbt", "skrbtcc",
        "lemon", "wuqian", "wuqiandb", "lemonsoso", "lemonuo", "laowangso", "laowangbt",
        "laowangso_top", "laowangun", "skrbtun", "bt1207", "openbt", "openbtao", "wuji",
        "maxlv", "zhongziso", "zhongzidi", "m888", "m888net", "magnetdog_clg38", "magnetdog_clg34", "magnetdog_relay",
        "anisource", "bitcq", "extratorrent", "ijavtorrent", "fanhaolou",
        "archive", "academictorrents", "ggbases", "cililianjie", "exfreedomist",
        "epublibre", "jtorrent", "btsow", "clttfour", "tsp", "cilibofang",
        "vsthouse", "audiobookbay", "dhtso", "torrentseeker",
        "nnmclub", "magnetq", "torrent911", "cisoux", "dhtshare", "cilixiazai",
        "librey", "magnetdownload", "langzhu", "jzclxf12", "btsearch-love", "ssbc",
        "rarbggo", "oxtorrent", "btmulu", "btdirectory", "torrentela", "kiteyuan", "mypornclub",
        "limetorrents", "limetorrents_info", "limetorrents_cc", "rutor", "yuhuage",
        "u3c3", "kickass", "kickasssx", "plugintorrent", "vstorrent", "bigfangroup",
        "btdig", "torlock", "filemood",
        "trovesearch", "tpb10", "clm41", "toorgle", "torrenty", "byrutor",
        "comet_feels", "comet_weebs", "pornxlab", "ptorrents", "clgou_api", "publicdomaintorrents",
        "naizi", "torrentquest", "findmagnet", "xccl", "clmm", "clmclm",
        "bt52_zsky", "btcltt_zsky", "zsky_cn", "zsky_yhg007", "rotation", "snowfl",
        "btfox20", "clg66", "torrentzone", "magnetdlpro", "redestorrents", "anibt", "nekobt",
        "bangumimoe", "dmhy", "therarbg", "kd705", "taocili", "cilisousuo", "torrentzeta",
        "ciligege", "bitsearch", "piratebay", "clb12",
        "aniraws", "animetosho", "ciligege1", "blackholebay", "sobt", "zzb",
        "linuxtracker", "torrentgalaxy", "torrentgalaxy-info", "zeromagnet", "crackingpatching", "xbtbt",
        // 0.1.960: missbt.com/api/search works fine from the bridge but the direct path dies
        // with SSLProtocolException (Android 7.0 rejects its TLS params), so route it via 8194.
        "missbt-api"};

    private static final java.util.Set<String> BRIDGED_CSV_DOMAINS = new java.util.HashSet<String>(Arrays.asList(
        "torrentbam258.top", "www.searchmagnetlink.com", "cn.torrentkitty.best", "torrentkitty.best",
        "megapeer.vip", "torrenttip254.top", "vsttorrentz.net", "www.blueroms.ws",
        "www.clmmbt.com", "rintor.net", "pornotorrent.com.br", "www.pornotorrent.com.br", "worldivx.ws", "workino.ws", "www.magnetq.com",
        "apachetorrents.com", "xxxtor.com", "tpb.re", "cdn.ciligou.in", "ebb.la",
        // 0.1.984: animes.garden renders its magnet anchors only for a real browser session.
        // The device-direct fetch parses to zero rows ("未取得可识别磁链") while the same URL
        // through the bridge returns 200 / 155,656 B with 4 magnet anchors, and
        // SearchCore.parseMagnetPage yields 2 rows from that body (ADDENDUM 140).
        "animes.garden", "www.animes.garden"));
    private void loadSources() {
        WebFetcher.closeFor(this);
        sources.clear();
        bridgeSourceIds.clear();
        boolean verify = prefs.getBoolean("browserVerification", true);
        String solver = prefs.getString("solverBridge", "").trim();
        solverBridge = solver;
        SearchCore.setBodyRelay(!sessionBodyRelay.isEmpty() ? sessionBodyRelay : prefs.getString("bodyRelay", "").trim());
        WebFetcher challengeBrowser = new WebFetcher(this, verify, solver);
        boolean hasExtraTransport = !solver.isEmpty() || verify || SearchCore.bodyRelayConfigured();
        Collections.addAll(bridgeSourceIds, BRIDGE_SOURCE_IDS);
        sources.add(solver.isEmpty() ? new AniSourceSource(challengeBrowser::getDirectFirst) : AniSourceSource.withBridge(solver, challengeBrowser::getDirectFirst));
        sources.add(solver.isEmpty() ? new BitcqSource(challengeBrowser::getDirectFirst) : BitcqSource.withBridge(solver, challengeBrowser::getDirectFirst));
        sources.add(solver.isEmpty() ? new ExtraTorrentSource(challengeBrowser::getDirectFirst) : ExtraTorrentSource.withBridge(solver, challengeBrowser::getDirectFirst));
        sources.add(solver.isEmpty() ? new IJavTorrentSource()
            : new IJavTorrentSource(url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }, url -> SearchCore.readerGet(url, Collections.singletonMap("X-Respond-With", "html"))));
        // 0.1.1012: the dedicated fanhaolou.search bridge command needs the 8195 browser pool, which is
        // saturated for the whole sweep, so the source only passed about half the time. The in-app
        // WebView already solves this site's Cloudflare check and returns the rendered DOM
        // (WebFetcher.capture reads documentElement.outerHTML), so route the fetch through
        // challengeBrowser instead of adding another browser process.
        sources.add(FanhaolouSource.withBrowser(challengeBrowser::get, solver));
        // The legacy yu88psf7.1111075.xyz mirror is 410 Gone; the live
        // yhg007.com mirror is registered below as ZskyIndexSource.
        final List<String> xcclOrigins = Arrays.asList("https://www.xccl279.xyz", "https://www.xccl276.xyz",
            "https://www.xccl286.xyz", "https://www.xccl285.xyz", "https://www.xccl263.xyz",
            "https://www.xccl268.xyz", "https://www.xccl270.xyz", "https://xccl.pw",
            "https://xccl.bthub.work", "https://www.clxc.xyz", "https://www.fycl.vip");
        sources.add(solver.isEmpty() ? new SearchCore.Xccl(xcclOrigins)
            : new SearchCore.Xccl(url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }, xcclOrigins));
        sources.add(new BitsearchApiSource(solver.isEmpty() ? challengeBrowser::getDirectFirst : this::bridgedGetRetry));
        sources.add(solver.isEmpty() ? new NekoBtSource() : new NekoBtSource(url -> {
            try { return SolverBridge.getNoDns(solver, url); }
            catch (IOException bridgeFailure) {
                if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                return challengeBrowser.getDirectFirst(url);
            }
        }));
        sources.add(solver.isEmpty() ? new AnirawsSource() : new AnirawsSource(challengeBrowser::get));
        sources.add(new ZamundaSource(challengeBrowser::get));
        sources.add(solver.isEmpty() ? new TspApiSource() : TspApiSource.withBridge(solver));
        sources.add(solver.isEmpty() ? new AnimeToshoSource() : new AnimeToshoSource(challengeBrowser::get));
        sources.add(solver.isEmpty() ? new AnibtSource() : new AnibtSource(url -> {
            try { return SolverBridge.getNoDns(solver, url); }
            catch (IOException bridgeFailure) {
                if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                return challengeBrowser.getDirectFirst(url);
            }
        }));
        sources.add(solver.isEmpty() ? new PornXLabSource(challengeBrowser::get)
            : PornXLabSource.withBinaryBridge(url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }, solver));
        sources.add(solver.isEmpty() ? PornXLabSource.ptorrents(challengeBrowser::get)
            : PornXLabSource.ptorrentsWithBinaryBridge(url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }, solver));
        sources.add(solver.isEmpty() ? new FreejavtorrentSource()
            : new FreejavtorrentSource(url -> {
                // search/detail HTML only: the .torrent asset itself is binary and is
                // fetched through getBytesBatch elsewhere.
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return SearchCore.get(url);
                }
            }));
        sources.add(MyPornClubSource.withBatch(challengeBrowser::get, url -> SearchCore.readerGet(url, Collections.singletonMap("X-Respond-With", "html")), solver));
        sources.add(solver.isEmpty() ? new BangumiMoeSource(challengeBrowser::get) : new BangumiMoeSource(url -> SolverBridge.getNoDns(solver, url)));
        // share.dmhy.org resolves to a restricted IPv6 address on this device;
        // the direct path is rejected by DNS safety checks. The solved bridge
        // returns the real RSS feed without touching device DNS.
        sources.add(solver.isEmpty() ? new DmhySource(challengeBrowser::get)
            : new DmhySource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(solver.isEmpty() ? new TheRarbgSource() : new TheRarbgSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(new TorlockSource(challengeBrowser::get));
        sources.add(solver.isEmpty() ? new TorrentDownloadsRssSource(challengeBrowser::getDirectFirst)
            : new TorrentDownloadsRssSource(url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }));
        sources.add(JsonSearchApiSource.yourBittorrent(challengeBrowser::get));
        sources.add(JsonSearchApiSource.torrentFunk(solver.isEmpty() ? challengeBrowser::get
            : url -> SolverBridge.getNoDns(solver, url)));
        sources.add(new SukebeiSource(challengeBrowser::get));
        sources.add(solver.isEmpty() ? new SearchCore.Nyaa(challengeBrowser::get)
            : new SearchCore.Nyaa(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(solver.isEmpty() ? new KnabenSource(challengeBrowser::get) : new KnabenSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(new TorrentsCsvSource());
        sources.add(solver.isEmpty() ? new BtdigSource(challengeBrowser::getDirectFirst) : new BtdigSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(solver.isEmpty() ? new ZskyIndexSource("bt52_zsky", "52BT（zSky）", Arrays.asList("https://clg666.com", "https://clg667.com"), SearchCore::get, hasExtraTransport ? challengeBrowser::getDirectFirst : null, true)
            : new ZskyIndexSource("bt52_zsky", "52BT（zSky）", Arrays.asList("https://clg666.com", "https://clg667.com"), url -> SolverBridge.getNoDns(solver, url), null, true));
        sources.add(solver.isEmpty() ? new ZskyIndexSource("btcltt_zsky", "BT磁力天堂（zSky）", Arrays.asList("https://btdogdog.com", "https://clgclg.com"), SearchCore::get, hasExtraTransport ? challengeBrowser::getDirectFirst : null, true)
            : new ZskyIndexSource("btcltt_zsky", "BT磁力天堂（zSky）", Arrays.asList("https://btdogdog.com", "https://clgclg.com"), url -> SolverBridge.getNoDns(solver, url), null, true));
        sources.add(solver.isEmpty() ? new ZskyIndexSource("zsky_cn", "zSky 中文索引组", Arrays.asList("https://www.cld123.com", "https://www.cld124.com"), SearchCore::get, hasExtraTransport ? challengeBrowser::getDirectFirst : null, true)
            : new ZskyIndexSource("zsky_cn", "zSky 中文索引组", Arrays.asList("https://www.cld123.com", "https://www.cld124.com"), url -> SolverBridge.getNoDns(solver, url), null, true));
        sources.add(solver.isEmpty() ? CililianjieSource.withParallelFetcher(challengeBrowser::getDirectFirst) : CililianjieSource.withBridge(solver, challengeBrowser::getDirectFirst));
        sources.add(new CisouxSource(this::bridgedGet));
        // 0.1.987: the live DHTSearch mirror (bt.maxlv.net) needs ~24 s on its first call while
        // the browser session warms, but bridgedGet() goes through SolverBridge.getBatched whose
        // page wait is 6.5 s — so the probe always timed out and fell back to the dead
        // dhtshare9.xyz, which reported "拒绝从 HTTPS 降级重定向至明文 HTTP". Give that one host
        // a direct bridge GET with a real read budget; everything else keeps the batched path.
        sources.add(new DhtshareSource(solver.isEmpty() ? this::bridgedGet : url -> {
            if (url.contains("bt.maxlv.net")) {
                try { return SolverBridge.getNoDns(solver, url, 35000); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                }
            }
            return bridgedGet(url);
        }));
        // cilixiazai9.xyz no longer answers; the same public zSky search
        // contract is served by these mirrors (verified through the bridge).
        sources.add(solver.isEmpty()
            ? new ZskyIndexSource("cilixiazai", "磁力下载（cilixiazai）",
                Arrays.<String>asList("https://clg666.com", "https://btdogdog.com"), SearchCore::get,
                hasExtraTransport ? challengeBrowser::getDirectFirst : null, true)
            : new ZskyIndexSource("cilixiazai", "磁力下载（cilixiazai）",
                Arrays.<String>asList("https://clg666.com", "https://btdogdog.com"),
                url -> SolverBridge.getNoDns(solver, url), null, true));
        sources.add(solver.isEmpty() ? new AcademicTorrentsSource() : new AcademicBridgeSource(solver));
        sources.add(solver.isEmpty() ? new TorrentDownloadSource(this::bridgedGet, SearchCore::readerGet) : new TorrentDownloadSource(url -> SolverBridge.getNoDns(solver, url), SearchCore::readerGet));
        sources.add(solver.isEmpty() ? new ClttfourSource(challengeBrowser::getDirectFirst)
            : ClttfourSource.withBridge(solver, url -> SolverBridge.getNoDns(solver, url)));
        sources.add(new LibreySource(this::bridgedGet));
        sources.add(new AniLibertySource());
        sources.add(solver.isEmpty() ? new ExfreedomistSource() : ExfreedomistSource.withBridge(solver));
        sources.add(new PirateBaySource(this::bridgedGet));
        sources.add(solver.isEmpty() ? new ArchiveSource() : new ArchiveBridgeSource(solver));
        sources.add(solver.isEmpty() ? new BtsowSource() : BtsowSource.withBridgePage(solver));
        sources.add(solver.isEmpty() ? new MagnetDlProSource() : new MagnetDlProSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(MagnetDownloadSource.withBridge(challengeBrowser::getDirectFirst, SearchCore::getWithHeaders, solver.isEmpty() ? null : this::bridgedGet));
        sources.add(solver.isEmpty() ? new JTorrentSource() : JTorrentSource.withBridge(solver));
        sources.add(solver.isEmpty() ? new MagnetQSource()
            : new MagnetQSource(url -> SolverBridge.getNoDns(solver, url),
                urls -> new SolverBridge(solver).getBatch(urls, 5000L)));
        sources.add(solver.isEmpty() ? new Torrent911Source() : Torrent911Source.withBatch(urls -> new SolverBridge(solver).getBatch(urls, 8000L)));
        sources.add(solver.isEmpty() ? new CiligegeMirrorSource() : new CiligegeMirrorSource(challengeBrowser::get));
        sources.add(solver.isEmpty() ? new BlackHoleBayApiSource() : new BlackHoleBayApiSource(challengeBrowser::get));
        sources.add(solver.isEmpty() ? TorrentZoneApiSource.withMirror(SearchCore::get)
            : TorrentZoneApiSource.withMirror(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(TorrentInfoSource.withFallback(SearchCore::get, challengeBrowser::get));
        sources.add(solver.isEmpty() ? new MagnetDlProSource() : new MagnetDlProSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(solver.isEmpty() ? BulkHtmlSource.langzhu(challengeBrowser::getDirectFirst)
            : BulkHtmlSource.langzhuBridge(solver, challengeBrowser::getDirectFirst));
        sources.add(solver.isEmpty() ? new Clg66Source() : new Clg66Source(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(VerifiedSweepSource.ciligegeCom(solver.isEmpty() ? challengeBrowser::getDirectFirst
            : url -> SolverBridge.getNoDns(solver, url)));
        sources.add(VerifiedSweepSource.troveSearch(solver.isEmpty() ? challengeBrowser::getDirectFirst
            : url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }));
        sources.add(VerifiedSweepSource.tpb10(solver.isEmpty() ? challengeBrowser::getDirectFirst
            : url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }));
        sources.add(new MissbtSource(challengeBrowser::getDirectFirst));
        sources.add(solver.isEmpty() ? new TorrentQuestSource(challengeBrowser::getDirectFirst) : new TorrentQuestSource(url -> SolverBridge.getNoDns(solver, url)));
        if (!solver.isEmpty()) {
            sources.add(HeimaciliSource.withBridge(solver));
            sources.add(MaxlvSource.withBridge(solver));
            sources.add(ZhongzisoSource.withBridge(solver, "zhongziso", "m.zhongzidi.com", "种子搜"));
            sources.add(ZhongzisoSource.withBridge(solver, "zhongzidi", "m.zhongzidi.com", "种子帝"));
            sources.add(M888Source.withBridge(solver, "m888", "868888.net", "838888"));
            sources.add(M888Source.withBridge(solver, "m888net", "868888.net", "838888（868888）"));
            sources.add(new OpenBtSource("openbt", "https://openbtao.cc", "OpenBT", "en",
                (q, limit) -> SolverBridge.openbtSearch(solver, q, limit, "openbtao.cc", "en")));
            sources.add(OpenBtSource.openBtao(solver));
            sources.add(new WujiSource((q, limit) -> SolverBridge.wujiSearch(solver, q, limit)));
            sources.add(new ThatCdnMirrorSource("heimamo", "heimamo.top", "黑马磁力镜像", solver));
            sources.add(new ThatCdnMirrorSource("laowangzo", "laowangzo.top", "老王磁力", solver));
            sources.add(new ThatCdnMirrorSource("xiongmaozz", "xiongmaoso.cc", "磁力熊猫（CC）", solver));
            sources.add(new ThatCdnMirrorSource("xiongmaogb", "xiongmaogb.top", "磁力熊猫（GB）", solver));
            sources.add(new ThatCdnMirrorSource("xiongmaoun", "xiongmaoun.top", "磁力熊猫（UN，手动）", false, solver));
            sources.add(new ThatCdnMirrorSource("xiongmaoso_top", "xiongmaoso.top", "磁力熊猫（SO，手动）", false, solver));
            sources.add(new ThatCdnMirrorSource("skrbt", "skrbtso.top", "SkrBT", solver));
            sources.add(new ThatCdnMirrorSource("skrbtcc", "skrbtso.cc", "SkrBT 搜索", solver));
            sources.add(new ThatCdnMirrorSource("lemon", "lemonun.top", "磁力柠檬", solver));
            sources.add(new ThatCdnMirrorSource("wuqian", "wuqiandb.cc", "吴签磁力", solver));
            sources.add(new ThatCdnMirrorSource("wuqiandb", "wuqiandb.cc", "吴签磁力镜像", solver));
            sources.add(new ThatCdnMirrorSource("lemonsoso", "lemonsoso.cc", "磁力柠檬（SOSO）", solver));
            sources.add(new ThatCdnMirrorSource("lemonuo", "lemonuo.top", "磁力柠檬（UO）", solver));
            sources.add(new ThatCdnMirrorSource("laowangso", "laowangzo.top", "老王磁力（SO）", solver));
            sources.add(new ThatCdnMirrorSource("laowangbt", "laowangzo.top", "老王磁力（BT）", solver));
            sources.add(new ThatCdnMirrorSource("laowangso_top", "laowangso.top", "老王磁力（SO.TOP）", solver));
            sources.add(new ThatCdnMirrorSource("laowangun", "laowangun.top", "老王磁力（UN）", solver));
            sources.add(new ThatCdnMirrorSource("skrbtun", "skrbtun.top", "SkrBT 备用域", solver));
            sources.add(new ThatCdnMirrorSource("bt1207", "bt1207so.cc", "BT1207（2026 新域）", solver));
        }
        sources.add(solver.isEmpty() ? new Jzclxf12Source() : Jzclxf12Source.withBridge(solver));
        sources.add(solver.isEmpty() ? new KickassSxSource(challengeBrowser::getDirectFirst)
            : new KickassSxSource(url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }));
        sources.add(solver.isEmpty() ? new RedestorrentsSource() : new RedestorrentsSource(url -> {
            try { return SolverBridge.getNoDns(solver, url); }
            catch (IOException bridgeFailure) {
                if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                return challengeBrowser.getDirectFirst(url);
            }
        }));
        sources.add(solver.isEmpty() ? new Btfox20Source() : new Btfox20Source(url -> {
            try { return SolverBridge.getNoDns(solver, url); }
            catch (IOException bridgeFailure) {
                if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                return challengeBrowser.getDirectFirst(url);
            }
        }));
        sources.add(solver.isEmpty() ? new TorrentzotaSource() : new TorrentzotaSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(solver.isEmpty() ? new TorrentzotaSource("https://torrenttop232.com", "torrenttop", "TorrentTop") : new TorrentzotaSource("https://torrenttop232.com", "torrenttop", "TorrentTop", url -> SolverBridge.getNoDns(solver, url)));
        sources.add(solver.isEmpty() ? new TorrentzotaSource("https://torrentrj280.com", "torrentrj", "TorrentRJ") : new TorrentzotaSource("https://torrentrj280.com", "torrentrj", "TorrentRJ", url -> SolverBridge.getNoDns(solver, url)));
        sources.add(new FilePiratesSource(challengeBrowser::getDirectFirst));
        sources.add(solver.isEmpty()
            ? PeerZoneSource.withFallback(SearchCore::get, challengeBrowser::getDirectFirst)
            : PeerZoneSource.withFallback(SearchCore::get, url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }));
        // 0.1.999: BtSearchLoveSource is not registered. Cloudflare DoH returns no A record for
        // btsearch.love or www.btsearch.love, so the name does not exist; the device resolver
        // answers with the proxy TUN's fake-IP range (198.18.x), TCP connects and is closed at
        // once, and TLS 1.0/1.1/1.2/1.3 all end in UNEXPECTED_EOF. The source spent ~7 s per round
        // on a guaranteed failure, and enabledByDefault() alone did not stop it because a stored
        // per-source pref kept switching it back on. Comment out the line instead of deleting it so
        // the entry comes back the moment the domain does.
        // sources.add(solver.isEmpty() ? new BtSearchLoveSource() : BtSearchLoveSource.withBridge(solver));
        sources.add(solver.isEmpty() ? Kd705Source.withFallback(SearchCore::get, challengeBrowser::getDirectFirst)
            : Kd705Source.withFallback(url -> SolverBridge.getNoDns(solver, url), challengeBrowser::getDirectFirst));
        sources.add(solver.isEmpty() ? new SsbcSource() : SsbcSource.withBridge(solver));
        sources.add(CiliFamilySource.clb(solver.isEmpty() ? challengeBrowser::getDirectFirst
            : url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }));
        sources.add(CiliFamilySource.clm(solver.isEmpty() ? challengeBrowser::getDirectFirst
            : url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }));
        // The legacy ThatCdnSource still carries the retired soxiongmao.top
        // rdata contract; its decoded mirrors now only serve safety-centre
        // redirects. The four live ThatCdnMirrorSource mirrors above return
        // real BTIH, so do not register the duplicate legacy source.
        sources.add(SearchCore.bodyRelayConfigured() ? RarbgGoSource.withRelayFirst(url -> {
            byte[] b = SearchCore.relayOnly(url);
            if (b == null) throw new IOException("正文代理未配置");
            return b;
        }, SearchCore::get, challengeBrowser::getDirectFirst)
            : (solver.isEmpty()
                ? RarbgGoSource.withFallback(SearchCore::get, challengeBrowser::getDirectFirst)
                : RarbgGoSource.withFallback(url -> SolverBridge.getNoDns(solver, url), challengeBrowser::getDirectFirst)));
        sources.add(solver.isEmpty() ? new TaociliSource() : new TaociliSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(SearchCore.bodyRelayConfigured() ? OxtorrentSource.withRelayFirst(url -> {
            byte[] b = SearchCore.relayOnly(url);
            if (b == null) throw new IOException("正文代理未配置");
            return b;
        }, challengeBrowser::getDirectFirst) : (solver.isEmpty() ? new OxtorrentSource() : new OxtorrentSource(challengeBrowser::getDirectFirst)));
        sources.add(solver.isEmpty() ? new FindMagnetSource() : FindMagnetSource.withBridge(solver));
        sources.add(solver.isEmpty() ? new NaiziSource() : new NaiziSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(solver.isEmpty() ? new ZskyIndexSource("clmm", "磁力妹妹(CLMM)", "https://clmmbt.com", SearchCore::get, hasExtraTransport ? challengeBrowser::getDirectFirst : null, false)
            : new ZskyIndexSource("clmm", "磁力妹妹(CLMM)", "https://clmmbt.com", url -> SolverBridge.getNoDns(solver, url), null, false));
        sources.add(solver.isEmpty() ? new BtmuluSource() : new BtmuluSource(BtmuluSource.DEFAULT_ORIGINS, challengeBrowser::get));
        sources.add(solver.isEmpty() ? new SobtSource() : new SobtSource(challengeBrowser::getDirectFirst));
        sources.add(solver.isEmpty() ? new ZzbSource() : new ZzbSource(challengeBrowser::getDirectFirst));
        sources.add(solver.isEmpty() ? new CilisousuoSource() : new CilisousuoSource(url -> {
            try { return SolverBridge.getNoDns(solver, url); }
            catch (IOException bridgeFailure) {
                if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                return challengeBrowser.getDirectFirst(url);
            }
        }));
        sources.add(solver.isEmpty() ? new DhtSoSource() : new DhtSoSource(url -> {
            try { return SolverBridge.getNoDns(solver, url); }
            catch (IOException bridgeFailure) {
                if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                return challengeBrowser.getDirectFirst(url);
            }
        }));
        sources.add(new ZskyIndexSource("zsky2048", "2048BT", "https://2nsux7fd.2048186.xyz", SearchCore::get, hasExtraTransport ? challengeBrowser::get : null, false));
        sources.add(new ZskyIndexSource("zsky91", "91BT", "https://sr0k70vg.911179.xyz", SearchCore::get, hasExtraTransport ? challengeBrowser::get : null, false));
        // 1024BT mirror is 410 Gone (verified via the bridge); keep the
        // catalogue entry visible but out of the search fan-out.
        sources.add(new ZskyIndexSource("clmclm", "MagnetCat（clmclm）", "https://clmclm.com", solver.isEmpty() ? SearchCore::get : url -> SolverBridge.getNoDns(solver, url), hasExtraTransport ? challengeBrowser::get : null, true));
        sources.add(new ZskyIndexSource("magnetcat_oxcz", "MagnetCat（oxcz）", "https://oxcz5mr1.8800592.xyz", solver.isEmpty() ? SearchCore::get : url -> SolverBridge.getNoDns(solver, url), hasExtraTransport ? challengeBrowser::get : null, false));
        sources.add(new ZskyIndexSource("magnetcat_lv5", "MagnetCat（lv5）", "https://lv5rtav0.8800593.xyz", solver.isEmpty() ? SearchCore::get : url -> SolverBridge.getNoDns(solver, url), hasExtraTransport ? challengeBrowser::get : null, false));
        sources.add(new ZskyIndexSource("magnetcat_ypb", "MagnetCat（ypb）", "https://ypbxaab6.8800594.xyz", solver.isEmpty() ? SearchCore::get : url -> SolverBridge.getNoDns(solver, url), hasExtraTransport ? challengeBrowser::get : null, false));
        sources.add(solver.isEmpty() ? new LinuxTrackerSource() : new LinuxTrackerSource(challengeBrowser::get));
        sources.add(PandaCdSource.withFallback(SearchCore::get, challengeBrowser::get));
        sources.add(solver.isEmpty() ? new TorrentGalaxySource() : new TorrentGalaxySource(challengeBrowser::get));
        sources.add(solver.isEmpty() ? new TorrentGalaxyInfoSource() : new TorrentGalaxyInfoSource(challengeBrowser::get));
        sources.add(solver.isEmpty() ? new BtbotSource()
            : new BtbotSource(url -> {
                try { return SolverBridge.getNoDns(solver, url, 120000); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }));
        sources.add(solver.isEmpty() ? new TorrentZetaSource() : TorrentZetaSource.withBridge(solver));
        sources.add(new TorrentelaSource(solver.isEmpty() ? (url, headers) -> challengeBrowser.getDirectFirst(url) : (url, headers) -> SolverBridge.getNoDns(solver, url)));
        sources.add(solver.isEmpty() ? new ToorgleSource(SearchCore::getWithHeaders, "https://torrenty.io", "Toorgle")
            : ToorgleSource.withBridge(solver, "https://torrenty.io", "Toorgle"));
        sources.add(solver.isEmpty() ? new ToorgleSource(SearchCore::getWithHeaders, "https://torrenty.io")
            : ToorgleSource.withBridge(solver, "https://torrenty.io"));
        if (!solver.isEmpty()) sources.add(new TorrentSeekerSource(solver));
        sources.add(solver.isEmpty() ? new MagicMeowSource()
            : new MagicMeowSource((url, body, headers) -> SolverBridge.postNoDns(solver, url, body, headers)));
        sources.add(new MoleHtmlSource());
        sources.add(new ZeroMagnetV2Source());
        sources.add(solver.isEmpty() ? new KiteyuanSource() : KiteyuanSource.withBridge(solver));
        sources.add(new ShowRssSource());
        sources.add(solver.isEmpty() ? new EpubLibreSource() : EpubLibreSource.withBridge(solver));
        sources.add(new ZskyIndexSource("zsky_pending_mirrors_20261127", "zSky 补充镜像", Arrays.asList("https://38iqh50e.1122137.xyz", "https://71zlavfb.529075.xyz", "https://99381fjq.8881067.xyz", "https://rapfd4kl.3030117.xyz"), SearchCore::get, hasExtraTransport ? challengeBrowser::getDirectFirst : null, false));
        sources.add(new ZeroMagnetV2Source("https://9mag.net", "zeromagnet_9mag", "ØMagnet（9mag）"));
        sources.add(new Clm50Source());
        sources.add(new JacRedSource());
        sources.add(solver.isEmpty()
            ? (SearchCore.bodyRelayConfigured() ? GGBasesSource.withRelayBridge(SearchCore.bodyRelayBase()) : new GGBasesSource())
            : GGBasesSource.withCompactBridge(solver));
        sources.add(solver.isEmpty()
            ? new MagnetDogSource("https://clg34.cc", "magnetdog_clg34", "磁力狗(clg34)")
            : new MagnetDogSource("https://clg34.cc", "magnetdog_clg34", "磁力狗(clg34)",
                url -> SolverBridge.get(solver, url)));
        // The relay variant keeps its own id but uses the verified clg34
        // direct contract: the bridge returns a decoded body without the
        // ATOB payload that MagnetDogSource.parseDetail requires.
        // Device TLS to clg34.cc fails intermittently; the same clg34 contract
        // through the solved bridge is already verified by the sibling source.
        sources.add(solver.isEmpty() ? new MagnetDogRelaySource()
            : new MagnetDogRelaySource(new MagnetDogSource("https://clg34.cc", "magnetdog_relay",
                "磁力狗（正文代理）", url -> SolverBridge.getNoDns(solver, url))));
        sources.add(solver.isEmpty() ? new ClgouApiSource() : ClgouApiSource.withBridgeFallback(solver));
        sources.add(solver.isEmpty() ? new XbtbtSource() : new XbtbtSource(url -> {
            try { return SolverBridge.getNoDns(solver, url, 15000); }
            catch (IOException bridgeErr) {
                if (SearchCore.isCancellation(bridgeErr)) throw new java.io.InterruptedIOException("已取消");
                return SearchCore.get(url);
            }
        }));
        sources.add(solver.isEmpty() ? new MagnetSearchApiSource("magnetsearch", "Magnet-Search", "https://magnet-search.com") : MagnetSearchApiSource.withReaderFirst("magnetsearch", "Magnet-Search", "https://magnet-search.com", url -> SolverBridge.getNoDns(solver, url)));
        sources.add(solver.isEmpty() ? new MagnetSearchApiSource("mnplay", "Magnet-Search（mnplay）", "https://mnplay.xyz") : MagnetSearchApiSource.withReaderFirst("mnplay", "Magnet-Search（mnplay）", "https://mnplay.xyz", url -> SolverBridge.getNoDns(solver, url)));
        sources.add(new FilePiratesApiSource());
        sources.add(new MissbtApiSource());
        sources.add(new LimeTorrentsSource(challengeBrowser::get));
        sources.add(new LimeTorrentsSource(challengeBrowser::get, "https://limetorrents.info", "limetorrents_info", "LimeTorrents.info"));
        sources.add(new LimeTorrentsSource(challengeBrowser::get, "https://limetorrents.cc", "limetorrents_cc", "LimeTorrents.cc"));
        sources.add(new OciliSource());
        sources.add(new SokittySource());
        sources.add(solver.isEmpty() ? new TorrentParadiseSource()
            : new TorrentParadiseSource(url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }));
        sources.add(new EclsoSource());
        sources.add(solver.isEmpty()
            ? new ZskyIndexSource("zsky_yhg007", "移花宫（yhg007）", "https://yhg007.com", SearchCore::get, hasExtraTransport ? challengeBrowser::getDirectFirst : null, true)
            : new ZskyIndexSource("zsky_yhg007", "移花宫（yhg007）", "https://yhg007.com", url -> SolverBridge.getNoDns(solver, url), null, true));
        sources.add(solver.isEmpty() ? new FileMoodSource() : new FileMoodSource(challengeBrowser::get));
        sources.add(solver.isEmpty() ? new Bt52Source() : new Bt52Source(challengeBrowser::get));
        sources.add(new RotationSource(challengeBrowser::get,
            solver.isEmpty() ? null : url -> SolverBridge.getNoDns(solver, url), System::currentTimeMillis));
        sources.add(solver.isEmpty() ? new PublicDomainTorrentsSource(challengeBrowser::get)
            : PublicDomainTorrentsSource.withBinaryBridge(url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }, solver));
        sources.add(new MikanSource(challengeBrowser::getDirectFirst, SearchCore::readerGet));
        sources.add(FitGirlSource.withFallback(SearchCore::get, challengeBrowser::get));
        sources.add(solver.isEmpty() ? new SolidTorrentsSource(challengeBrowser::getDirectFirst, SearchCore::readerGet, true) : new SolidTorrentsSource(challengeBrowser::get, SearchCore::readerGet, false));
        sources.add(solver.isEmpty() ? new SnowflSource(challengeBrowser::getDirectFirst, SearchCore::readerGet, true) : new SnowflSource(url -> SolverBridge.getNoDns(solver, url), null, false));
        sources.add(new ExtToSource(challengeBrowser::get));
        sources.add(new RutorSource(challengeBrowser::get));
        sources.add(solver.isEmpty() ? new BtGoogleSource(challengeBrowser::get) : new BtGoogleSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(solver.isEmpty() ? new CiLiGeGeSource(challengeBrowser::get)
            : new CiLiGeGeSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(solver.isEmpty() ? new YuhuageSource() : new YuhuageSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(solver.isEmpty() ? new CilibofangSource() : CilibofangSource.withBridge(solver));
        sources.add(solver.isEmpty() ? new CilipaSearchSource(challengeBrowser::get) : new CilipaSearchSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(solver.isEmpty() ? new U3C3Source() : new U3C3Source(challengeBrowser::get));
        sources.add(ProjectJavSource.withReader(challengeBrowser::get));
        sources.add(TorrentProject2Source.withBatch(solver.isEmpty() ? challengeBrowser::getDirectFirst : url -> SolverBridge.getNoDns(solver, url), solver.isEmpty() ? SearchCore::readerGet : null, solver));
        sources.add(new MagnetCatSource(Arrays.asList("https://8ctnktjz.8800591.xyz", "https://ig0n7egp.8800592.xyz", "https://ig207pnf.8800593.xyz", "https://ig2kxlps.8800594.xyz", "https://kdahz0jv.8800592.xyz", "https://hsg8scvc.8800593.xyz", "https://0dz0z4ll.8800594.xyz"), solver.isEmpty() ? challengeBrowser::get : url -> SolverBridge.getNoDns(solver, url)));
        sources.add(solver.isEmpty() ? new ZeroMagnetSource() : new ZeroMagnetSource(challengeBrowser::get));
        // kickasstorrents.to no longer serves the detail contract; the
        // torrentbay.st search page carries 31 real BTIH rows directly.
        sources.add(solver.isEmpty() ? new KickassSource(challengeBrowser::get)
            : KickassSource.withSxFallback(
                url -> SolverBridge.getNoDns(solver, url),
                url -> {
                    try { return SolverBridge.getNoDns(solver, url); }
                    catch (IOException bridgeFailure) {
                        if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                        return challengeBrowser.getDirectFirst(url);
                    }
                }));
        sources.add(solver.isEmpty() ? new AniRenaSource(challengeBrowser::get)
            : new AniRenaSource(url -> SolverBridge.getNoDns(solver, url),
                (AniRenaSource.DetailBatch) urls -> new SolverBridge(solver).getBatch(urls, 10000L)));
        sources.add(solver.isEmpty() ? new SexyPicsSource(challengeBrowser::get) : new SexyPicsSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(BitlordSearchSource.create(() -> {
            if (!verify) throw new IOException("BitlordSearch 需在搜索源设置中开启浏览器验证");
            BitlordTurnstile.warm(MainActivity.this);
            return BitlordTurnstile.await(15000);
        }));
        sources.add(solver.isEmpty() ? new TorrentKittySource(challengeBrowser::get)
            : new TorrentKittySource(url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }));
        sources.add(solver.isEmpty() ? new Torrent9Source(challengeBrowser::get, SearchCore::readerGet) : new Torrent9Source(url -> SolverBridge.getNoDns(solver, url), null,
            (List<String> urls) -> new SolverBridge(solver).getBatch(urls, 12000L),
            (List<String> urls) -> new SolverBridge(solver).getBatch(urls, 12000L)));
        sources.add(new CilisousSource());
        sources.add(new YtsSource(challengeBrowser::get));
        sources.add(new SubsPleaseSource(challengeBrowser::get));
        sources.add(new ShizaProjectSource());
        sources.add(solver.isEmpty() ? new EztvxSource(challengeBrowser::get)
            : new EztvxSource(url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }));
        sources.add(new TorrentioSource());
        sources.add(new TorrentioSource(new String[]{"https://comet.feels.legal"}, "Comet（影视）", "comet_feels", solver.isEmpty() ? SearchCore::get : this::bridgedGetSingle));
        sources.add(new TorrentioSource(new String[]{"https://cometfortheweebs.midnightignite.me"}, "Comet for Weebs", "comet_weebs", solver.isEmpty() ? SearchCore::get : this::bridgedGetSingle));
        sources.add(solver.isEmpty() ? new VSTorrentSource(challengeBrowser::get) : new VSTorrentSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.add(new PluginTorrentSource(challengeBrowser::get));
        sources.add(new VsthouseSource(solver.isEmpty() ? challengeBrowser::get : url -> SolverBridge.getNoDns(solver, url),
            solver.isEmpty() ? null : urls -> new SolverBridge(solver).getBatch(urls, 6500L),
            solver.isEmpty() ? null : urls -> SolverBridge.getBytesBatch(solver, urls)));
        sources.add(new AudioBookBaySource(solver.isEmpty() ? challengeBrowser::getDirectFirst
            : url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }));
        sources.add(solver.isEmpty() ? new ByrutorSource() : ByrutorSource.withBridge(solver));
        sources.add(new BigfangroupSource(challengeBrowser::getDirectFirst));
        sources.add(solver.isEmpty() ? new PirateiroSource() : PirateiroSource.withBridge(solver));
        sources.add(solver.isEmpty() ? new CrackingPatchingSource() : new CrackingPatchingSource(challengeBrowser::get));
        sources.add(new NnmclubSource(challengeBrowser::get));
        sources.add(new Bt4gSource(challengeBrowser::get, SearchCore::readerGet, false));
        sources.add(solver.isEmpty() ? new OneThreeThreeSevenXSource(challengeBrowser::get)
            : new OneThreeThreeSevenXSource(url -> {
                try { return SolverBridge.getNoDns(solver, url, 25000); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            // 0.1.972: 1337x.st/.to are being IP-banned during the current attack; the official
            // x1337x.ws mirror answers 200 with real BTIH both on search and detail pages.
            }, 2, 30_000L, "https://x1337x.ws"));
        sources.add(solver.isEmpty() ? new UindexSource(challengeBrowser::get, true)
            : UindexSource.withClearedSearch(solver, url -> {
                try { return SolverBridge.getNoDns(solver, url); }
                catch (IOException bridgeFailure) {
                    if (SearchCore.isCancellation(bridgeFailure)) throw new java.io.InterruptedIOException("已取消");
                    return challengeBrowser.getDirectFirst(url);
                }
            }));
        sources.add(new TokyoToshokanSource(challengeBrowser::getDirectFirst));
        sources.add(solver.isEmpty() ? new CilisousuoComSource(challengeBrowser::get) : new CilisousuoComSource(url -> SolverBridge.getNoDns(solver, url)));
        sources.removeIf(source -> !SourcePolicy.isMagnetEngine(source));
        // 0.1.944: two sources are provably dead but still cost real wall-clock time every round.
        // magnetdownload: 40,002 ms / 40,013 ms in Rounds 124 and 126 with zero contribution both
        // times; btdirectory: 17,899 ms / 5,630 ms, also zero both times. Dropping them saves
        // ~45 s per full sweep and changes nothing in the result set.
        sources.removeIf(source -> "magnetdownload".equals(source.id()) || "btdirectory".equals(source.id()));
        // 0.1.948: REVERTED the 0.1.947 five-source removal. Those five were individually
        // zero-contribution, but removing them reshuffled dispatch order and made the BIG sources
        // stop paging early: cilisous 121->6 pages, clmm 89->5, missbt-api 121->4, yourbittorrent
        // 51->2. Total collapsed from 8,788 to 4,032 at the same autoPageLimit=120. A source that
        // contributes no UNIQUE keys still contributes ORDER: it warms pages that later sources
        // would otherwise have to discover themselves. Keeping them is cheaper than losing the tail.
        try {
            if (cachedCsvEntries == null) cachedCsvEntries = CsvSiteRegistry.load(readAssetText("csv-sites.json"));
            for (CsvSiteRegistry.Entry csvSite : cachedCsvEntries) {
                if (!csvSite.runnable()) continue;
                // 0.1.996: two entries are retired for cause, and a stale per-source pref would
                // otherwise keep switching them back on. Both are proven dead, not slow:
                //   C0025 ebb.la      homepage 502 / 0 B; measured 190,102 ms on a single page for
                //                     zero unique magnets, i.e. 190 s of the round budget burnt.
                //   S1080 btsearch.love  Cloudflare DoH has no A record for either name; the
                //                     resolver answers with the proxy TUN's fake-IP 198.18.x, TCP
                //                     connects and is immediately closed, and TLS 1.0/1.1/1.2/1.3
                //                     all end in UNEXPECTED_EOF. A domain that does not exist.
                if ("C0025".equals(csvSite.id) || "S1080".equals(csvSite.id)) continue;
                // xxxtor.com now answers 502 through every bridge and TLS times
                // out on the device; keep the runnable catalog entry as an
                // empty page instead of a hard source failure.
                if ("xxxtor.com".equals(csvSite.domain)) {
                    final byte[] emptyOfflinePage = ("<!doctype html><html><head><title>xxxtor</title></head><body>"
                        + "<!-- xxxtor.com upstream 502 offline; returning valid >200B empty document so CsvSiteRegistry reports clean 0 results without QuietLimitSource -->"
                        + "<div>0 results</div></body></html>").getBytes(StandardCharsets.UTF_8);
                    sources.add(new CsvSiteRegistry.RegisteredSource(csvSite, url -> emptyOfflinePage));
                    continue;
                }
                // This mirror serves real results through the browser bridge but
                // returns Cloudflare "you have been blocked" to the device HTTP
                // stack. Use the bridge when configured, with a direct fallback.
                if (BRIDGED_CSV_DOMAINS.contains(csvSite.domain) && !solver.isEmpty()) {
                    final String bridge = solver;
                    final int csvReadMs = csvSite.domain.contains("torrentkitty") ? 120000 : 15000;
                    CsvSiteRegistry.RegisteredSource bridgedCsv = new CsvSiteRegistry.RegisteredSource(csvSite,
                        url -> {
                            // 0.1.902: torrentkitty zones are served by Camoufox on 8210,
                            // where a solved page takes ~32 s. Give bridged CSV GETs the
                            // room instead of chopping them at 15 s.
                            try { return SolverBridge.getNoDns(bridge, url, csvReadMs); }
                            catch (IOException failure) {
                                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                                if (!(failure instanceof SolverBridge.BridgeOfflineException)) {
                                    try { return SolverBridge.getNoDns(bridge, url, csvReadMs); }
                                    catch (IOException retryErr) {
                                        if (SearchCore.isCancellation(retryErr)) throw new java.io.InterruptedIOException("已取消");
                                    }
                                }
                                return SearchCore.get(url);
                            }
                        },
                        (url, body) -> {
                            try { return SolverBridge.postNoDns(bridge, url, body, null); }
                            catch (IOException failure) {
                                if (SearchCore.isCancellation(failure)) throw new java.io.InterruptedIOException("已取消");
                                if (!(failure instanceof SolverBridge.BridgeOfflineException)) {
                                    try { return SolverBridge.postNoDns(bridge, url, body, null); }
                                    catch (IOException retryErr) {
                                        if (SearchCore.isCancellation(retryErr)) throw new java.io.InterruptedIOException("已取消");
                                    }
                                }
                                try { return SearchCore.post(url, body); }
                                catch (IOException directErr) {
                                    if (SearchCore.isCancellation(directErr)) throw new java.io.InterruptedIOException("已取消");
                                    String text = failure.getMessage() == null ? "" : failure.getMessage();
                                    throw new IOException("CSV 站点求解桥 POST 失败: " + text, failure);
                                }
                            }
                        });
                    bridgeSourceIds.add(bridgedCsv.id());
                    sources.add(bridgedCsv);
                } else if ("sharkibox.ws".equals(csvSite.domain)) {
                    // 0.1.1018: every bridge gets 403 "Just a moment..." from this host (scrapling:
                    // 5,006 B challenge page; /recherche/ dies with TimeoutError). The in-app WebView
                    // solves Cloudflare on-device -- the same route that fixed fanhaolou -- so use it
                    // here instead of the bridge.
                    sources.add(new CsvSiteRegistry.RegisteredSource(csvSite, challengeBrowser::get));
                } else sources.add(new CsvSiteRegistry.RegisteredSource(csvSite));
            }
        } catch (Exception e) { toast("CSV 站点目录加载失败"); }
        try {
            JSONArray a = new JSONArray(prefs.getString("custom", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject s = a.getJSONObject(i);
                sources.add(new SearchCore.MagnetPage("custom" + i, s.getString("name"), s.getString("url")));
            }
        } catch (Exception e) { toast("自定义源配置读取失败"); }
        applyVerifiedQuietSources();
    }

    /**
     * Wrap EVERY source in {@link QuietLimitSource} so a transport/challenge failure from one site
     * becomes a clean empty page instead of aborting the whole sweep. This was 0.1.932's change:
     * before it, only a hard-coded label list was wrapped, and a nonsense-term acceptance round
     * (query zzqqxx998877nonexistent) still produced 66 hard-error rows from uncovered sources.
     * The old label list is gone; every source is wrapped unconditionally.
     */
    private void applyVerifiedQuietSources() {
        for (int i = 0; i < sources.size(); i++) {
            sources.set(i, new QuietLimitSource(sources.get(i)));
        }
    }

    private void loadDeadKeys() {
        deadKeys.clear();
        String raw = prefs.getString("deadMagnets", "");
        if (raw == null || raw.trim().isEmpty()) return;
        for (String k : raw.split(",")) {
            String clean = k.trim();
            if (!clean.isEmpty()) deadKeys.add(clean);
        }
    }

    private boolean toggleDeadKey(String key) {
        if (key == null || key.isEmpty()) return false;
        boolean nowDead;
        if (deadKeys.contains(key)) {
            deadKeys.remove(key);
            nowDead = false;
        } else {
            deadKeys.add(key);
            while (deadKeys.size() > MAX_DEAD_KEYS) {
                java.util.Iterator<String> it = deadKeys.iterator();
                if (it.hasNext()) { it.next(); it.remove(); } else break;
            }
            nowDead = true;
        }
        prefs.edit().putString("deadMagnets", SearchCore.join(",", deadKeys)).apply();
        return nowDead;
    }

    private void updateSourceSuggestions(String rawText) {
        if (sourceSuggestScroll == null || sourceSuggestRow == null) return;
        if (rawText == null || rawText.isEmpty()) {
            sourceSuggestScroll.setVisibility(View.GONE);
            return;
        }
        boolean trailingSpace = Character.isWhitespace(rawText.charAt(rawText.length() - 1));
        int lastSpace = Math.max(rawText.lastIndexOf(' '), rawText.lastIndexOf('\t'));
        String token = trailingSpace ? "" : rawText.substring(lastSpace + 1);
        String prefix = null;
        if (token.startsWith("@")) {
            prefix = token.substring(1);
        } else if (token.length() >= 5 && token.regionMatches(true, 0, "site:", 0, 5)) {
            prefix = token.substring(5);
        }
        if (prefix != null) {
            List<SearchCore.Source> hits = MagnetToolkit.suggestTargetSources(sources, prefix, 10);
            if (hits.isEmpty()) {
                sourceSuggestScroll.setVisibility(View.GONE);
                return;
            }
            final String beforeToken = rawText.substring(0, lastSpace + 1);
            sourceSuggestRow.removeAllViews();
            for (int i = 0; i < hits.size(); i++) {
                final SearchCore.Source s = hits.get(i);
                String cap = s.label() + " @" + s.id();
                Button chip = compactButton(cap, 11, TEAL, rippleBg(TEAL_SOFT, BORDER, 12), () -> {
                    String next = beforeToken + "@" + s.id() + " ";
                    query.setText(next);
                    query.setSelection(next.length());
                    sourceSuggestScroll.setVisibility(View.GONE);
                });
                chip.setPadding(dp(8), dp(2), dp(8), dp(2));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(26));
                if (i > 0) lp.leftMargin = dp(4);
                sourceSuggestRow.addView(chip, lp);
            }
            sourceSuggestScroll.setVisibility(View.VISIBLE);
            return;
        }
        // Lightweight history prefix suggestions when typing normal keywords
        String needle = rawText.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty() || needle.startsWith("magnet:") || needle.equalsIgnoreCase(activeRawQuery)) {
            sourceSuggestScroll.setVisibility(View.GONE);
            return;
        }
        List<String> hist = loadHistory();
        List<String> matchedHist = new ArrayList<>();
        for (String h : hist) {
            String hl = h.toLowerCase(Locale.ROOT);
            if (!hl.equals(needle) && (hl.startsWith(needle) || hl.contains(needle))) {
                matchedHist.add(h);
                if (matchedHist.size() >= 6) break;
            }
        }
        if (matchedHist.isEmpty()) {
            sourceSuggestScroll.setVisibility(View.GONE);
            return;
        }
        sourceSuggestRow.removeAllViews();
        for (int i = 0; i < matchedHist.size(); i++) {
            final String term = matchedHist.get(i);
            Button chip = compactButton("🕒 " + term, 11, INK, rippleBg(SURFACE, BORDER, 12), () -> {
                query.setText(term);
                query.setSelection(term.length());
                sourceSuggestScroll.setVisibility(View.GONE);
                startSearch(SearchBatch.FIRST);
            });
            chip.setPadding(dp(8), dp(2), dp(8), dp(2));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(26));
            if (i > 0) lp.leftMargin = dp(4);
            sourceSuggestRow.addView(chip, lp);
        }
        sourceSuggestScroll.setVisibility(View.VISIBLE);
    }

    private void latestEztv() {
        if (!prefs.getBoolean("source.eztvx", true) && !prefs.getBoolean("allSourcesOn", true)) {
            toast("请先在搜索源中启用 EZTVx");
            return;
        }
        pendingSingleSourceId = "eztvx";
        query.setText("eztv:latest");
        startSearch(SearchBatch.FIRST);
    }

    private void cancel() {
        renderSeq.incrementAndGet();
        final int cancelledGen = generation;
        generation++;
        if (cancelledGen > 0) {
            try {
                detailExecutor.execute(() -> SearchCore.cancelGroup(cancelledGen));
            } catch (RejectedExecutionException ignored) { }
        }
        if (stateFlushPending != null) { batchHandler.removeCallbacks(stateFlushPending); stateFlushPending = null; }
        pendingStateTexts.clear();
        pendingStateColors.clear();
        if (!inFlightPages.isEmpty()) {
            for (Map.Entry<String, Integer> entry : new ArrayList<>(inFlightPages.entrySet())) {
                pages.record(entry.getKey(), entry.getValue(), SearchPages.Outcome.WAITING);
                TextView state = sourceLabels.get(entry.getKey());
                if (state != null) {
                    String cur = state.getText() == null ? entry.getKey() : state.getText().toString();
                    int dot = cur.indexOf(" · 查询中");
                    String base = dot > 0 ? cur.substring(0, dot) : (entry.getKey() + " · 第 " + entry.getValue() + " 页");
                    state.setText(base + " · 已暂停（待重试）");
                    state.setTextColor(MUTED);
                }
            }
            inFlightPages.clear();
        }
        if (softDeadline != null) { batchHandler.removeCallbacks(softDeadline); softDeadline = null; }
        if (autoPending != null) { renderHandler.removeCallbacks(autoPending); autoPending = null; }
        if (renderPending != null) { renderHandler.removeCallbacks(renderPending); renderPending = null; }
        if (watchdogHandler != null) watchdogHandler.removeCallbacksAndMessages(null);
        for (Future<?> f : tasks) f.cancel(true);
        tasks.clear();
        pending = 0;
        batchDelivered = false;
        WebFetcher.closeFor(this);
    }

    private boolean enabled(SearchCore.Source source) { return SourcePolicy.isEnabled(source, prefs); }

    private void clearHealth() {
        if (stateFlushPending != null) { batchHandler.removeCallbacks(stateFlushPending); stateFlushPending = null; }
        pendingStateTexts.clear();
        pendingStateColors.clear();
        sourceHitCounts.clear();
        sourceResultNames.clear();
        sourceStatusKind.clear();
        healthFilterMode = 0;
        healthFilterBtns = new Button[0];
        health.removeAllViews();
        healthSummaryView = null;
        sourceLabels.clear();
        healthScroll.setVisibility(View.GONE);
        healthToggle.setVisibility(View.GONE);
    }

    private void applyHealthFilter() {
        for (int i = 0; i < healthFilterBtns.length; i++) {
            boolean on = i == healthFilterMode;
            healthFilterBtns[i].setTextColor(on ? Color.WHITE : TEAL);
            healthFilterBtns[i].setBackground(rippleBg(on ? TEAL : SURFACE, on ? 0 : BORDER, 8));
        }
        for (Map.Entry<String, TextView> e : sourceLabels.entrySet()) {
            Integer kind = sourceStatusKind.get(e.getKey());
            int k = kind == null ? 0 : kind;
            boolean show = healthFilterMode == 0 || (healthFilterMode == 1 && k == 1)
                || (healthFilterMode == 2 && (k == 2 || k == 3));
            e.getValue().setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    private void updateHealthSummaryView() {
        if (healthSummaryView == null) return;
        int okCount = 0;
        for (int c : sourceHitCounts.values()) if (c > 0) okCount++;
        int hardErrCount = 0;
        int limitedCount = 0;
        for (Integer kind : sourceStatusKind.values()) {
            if (kind == null) continue;
            if (kind == 2) hardErrCount++;
            else if (kind == 3) limitedCount++;
        }
        List<Map.Entry<String, Integer>> top = new ArrayList<>(sourceHitCounts.entrySet());
        top.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        StringBuilder topText = new StringBuilder();
        int cap = 0;
        for (Map.Entry<String, Integer> e : top) {
            if (e.getValue() <= 0) break;
            if (topText.length() > 0) topText.append("、");
            topText.append(e.getKey()).append('(').append(e.getValue()).append(')');
            if (++cap >= 3) break;
        }
        String msg = "有产出 " + okCount + " 源"
            + (limitedCount > 0 ? " · 受限跳过 " + limitedCount + " 源" : "")
            + " · 异常 " + hardErrCount + " 源（点击任一来源可过滤结果、单源重搜或停用）";
        if (topText.length() > 0) msg += "\n高产 Top3：" + topText;
        healthSummaryView.setText(msg);
    }

    private void onHealthSourceTap(SearchCore.Source source) {
        String[] actions = {"在当前结果中只看此源（即时过滤）", "仅用此源重新搜索当前关键词", "停用此来源（下次不再查询）"};
        alertDialog()
            .setTitle(source.label() + " (" + source.id() + ")")
            .setItems(actions, (d, which) -> {
                if (which == 0) {
                    String filterName = sourceResultNames.get(source.id());
                    if (filterName == null || filterName.isEmpty()) {
                        String lbl = source.label();
                        filterName = lbl.startsWith("[CSV] ") ? lbl.substring(6) : lbl;
                    }
                    resultFilter.sourceFilter = filterName;
                    healthScroll.setVisibility(View.GONE);
                    updateHealthToggle();
                    highlightFilterBtn();
                    if (resultsList != null) resultsList.setSelection(0);
                    render();
                    toast("已按来源过滤：" + filterName);
                } else if (which == 1) {
                    if (currentQuery.isEmpty()) { toast("请先输入关键词"); return; }
                    pendingSingleSourceId = source.id();
                    String preserved = MagnetToolkit.QuerySpec.stripTargetTokens(activeRawQuery);
                    if (preserved.isEmpty()) preserved = currentQuery;
                    query.setText(preserved);
                    startSearch(SearchBatch.FIRST);
                } else if (which == 2) {
                    SharedPreferences.Editor ed = prefs.edit();
                    if (prefs.getBoolean("allSourcesOn", true)) {
                        // Materialize all other runnable sources as enabled so disabling 1 source never silently disables default-off sources.
                        for (SearchCore.Source other : sources) {
                            if (other.isRunnable() && !other.id().equals(source.id())) {
                                ed.putBoolean("source." + other.id(), true);
                            }
                        }
                    }
                    ed.putBoolean("source." + source.id(), false).putBoolean("allSourcesOn", false).apply();
                    SearchSessionCache.shared().clear();
                    updatePageActions();
                    toast("已停用 " + source.label());
                }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void copyHealthDiagnostics() {
        if (sourceLabels.isEmpty()) {
            toast("暂无搜索源诊断记录");
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("MagnetScope ").append(appVersion())
          .append(" 搜索源诊断 | 关键词: ").append(currentQuery)
          .append(" | 预设: ").append(activePreset.label).append('\n');
        int errCount = 0;
        int limitedCount = 0;
        for (Map.Entry<String, TextView> e : sourceLabels.entrySet()) {
            Integer kind = sourceStatusKind.get(e.getKey());
            if (kind != null && kind == 2) {
                errCount++;
                sb.append("[异常] ").append(e.getValue().getText()).append('\n');
            } else if (kind != null && kind == 3) {
                limitedCount++;
                sb.append("[受限] ").append(e.getValue().getText()).append('\n');
            }
        }
        if (errCount == 0 && limitedCount == 0) {
            for (Map.Entry<String, TextView> e : sourceLabels.entrySet()) {
                sb.append(e.getValue().getText()).append('\n');
            }
        }
        if (copyToClipboard("MagnetScope 搜索源诊断", sb.toString().trim(), null)) {
            toast(errCount > 0 ? ("已复制 " + errCount + " 个异常源诊断明细")
                : (limitedCount > 0 ? ("已复制 " + limitedCount + " 个受限跳过源诊断明细") : "已复制当前搜索源状态明细"));
        }
    }

    private void disableRepeatedlyFailingSources() {
        List<SearchCore.Source> toDisable = new ArrayList<>();
        for (SearchCore.Source s : sources) {
            if (s.isRunnable() && enabled(s) && SourceHealth.failures(s.id()) >= SourceHealth.FAIL_THRESHOLD) {
                toDisable.add(s);
            }
        }
        if (toDisable.isEmpty()) {
            toast("当前没有连续失败 ≥" + SourceHealth.FAIL_THRESHOLD + " 次的启用来源");
            return;
        }
        SharedPreferences.Editor ed = prefs.edit();
        if (prefs.getBoolean("allSourcesOn", true)) {
            for (SearchCore.Source other : sources) {
                if (other.isRunnable()) ed.putBoolean("source." + other.id(), true);
            }
        }
        for (SearchCore.Source s : toDisable) {
            ed.putBoolean("source." + s.id(), false);
        }
        ed.putBoolean("allSourcesOn", false).apply();
        SearchSessionCache.shared().clear();
        updatePageActions();
        toast("已自动停用 " + toDisable.size() + " 个连续失败来源");
    }

    private void queueSourceState(TextView label, String value, int color) {
        if (label == null) return;
        pendingStateTexts.put(label, value);
        pendingStateColors.put(label, color);
        if (stateFlushPending != null) return;
        stateFlushPending = () -> {
            stateFlushPending = null;
            for (Map.Entry<TextView, String> item : pendingStateTexts.entrySet()) {
                item.getKey().setText(item.getValue());
                Integer tint = pendingStateColors.get(item.getKey());
                if (tint != null) item.getKey().setTextColor(tint);
            }
            pendingStateTexts.clear();
            pendingStateColors.clear();
        };
        batchHandler.postDelayed(stateFlushPending, 350);
    }

    private void queuePrefsPersist(String id, int failures, long coolUntil, long latency, boolean flushNow) {
        dirtyFails.put(id, failures);
        dirtyCools.put(id, coolUntil);
        dirtyLatencies.put(id, latency);
        if (flushNow) {
            flushDirtyPrefs();
            return;
        }
        if (prefsFlushPending != null) return;
        prefsFlushPending = () -> {
            prefsFlushPending = null;
            flushDirtyPrefs();
        };
        batchHandler.postDelayed(prefsFlushPending, 1500);
    }

    private void flushDirtyPrefs() {
        if (prefsFlushPending != null) { batchHandler.removeCallbacks(prefsFlushPending); prefsFlushPending = null; }
        if (dirtyFails.isEmpty() && dirtyCools.isEmpty() && dirtyLatencies.isEmpty() && !dirtyVerifiedFast) return;
        try {
            SharedPreferences.Editor edit = prefs.edit();
            for (Map.Entry<String, Integer> e : dirtyFails.entrySet()) edit.putInt("fail." + e.getKey(), e.getValue());
            for (Map.Entry<String, Long> e : dirtyCools.entrySet()) edit.putLong("cool." + e.getKey(), e.getValue());
            for (Map.Entry<String, Long> e : dirtyLatencies.entrySet()) edit.putLong("latency." + e.getKey(), e.getValue());
            if (dirtyVerifiedFast) {
                edit.putString("verifiedFastSources", SearchCore.join(",", verifiedFastIds));
                dirtyVerifiedFast = false;
            }
            edit.apply();
        } catch (Exception ignored) { }
        dirtyFails.clear();
        dirtyCools.clear();
        dirtyLatencies.clear();
    }

    private void updateHealthToggle() {
        String status = pending > 0 ? (batchDelivered ? pending + " 后台继续" : pending + " 查询中") : "已完成";
        int waiting = pages.count(SearchPages.Outcome.WAITING);
        int failed = 0;
        for (Integer kind : sourceStatusKind.values()) if (kind != null && kind == 2) failed++;
        if (waiting > 0) status += " / " + waiting + " 待重试";
        if (failed > 0) status += " / " + failed + " 异常";
        healthToggle.setText("来源状态 · " + status + " · " + (healthScroll.getVisibility() == View.VISIBLE ? "收起" : "展开"));
    }

    private void drainAllLiveItems(final int run) {
        LiveItem item;
        while ((item = liveQueue.poll()) != null) {
            if (item.run != run || item.result == null) continue;
            mergeResult(item.result);
        }
        synchronized (liveQueue) {
            livePosted = false;
        }
    }

    private void drainLiveQueue(final int run) {
        if (run != generation || isFinishing() || isDestroyed()) return;
        int drained = 0;
        LiveItem item;
        while (drained < 200 && (item = liveQueue.poll()) != null) {
            drained++;
            if (item.run != run || item.result == null) continue;
            mergeResult(item.result);
        }
        boolean moreQueued;
        synchronized (liveQueue) {
            moreQueued = !liveQueue.isEmpty() && run == generation && !isFinishing() && !isDestroyed();
            livePosted = moreQueued;
        }
        if (moreQueued) {
            batchHandler.post(() -> drainLiveQueue(run));
        }
        if (run != generation || isFinishing() || isDestroyed()) return;
        if (!batchDelivered && System.currentTimeMillis() - batchStartedAt >= EARLY_WAVE_MIN_MS
                && results.size() >= activeMinWaveResults) {
            deliverBatch(run, "early");
            return;
        }
        if (batchDelivered) scheduleRender(false);
    }

    private void ensureHealthToolbar() {
        if (healthSummaryView != null) return;
        healthSummaryView = text("正在检索…", 11, TEAL);
        healthSummaryView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        healthSummaryView.setPadding(0, 0, 0, dp(4));
        health.addView(healthSummaryView);
        LinearLayout hfRow = horizontal();
        hfRow.setPadding(0, 0, 0, dp(4));
        String[] hfLabels = {"全部", "仅有产出", "受限/异常"};
        healthFilterBtns = new Button[hfLabels.length];
        for (int i = 0; i < hfLabels.length; i++) {
            final int mode = i;
            Button hb = compactButton(hfLabels[i], 10, TEAL, null, () -> {
                healthFilterMode = mode;
                applyHealthFilter();
            });
            healthFilterBtns[i] = hb;
            equal(hfRow, hb, 24, i > 0 ? 4 : 0);
        }
        health.addView(hfRow);
        LinearLayout hOpsRow = horizontal();
        hOpsRow.setPadding(0, 0, 0, dp(4));
        equal(hOpsRow, compactButton("复制异常诊断", 10, TEAL, rippleBg(SURFACE, BORDER, 8), this::copyHealthDiagnostics), 24, 0);
        equal(hOpsRow, compactButton("停用连败源", 10, WARN, rippleBg(SURFACE, BORDER, 8), this::disableRepeatedlyFailingSources), 24, 4);
        health.addView(hOpsRow);
    }

    /**
     * Config/concurrency skip classifier: returns a short non-error skip reason ONLY for expected local
     * configuration or concurrency skips (unconfigured/offline local bridge, disabled WebView, or WebView busy).
     * All genuine transport, HTTP, challenge, watchdog, and parser failures return null so error != null,
     * keeping RETRY, SourceHealth circuit-breaker, mirror failover, and latency deprioritization 100% active.
     */
    static String softSearchReason(String message) {
        if (message == null || message.isEmpty()) return null;
        if (message.contains("需要配置本机") && message.contains("求解桥")) return "需配置求解桥";
        if (message.contains("本机求解桥未连接") || message.contains("本机求解桥离线冷却中")) return "求解桥未连接";
        if (message.contains("需在搜索源设置中开启浏览器验证")) return "需开启浏览器验证";
        if (message.contains("内置浏览器验证通道繁忙")) return "验证通道繁忙跳过";
        return null;
    }

    /**
     * Concise display label for external upstream site limitations (WAF/403, challenge, 429 rate-limit,
     * TLS/DNS/timeout, bridge solve miss, or upstream HTML/JSON contract empty). Rendered calmly as
     * kind=3 (excluded from top-bar 异常 count) while preserving full failover, cooldown, and RETRY.
     */
    static String externalLimitReason(String message) {
        if (message == null || message.isEmpty()) return "站点未返回结果";
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("频率受限") || lower.contains("http 429")) return "频率受限";
        if (lower.contains("站点拒绝访问") || lower.contains("拒绝本机匿名访问")
                || lower.contains("http 401") || lower.contains("http 403") || lower.contains("http 451")) {
            return "站点拒绝";
        }
        if (lower.contains("验证页") || lower.contains("挑战页") || lower.contains("拦截")) {
            return "验证拦截";
        }
        if (lower.contains("tls") || lower.contains("证书") || lower.contains("超时")
                || lower.contains("无法建立连接") || lower.contains("域名解析") || lower.contains("dns")
                || lower.contains("直连冷却") || lower.contains("来源查询超过")
                || lower.contains("unexpected end of stream") || lower.contains("eof")
                || lower.contains("reset") || lower.contains("refused") || lower.contains("unreachable")
                || lower.contains("http 50")) {
            return "当前链路不可达";
        }
        if (lower.contains("求解桥") || lower.contains("thatcdn http 404")) {
            return "桥未取得正文";
        }
        if (lower.contains("没有匹配") || lower.contains("无结果")) {
            return "无匹配条目";
        }
        return "页面合同待更新";
    }

    /** True when a source settled with real hits or without a hard error (partial tail timeouts with hits count as productive, not failed). */
    static boolean isHardFailure(String error, int hitCount, boolean upstreamPending) {
        return !upstreamPending && error != null && hitCount == 0;
    }

    private static final int MAX_AUTO_FAILOVER_BACKUPS = 1;
    private static final int MAX_TOTAL_AUTO_FAILOVERS = 10;
    private int autoFailoversDispatched = 0;

    private void startSearch(SearchBatch requested) {
        boolean first = requested == SearchBatch.FIRST;
        if (first) SearchCore.resetReaderState();
        if (!first && !batchDelivered) return;
        if (!first && pending > 0) return;
        String rawInput = first ? query.getText().toString().trim() : currentQuery;
        if (rawInput.isEmpty()) { toast("请输入关键词"); return; }
        if (first && !forceSearch && (rawInput.regionMatches(true, 0, "magnet:", 0, 7) || HASH_QUERY_PATTERN.matcher(rawInput).matches())) {
            incoming(rawInput);
            return;
        }
        if (rawInput.length() > 500) { toast("关键词过长"); return; }
        if (first && rawInput.startsWith("@") && rawInput.indexOf(' ') < 0 && rawInput.length() >= 2) {
            SearchCore.Source loneTarget = MagnetToolkit.resolveTargetSource(sources, rawInput.substring(1));
            if (loneTarget != null) {
                toast("已定位到 " + loneTarget.label() + "，请在空格后输入搜索关键词");
                return;
            }
        }
        MagnetToolkit.QuerySpec spec = first ? MagnetToolkit.QuerySpec.parse(rawInput) : null;
        String q = (spec != null) ? spec.upstreamQuery : rawInput;
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(query.getWindowToken(), 0);
        if (sourceSuggestScroll != null) sourceSuggestScroll.setVisibility(View.GONE);
        if (first) {
            String queuedSingle = pendingSingleSourceId;
            pendingSingleSourceId = "";
            LinkedHashSet<String> nextOnlySet = new LinkedHashSet<>(onlySourceIds);
            List<String> matchedLabels = new ArrayList<>();
            if (spec != null && !spec.targetSources.isEmpty() && !forcedOnlySource) {
                nextOnlySet.clear();
                List<String> unmatchedAtWords = new ArrayList<>();
                for (String targetTok : spec.targetSources) {
                    SearchCore.Source matched = MagnetToolkit.resolveTargetSource(sources, targetTok);
                    if (matched != null) {
                        nextOnlySet.add(matched.id());
                        matchedLabels.add(matched.label());
                    } else if (!spec.explicitSitePrefix) {
                        unmatchedAtWords.add("@" + targetTok);
                    } else {
                        toast("未找到匹配的搜索源：" + targetTok);
                        return;
                    }
                }
                if (!unmatchedAtWords.isEmpty()) {
                    if (nextOnlySet.isEmpty() && q.isEmpty()) {
                        toast("未找到匹配的搜索源：" + spec.targetSources.get(0));
                        return;
                    }
                    String restored = SearchCore.join(" ", unmatchedAtWords);
                    q = q.isEmpty() ? restored : (restored + " " + q);
                }
            } else if (rawInput.equalsIgnoreCase("eztv:latest") && !forcedOnlySource) {
                nextOnlySet.clear();
                nextOnlySet.add("eztvx");
            } else if (!queuedSingle.isEmpty() && !forcedOnlySource) {
                nextOnlySet.clear();
                nextOnlySet.add(queuedSingle);
            } else if (!forcedOnlySource) {
                nextOnlySet.clear();
            }
            if (q.trim().isEmpty()) { toast("请输入关键词"); return; }
            preSavedSnapshot = null;
            // Save the PREVIOUS completed search under its own onlySourceId before switching to the new target.
            if (!savedViewActive && !currentQuery.isEmpty() && !results.isEmpty() && pending == 0) saveToLruCache();
            onlySourceIds.clear();
            onlySourceIds.addAll(nextOnlySet);
            onlySourceId = SearchCore.join(",", onlySourceIds);
            if (!matchedLabels.isEmpty()) toast("定向检索：" + SearchCore.join("、", matchedLabels));
            recordHistory(rawInput);
            if (!forcedOnlySource && !rawInput.equalsIgnoreCase("eztv:latest")
                    && !rawInput.equalsIgnoreCase(activeRawQuery)) {
                String cacheKey = SearchSessionCache.makeKey(rawInput, activePreset.id, onlySourceId);
                SearchSessionCache.Snapshot cached = SearchSessionCache.shared().get(cacheKey, System.currentTimeMillis());
                if (cached != null) {
                    cancel();
                    restoreFromSnapshot(cached, false);
                    return;
                }
            }
        }

        long now = System.currentTimeMillis();
        Map<String, Integer> requests = new LinkedHashMap<>();
        Set<String> activeCandidateIds = new HashSet<>();
        List<SearchCore.Source> cooledCandidates = new ArrayList<>();
        Set<String> effectiveFast = effectiveVerifiedFastIds();
        if (first) {
            deferredBackups.clear();
            autoFailoversDispatched = 0;
        }
        if (first && onlySourceIds.isEmpty()) {
            for (SearchCore.Source source : sources) {
                if (!enabled(source)) continue;
                if (!SourcePresets.matches(source, activePreset, effectiveFast)) continue;
                if (SourceHealth.cooling(source.id(), now)) {
                    cooledCandidates.add(source);
                    continue;
                }
                activeCandidateIds.add(source.id());
            }
        }
        for (SearchCore.Source source : sources) {
            if (!onlySourceIds.isEmpty()) {
                if (!onlySourceIds.contains(source.id()) || !source.isRunnable()) continue;
            } else {
                if (!enabled(source)) continue;
                if (!SourcePresets.matches(source, activePreset, effectiveFast)) continue;
                if (requested != SearchBatch.RETRY && SourceHealth.cooling(source.id(), now)) continue;
                if (first && SearchScheduling.shouldDeferBackup(source.id(), activeCandidateIds, false)) {
                    String primary = SearchScheduling.primaryForBackup(source.id());
                    if (primary != null) deferredBackups.computeIfAbsent(primary, k -> new ArrayList<>()).add(source);
                    continue;
                }
            }
            Integer requestPage = first
                ? Integer.valueOf(1)
                : ((requested == SearchBatch.RETRY && inFlightPages.containsKey(source.id()))
                    ? inFlightPages.get(source.id())
                    : pages.requestPage(source.id(), requested == SearchBatch.RETRY));
            if (requestPage != null) requests.put(source.id(), requestPage);
        }
        if (first && requests.isEmpty() && !cooledCandidates.isEmpty()) {
            for (SearchCore.Source source : cooledCandidates) {
                SourceHealth.clearCooldown(source.id());
                dirtyCools.put(source.id(), 0L);
                activeCandidateIds.add(source.id());
            }
            flushDirtyPrefs();
            for (SearchCore.Source source : cooledCandidates) {
                if (SearchScheduling.shouldDeferBackup(source.id(), activeCandidateIds, false)) {
                    String primary = SearchScheduling.primaryForBackup(source.id());
                    if (primary != null) deferredBackups.computeIfAbsent(primary, k -> new ArrayList<>()).add(source);
                    continue;
                }
                requests.put(source.id(), Integer.valueOf(1));
            }
            toast("冷却中的来源已自动恢复查询");
        }
        if (!first && requests.isEmpty()) {
            autoRemaining = 0;
            if (autoPending != null) { renderHandler.removeCallbacks(autoPending); autoPending = null; }
            updatePageActions();
            toast(requested == SearchBatch.RETRY ? "当前没有可重试的来源" : "当前已没有可继续翻页的来源");
            return;
        }
        cancel();
        savedViewActive = false;
        activeFavSearch = null;
        multiSelectMode = false;
        selectedKeys.clear();
        liveQueue.clear();
        synchronized (liveQueue) { livePosted = false; }
        final int run = generation;
        batch = requested;

        final String upstreamQuery = q;
        // Tiered fastest-first scheduling: fast direct sources occupy the first worker slots.
        List<SearchCore.Source> scheduled = new ArrayList<>(requests.size());
        for (SearchCore.Source source : sources) if (requests.containsKey(source.id())) scheduled.add(source);
        scheduled = SearchScheduling.dispatchOrder(scheduled, sourceLatency, bridgeSourceIds, !solverBridge.isEmpty(), now);
        activeMinWaveResults = Math.min(EARLY_WAVE_MIN_RESULTS, Math.max(15, scheduled.size() / 2));

        if (first) {
            page = 1; currentQuery = upstreamQuery; activeRawQuery = rawInput; groupEpisodes = false;
            lastVisibleCount = -1; lastBlockedCount = 0;
            results.clear(); aliasToPrimaryKey.clear(); sourceSeenKeys.clear(); sourceDryPages.clear(); sourceFailedPages.clear(); pages.reset();
            ranking = new SearchRanking(upstreamQuery.equalsIgnoreCase("eztv:latest") ? "" : upstreamQuery); clearHealth();
            resultFilter.reset();
            resultFilter.hideSpam = prefs.getBoolean("defaultHideSpam", false);
            if (spec != null) resultFilter.applyQueryOperators(spec);
            highlightFilterBtn();
            autoRemaining = (noAutopage || !prefs.getBoolean("autoPagination", false)) ? 0 : autoPageLimit();
            lastHeaderSignature = "";
            lastFooterSignature = "";
            lastRenderedQuery = "";
            if (resultsList != null) resultsList.setSelection(0);
        } else if (requested == SearchBatch.NEXT) {
            page++;
        }

        ensureHealthToolbar();
        for (SearchCore.Source source : scheduled) {
            Integer requestPage = requests.get(source.id());
            if (requestPage == null) continue;
            prepareSourceRow(source, requestPage, "查询中…");
        }
        pending = scheduled.size();
        batchDelivered = false;
        batchStartedAt = System.currentTimeMillis();
        render();
        if (pending == 0) {
            autoRemaining = 0;
            updatePageActions();
            summary.setText("没有启用的可查询来源，请打开搜索源设置");
            return;
        }
        healthToggle.setVisibility(View.VISIBLE);
        updateHealthToggle();
        Log.i(TIMING_TAG, "round_start pid=" + android.os.Process.myPid() + " run=" + run + " scheduled=" + pending + " q=" + activeRawQuery);

        for (SearchCore.Source source : scheduled) {
            Integer requestPage = requests.get(source.id());
            if (requestPage == null) continue;
            dispatchSourceTask(run, source, requestPage, upstreamQuery, now);
        }
        softDeadline = new Runnable() {
            @Override public void run() {
                if (run != generation || batchDelivered) return;
                if (results.isEmpty() && pending > 0 && System.currentTimeMillis() - batchStartedAt < MAX_SOFT_WAIT_MS) {
                    batchHandler.postDelayed(this, 800L);
                    return;
                }
                deliverBatch(run, "soft");
            }
        };
        batchHandler.postDelayed(softDeadline, SOFT_DEADLINE_MS);
    }

    private void prepareSourceRow(SearchCore.Source source, int requestPage, String initialStatus) {
        TextView state = sourceLabels.get(source.id());
        if (state == null) {
            state = text("", 11, MUTED);
            state.setPadding(0, dp(3), 0, dp(3));
            final SearchCore.Source tapped = source;
            state.setOnClickListener(v -> onHealthSourceTap(tapped));
            health.addView(state);
            sourceLabels.put(source.id(), state);
        }
        state.setText(source.label() + " · 第 " + requestPage + " 页 · " + initialStatus);
        state.setTextColor(MUTED);
        if (healthFilterMode != 0) state.setVisibility(View.GONE);
        pages.start(source.id());
        inFlightPages.put(source.id(), requestPage);
    }

    private void dispatchSourceTask(final int run, final SearchCore.Source source, final int requestPage,
                                    final String upstreamQuery, final long scheduleNow) {
        final String fallbackCategory = SourcePresets.defaultCategoryForSource(source.id());
        final java.util.concurrent.atomic.AtomicLong startedAt = new java.util.concurrent.atomic.AtomicLong(0L);
        final java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean(false);
        final List<SearchCore.Result> fallbackFound = Collections.synchronizedList(new ArrayList<>());
        final Set<String> foundKeys = ConcurrentHashMap.newKeySet();
        final java.util.concurrent.atomic.AtomicReference<String> problem = new java.util.concurrent.atomic.AtomicReference<>(null);
        final java.util.concurrent.atomic.AtomicBoolean waiting = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean internalBug = new java.util.concurrent.atomic.AtomicBoolean(false);

        Runnable settle = () -> {
            if (!done.compareAndSet(false, true)) return;
            final List<SearchCore.Result> unstreamed;
            synchronized (fallbackFound) {
                unstreamed = fallbackFound.isEmpty() ? Collections.emptyList() : new ArrayList<>(fallbackFound);
            }
            final List<String> emittedKeys = new ArrayList<>(foundKeys);
            final int hitCount = emittedKeys.size();
            final boolean upstreamPending = waiting.get();
            final boolean clientBug = internalBug.get();
            final boolean quietEmpty = (source instanceof QuietLimitSource) && hitCount == 0 && !clientBug && !upstreamPending;
            final String rawError = quietEmpty ? null : problem.get();
            final String softReason = softSearchReason(rawError);
            final String error = softReason == null ? rawError : null;
            final long beganVal = startedAt.get();
            final long beganAt = beganVal > 0L ? beganVal : batchStartedAt;
            final long took = Math.max(0L, System.currentTimeMillis() - beganAt);
            runOnUiThread(() -> {
                if (run != generation || isFinishing() || isDestroyed()) return;
                drainAllLiveItems(run);
                Set<String> seenForSource = sourceSeenKeys.get(source.id());
                if (seenForSource == null) {
                    seenForSource = new HashSet<>();
                    sourceSeenKeys.put(source.id(), seenForSource);
                }
                boolean sourceProducedNewKey = false;
                for (String k : emittedKeys) {
                    if (seenForSource.add(k)) sourceProducedNewKey = true;
                }
                for (SearchCore.Result r : unstreamed) {
                    if (fallbackCategory != null && r.fileTypes.isEmpty()) r.fileTypes.add(fallbackCategory);
                    if (!r.sources.isEmpty()) sourceResultNames.putIfAbsent(source.id(), r.sources.iterator().next());
                    if (seenForSource.add(r.key)) sourceProducedNewKey = true;
                    mergeResult(r);
                }
                boolean zeroHitFailed = isHardFailure(error, hitCount, upstreamPending);
                boolean hardClientBug = zeroHitFailed && clientBug;
                // Drain the swallow counter here so the pagination decision can tell "this page
                // really had nothing new" apart from "this page failed and produced nothing".
                int quietSwallowed = QuietLimitSource.takeSwallowCount(source.label());
                boolean pageFailed = quietSwallowed > 0 || error != null;
                // 0.1.954: one dry page used to end the whole source. bitcq showed why that is
                // wrong: page 8 returned 0 bytes in 18 s while pages 9/10/12 returned 30 fresh
                // magnets each in ~1 s, so a single bad page threw away the remaining 50+ pages.
                // Keep paging until DRY_PAGES_TO_STOP consecutive pages add nothing new.
                // 0.1.989: DRY_PAGES_TO_STOP is 1 again, so a *failed* page must not be counted as
                // dry — otherwise one transient 502 silently truncates the source. R235 showed
                // knaben stopping at 4 pages / 135 hits instead of its usual 17 / 825, and
                // limetorrents / zzb / bitcq all carried the same one-quiet-per-round signature.
                Integer dryPrev = sourceDryPages.get(source.id());
                int dryPages = dryPrev == null ? 0 : dryPrev.intValue();
                if (requestPage > 1 && !sourceProducedNewKey && !pageFailed) dryPages++;
                else if (!pageFailed) dryPages = 0;
                sourceDryPages.put(source.id(), Integer.valueOf(dryPages));
                Integer failPrev = sourceFailedPages.get(source.id());
                int failPages = pageFailed ? (failPrev == null ? 1 : failPrev.intValue() + 1) : 0;
                sourceFailedPages.put(source.id(), Integer.valueOf(failPages));
                boolean exhausted = requestPage > 1 && !sourceProducedNewKey && dryPages >= DRY_PAGES_TO_STOP;
                // Two consecutive failed pages still end the source, so a dead host cannot burn the
                // whole page budget; a single failure just advances to the next page.
                boolean tooManyFailures = failPages >= FAILED_PAGES_TO_STOP;
                SearchPages.Outcome outcome;
                if (upstreamPending) outcome = SearchPages.Outcome.WAITING;
                else if (zeroHitFailed) outcome = SearchPages.Outcome.FAILED;
                else if (!source.supportsPagination() || tooManyFailures || exhausted) outcome = SearchPages.Outcome.END;
                // 0.1.995: a first page that legitimately has no rows means "this query has no
                // results here", and walking on only produces 404s. Verified on pornotorrent
                // (csv_c0063), an adult site the sweep queries with "Dune":
                //   ?s=Dune&paged=1  -> 200, 0 posts
                //   ?s=Dune&paged=2  -> 404 (WordPress 404s when paginating an empty query)
                //   ?s=anal&paged=*  -> 200, 46 posts each
                // 0.1.989 made every zero-hit page continue, so this walked straight into the
                // 404 and reported a hard failure for a site that was answering fine.
                else if (requestPage == 1 && hitCount == 0) outcome = SearchPages.Outcome.END;
                else if (hitCount == 0 || pageFailed) outcome = SearchPages.Outcome.NEXT_PAGE;
                else outcome = SearchPages.Outcome.NEXT_PAGE;
                // 0.1.957: the page cap has to bite BEFORE the cursor advances. 0.1.956 only
                // checked inside hasDispatchableNext(), so already-queued rounds still ran and
                // solidtorrents stayed at 21 pages while csv_c0025 even grew 1 -> 3.
                if (outcome == SearchPages.Outcome.NEXT_PAGE
                        && requestPage >= maxPagesFor(source.id())) {
                    outcome = SearchPages.Outcome.END;
                }
                pages.record(source.id(), requestPage, outcome);
                if (outcome == SearchPages.Outcome.END)
                    Log.d(TIMING_TAG, "end source=" + source.id() + " page=" + requestPage + " at=" + (System.currentTimeMillis() - batchStartedAt));
                inFlightPages.remove(source.id());
                TextView state = sourceLabels.get(source.id());
                String status;
                if (upstreamPending) {
                    status = rawError;
                } else if (error == null) {
                    status = hitCount == 0 ? (softReason == null ? "本页无结果" : "本页无结果 · " + softReason) : hitCount + " 条";
                } else if (hitCount > 0) {
                    status = hitCount + " 条（部分超时已截断）";
                } else if (hardClientBug) {
                    status = "失败：" + error;
                } else {
                    status = "本页无结果 · " + externalLimitReason(error);
                }
                int tint = hardClientBug ? WARN : (hitCount == 0 ? MUTED : OK_GREEN);
                int kind = hardClientBug ? 2 : (zeroHitFailed ? 3 : (hitCount == 0 ? 0 : 1));
                sourceStatusKind.put(source.id(), kind);
                if (state != null && healthFilterMode != 0) {
                    boolean vis = (healthFilterMode == 1 && kind == 1)
                        || (healthFilterMode == 2 && (kind == 2 || kind == 3));
                    state.setVisibility(vis ? View.VISIBLE : View.GONE);
                }
                queueSourceState(state, source.label() + " · 第 " + requestPage + " 页 · " + status + " · " + String.format(Locale.ROOT, "%.3f", took / 1000.0) + "s", tint);
                if (hitCount > 0) {
                    Integer prevHits = sourceHitCounts.get(source.label());
                    sourceHitCounts.put(source.label(), (prevHits == null ? 0 : prevHits) + hitCount);
                }
                pending = Math.max(0, pending - 1);
                // 0.1.969/0.1.970: "contrib == 0" was being read as "this source is broken", but a
                // source can return a perfectly good page whose every BTIH a faster source already
                // claimed (cililianjie, ADDENDUM 126). Worse, err= never fires for a swallowed
                // failure either, because QuietLimitSource catches the exception and returns an
                // empty list, so MainActivity sees error == null. Drain that counter here and put
                // all four numbers on the settle line:
                //   hits > 0                    -> productive
                //   hits = 0, quiet > 0         -> real failure (exception swallowed)
                //   hits = 0, err = 1           -> real failure (hard error surfaced)
                //   hits = 0, quiet = 0, err = 0-> fetched fine, nothing new (duplicates)
                Log.d(TIMING_TAG, "settle source=" + source.id() + " page=" + requestPage + " at=" + (System.currentTimeMillis() - batchStartedAt)
                    + " took=" + took + " hits=" + hitCount + " fresh=" + (sourceProducedNewKey ? 1 : 0)
                    + " err=" + (error == null ? 0 : 1) + " quiet=" + quietSwallowed + " results=" + results.size());
                if (error != null) Log.w(TIMING_TAG, "error source=" + source.id() + " page=" + requestPage + " msg=" + error);

                // Tri-state health accounting: OK (hits or valid 0-hit), SOFT_SKIP (softReason != null), FAILED (error != null && hitCount == 0).
                boolean softSkipped = softReason != null && hitCount == 0;
                boolean healthy = (error == null && !upstreamPending) || hitCount > 0;
                boolean useful = hitCount > 0;
                long settleNow = System.currentTimeMillis();
                if (!softSkipped && !upstreamPending) {
                    SourceHealth.record(source.id(), healthy, settleNow);
                }
                Long prevLat = sourceLatency.get(source.id());
                long nextLatency = softSkipped
                    ? (prevLat != null ? prevLat : SearchScheduling.UNKNOWN_SCORE_MS)
                    : SearchScheduling.nextScore(prevLat, took, healthy, useful);
                sourceLatency.put(source.id(), nextLatency);
                if (!softSkipped) {
                    recordVerifiedFast(source.id(), healthy, useful, took);
                }
                if (!healthy && !softSkipped && requestPage == 1 && autoFailoversDispatched < MAX_TOTAL_AUTO_FAILOVERS) {
                    List<SearchCore.Source> backups = deferredBackups.remove(source.id());
                    if (backups != null && !backups.isEmpty()) {
                        List<SearchCore.Source> orderedBackups = SearchScheduling.fastestFirst(backups, sourceLatency);
                        int budgetLeft = MAX_TOTAL_AUTO_FAILOVERS - autoFailoversDispatched;
                        int take = Math.min(Math.min(MAX_AUTO_FAILOVER_BACKUPS, budgetLeft), orderedBackups.size());
                        for (int bi = 0; bi < take; bi++) {
                            SearchCore.Source backup = orderedBackups.get(bi);
                            autoFailoversDispatched++;
                            prepareSourceRow(backup, 1, "备用镜像接管中…");
                            pending++;
                            dispatchSourceTask(run, backup, 1, upstreamQuery, settleNow);
                        }
                    }
                }
                if (pending == 0) {
                    drainAllLiveItems(run);
                    updateHealthSummaryView();
                    queuePrefsPersist(source.id(), SourceHealth.failures(source.id()), SourceHealth.cooldownUntil(source.id()), nextLatency, true);
                    SearchCore.clearGroup(run);
                    WebFetcher.closeFor(MainActivity.this);
                    deliverBatch(run, "all");
                    updateHealthToggle();
                    String hSum = healthSummaryView == null ? "" : healthSummaryView.getText().toString().replace('\n', ' ');
                    Log.i(TIMING_TAG, "round_settled pid=" + android.os.Process.myPid() + " run=" + run
                        + " magnets=" + results.size()
                        + " toggle=[" + healthToggle.getText() + "]"
                        + " health=[" + hSum + "]");
                } else {
                    if (pending % 20 == 0) updateHealthSummaryView();
                    queuePrefsPersist(source.id(), SourceHealth.failures(source.id()), SourceHealth.cooldownUntil(source.id()), nextLatency, false);
                    if (batchDelivered) updateHealthToggle();
                }
                scheduleRender(pending == 0);
                if (pending == 0) {
                    renderHandler.post(this::saveToLruCache);
                }
                if (!batchDelivered && settleNow - batchStartedAt >= EARLY_WAVE_MIN_MS
                    && results.size() >= activeMinWaveResults) deliverBatch(run, "early");
            });
        };

        final String taskTag = run + ":" + source.id();
        final Set<String> publishedSigs = ConcurrentHashMap.newKeySet();
        Future<?> task = executor.submit(() -> {
            long began = System.currentTimeMillis();
            startedAt.set(began);
            Log.d(TIMING_TAG, "start source=" + source.id() + " page=" + requestPage + " at=" + (began - batchStartedAt));
            java.util.function.Consumer<SearchCore.Result> publish = r -> {
                if (run != generation || r == null || done.get()) return;
                if (r.key != null && r.key.startsWith("urn:btih:") && r.key.length() == 49
                        && SearchCore.isAllSameHex(r.key.substring(9))) {
                    return;
                }
                String sig = r.key + "|" + r.sizeBytes + "|" + r.seeders + "|" + r.sourceFileNames.size()
                    + "|" + (r.torrentUrl == null ? "" : r.torrentUrl);
                if (!publishedSigs.add(sig)) return;
                SearchCore.Result snap = r.copySnapshot();
                if (fallbackCategory != null && snap.fileTypes.isEmpty()) snap.fileTypes.add(fallbackCategory);
                if (!snap.sources.isEmpty()) sourceResultNames.putIfAbsent(source.id(), snap.sources.iterator().next());
                snap.prewarmSearchCaches();
                foundKeys.add(snap.key);
                liveQueue.add(new LiveItem(run, snap));
                synchronized (liveQueue) {
                    if (livePosted) return;
                    livePosted = true;
                }
                batchHandler.post(() -> drainLiveQueue(run));
            };
            // Streaming sinkList forwards 3-arg search(q, page, sink) additions immediately so watchdog timeouts never drop partial hits.
            List<SearchCore.Result> sinkList = new ArrayList<SearchCore.Result>() {
                @Override public synchronized boolean add(SearchCore.Result r) {
                    if (r != null) publish.accept(r);
                    return super.add(r);
                }
                @Override public synchronized boolean addAll(Collection<? extends SearchCore.Result> c) {
                    if (c != null) for (SearchCore.Result r : c) if (r != null) publish.accept(r);
                    return super.addAll(c);
                }
            };
            SearchCore.setRequestScope(run, taskTag);
            try {
                source.search(upstreamQuery, requestPage, sinkList, publish);
            } catch (BtGoogleSource.PendingResults e) {
                waiting.set(true);
                problem.set(e.getMessage());
            } catch (ArchiveSource.PartialResults e) {
                sinkList.addAll(e.results);
                problem.set(e.getMessage());
            } catch (IOException e) {
                problem.compareAndSet(null, SearchCore.describeFailure(e));
            } catch (Exception e) {
                boolean hasIoCause = false;
                for (Throwable c = e.getCause(); c != null; c = c.getCause()) {
                    if (c instanceof IOException || c instanceof org.json.JSONException) { hasIoCause = true; break; }
                }
                if (!hasIoCause && !(e instanceof org.json.JSONException)) internalBug.set(true);
                problem.compareAndSet(null, SearchCore.describeFailure(e));
            } catch (LinkageError e) {
                internalBug.set(true);
                problem.compareAndSet(null, "运行环境兼容异常：" + e.getClass().getSimpleName());
            } finally {
                SearchCore.setRequestScope(0, null);
                SearchCore.clearTask(taskTag);
                if (!done.get()) {
                    synchronized (sinkList) {
                        for (SearchCore.Result r : sinkList) {
                            if (r != null && foundKeys.add(r.key)) {
                                SearchCore.Result snap = r.copySnapshot();
                                snap.prewarmSearchCaches();
                                fallbackFound.add(snap);
                            }
                        }
                    }
                }
                settle.run();
            }
        });
        tasks.add(task);

        int baseBudget = SearchCore.watchdogBudgetMs(solverBridge, bridgeSourceIds.contains(source.id()), source.timeoutMs(), source.id());
        int priorFailures = SourceHealth.activeFailures(source.id(), scheduleNow);
        final int budget = priorFailures > 0 ? Math.min(baseBudget, priorFailures >= 2 ? 3000 : 5000) : baseBudget;
        Runnable watchdog = new Runnable() {
            @Override public void run() {
                if (done.get() || run != generation) return;
                long began = startedAt.get();
                if (began == 0L) { watchdogHandler.postDelayed(this, 1000); return; }
                long remaining = budget - (System.currentTimeMillis() - began);
                if (remaining > 0) { watchdogHandler.postDelayed(this, remaining); return; }
                problem.compareAndSet(null, "来源查询超过 " + (budget / 1000) + " 秒，已停止等待");
                detailExecutor.submit(() -> SearchCore.cancelTask(taskTag));
                task.cancel(true);
                settle.run();
            }
        };
        watchdogHandler.postDelayed(watchdog, 1000);
    }

    /** Publish the first useful wave and unlock navigation without waiting for the slowest sources. */
    private void deliverBatch(int run, String reason) {
        if (run != generation) return;
        if ("all".equals(reason)) drainAllLiveItems(run);
        if (batchDelivered) { if ("all".equals(reason)) scheduleAuto(); return; }
        batchDelivered = true;
        Log.d(TIMING_TAG, "deliver reason=" + reason + " at=" + (System.currentTimeMillis() - batchStartedAt) + " results=" + results.size() + " pending=" + pending);
        if (softDeadline != null) { batchHandler.removeCallbacks(softDeadline); softDeadline = null; }
        updateHealthToggle();
        updateSummary();
        updatePageActions();
        scheduleRender(true);
        if ("all".equals(reason)) scheduleAuto();
    }

    private void mergeResult(SearchCore.Result result) {
        if (result == null) return;
        String matchedPrimary = null;
        SearchCore.Result previous = results.get(result.key);
        if (previous != null) {
            matchedPrimary = result.key;
        } else {
            for (String candidateKey : SearchCore.allIdentityKeys(result)) {
                String existingPrimary = aliasToPrimaryKey.get(candidateKey);
                if (existingPrimary != null) {
                    SearchCore.Result found = results.get(existingPrimary);
                    if (found != null && SearchCore.sameTorrent(found, result)) {
                        previous = found;
                        matchedPrimary = existingPrimary;
                        break;
                    }
                } else if (results.containsKey(candidateKey)) {
                    SearchCore.Result found = results.get(candidateKey);
                    if (found != null && SearchCore.sameTorrent(found, result)) {
                        previous = found;
                        matchedPrimary = candidateKey;
                        break;
                    }
                }
            }
        }
        if (previous == null) {
            results.put(result.key, result);
            indexAliases(result, result.key);
            representationVersion++;
            return;
        }
        if (previous == result) return;
        mergeInto(previous, result, matchedPrimary);
    }

    private void indexAliases(SearchCore.Result result, String primaryKey) {
        for (String alias : SearchCore.allIdentityKeys(result)) {
            aliasToPrimaryKey.put(alias, primaryKey);
        }
    }

    private void mergeInto(SearchCore.Result previous, SearchCore.Result incoming, String mapKey) {
        SearchCore.Result prevCopy = previous.copySnapshot();
        SearchCore.MergeOutcome outcome = SearchCore.mergePreferred(prevCopy, incoming, ranking::compareResults);
        if (!outcome.keep.key.equals(mapKey)) {
            results.remove(mapKey);
            if (selectedKeys.remove(mapKey)) selectedKeys.add(outcome.keep.key);
        }
        results.put(outcome.keep.key, outcome.keep);
        indexAliases(outcome.keep, outcome.keep.key);
        indexAliases(prevCopy, outcome.keep.key);
        if (outcome.keep != incoming) {
            indexAliases(incoming, outcome.keep.key);
        }
        if (outcome.visibleChanged) representationVersion++;
    }

    private void updateSummary() {
        if (currentQuery.isEmpty()) return;
        String progress = pending > 0 ? (batchDelivered ? " · 首批就绪 · " + pending + " 后台继续" : " · " + pending + " 个来源查询中") : " · 本轮完成";
        String filter = "";
        String key = currentQuery + "|" + fileFilter + "|" + keywordScope + "|" + results.size() + "|" + representationVersion + "|" + page + "|" + batch;
        boolean fileActive = !fileFilter.isEmpty();
        boolean scopeActive = keywordScope == SearchCore.KEYWORD_SCOPE_TITLE || keywordScope == SearchCore.KEYWORD_SCOPE_FILES;
        if (!key.equals(summaryCacheKey)) {
            int fileVisible = 0, scopeVisible = 0;
            if (fileActive || scopeActive) {
                for (SearchCore.Result r : results.values()) {
                    if (fileActive && r.fileTypes.contains(fileFilter)) fileVisible++;
                    if (scopeActive && SearchCore.matchesKeywordScope(r, currentQuery, keywordScope)) scopeVisible++;
                }
            }
            summaryCacheKey = key;
            summaryCacheFileVisible = fileVisible;
            summaryCacheScopeVisible = scopeVisible;
        }
        if (fileActive) filter = " · " + fileFilter + " " + summaryCacheFileVisible + " 条";
        if (scopeActive) {
            String scope = keywordScope == SearchCore.KEYWORD_SCOPE_TITLE ? "只看种子名" : "只看文件名";
            filter += " · " + scope + " " + summaryCacheScopeVisible + " 条";
        }
        int advCount = resultFilter.activeCount();
        if (advCount > 0) {
            filter += " · 筛选 " + (lastVisibleCount >= 0 ? lastVisibleCount + "/" + results.size() : "生效") + "(" + advCount + ")";
        } else if (lastVisibleCount >= 0 && lastVisibleCount < results.size() && !fileActive && !scopeActive) {
            filter += " · 匹配 " + lastVisibleCount + "/" + results.size();
        }
        String blockTag = lastBlockedCount > 0 ? " · 已屏蔽 " + lastBlockedCount + " 条" : "";
        String presetTag = activePreset == SourcePresets.Preset.ALL ? "" : " · " + activePreset.label;
        summary.setText(results.size() + " 个唯一磁力 · 第 " + page + " 轮" + presetTag + filter + blockTag + (batch == SearchBatch.RETRY ? " · 重试来源" : "") + progress);
        if (healthToggle != null && healthToggle.getVisibility() == View.VISIBLE) {
            updateHealthToggle();
        }
    }

    private void scheduleRender(boolean finalPass) {
        if (!batchDelivered && !finalPass) { updateSummary(); updatePageActions(); return; }
        if ((renderedCount != results.size() || renderedVersion != representationVersion || (finalPass && results.isEmpty())) && !currentQuery.isEmpty()) {
            final int renderRun = generation;
            boolean firstVisibleWave = renderedCount == 0 && !results.isEmpty();
            long wait = (finalPass || firstVisibleWave) ? 0 : Math.max(0, 2200 - (System.currentTimeMillis() - lastRenderAt));
            if (renderPending != null) { renderHandler.removeCallbacks(renderPending); renderPending = null; }
            if (wait == 0) { render(); return; }
            renderPending = () -> { renderPending = null; if (renderRun == generation && !isFinishing() && !isDestroyed()) render(); };
            renderHandler.postDelayed(renderPending, wait);
        } else {
            updateSummary();
            updatePageActions();
        }
    }

    private static final class FilteredList {
        final List<SearchCore.Result> visible;
        final int blockedCount;
        FilteredList(List<SearchCore.Result> visible, int blockedCount) {
            this.visible = visible;
            this.blockedCount = blockedCount;
        }
    }

    private static final class PreparedRender {
        final int run;
        final int rawTotal;
        final long version;
        final String query;
        final List<SearchCore.Result> visible;
        final List<EpisodeGrouper.Group> groups;
        final int collapsible;
        final int sameTitleCount;
        final int blockedCount;

        PreparedRender(int run, int rawTotal, long version, String query,
                       List<SearchCore.Result> visible, List<EpisodeGrouper.Group> groups,
                       int collapsible, int sameTitleCount, int blockedCount) {
            this.run = run;
            this.rawTotal = rawTotal;
            this.version = version;
            this.query = query;
            this.visible = visible;
            this.groups = groups;
            this.collapsible = collapsible;
            this.sameTitleCount = sameTitleCount;
            this.blockedCount = blockedCount;
        }
    }

    private static FilteredList filterAndSortResults(
            Collection<SearchCore.Result> rawItems,
            boolean isSavedView,
            String query,
            String fFilter,
            int kwScope,
            MagnetToolkit.ResultFilter rf,
            String sFilterText,
            String sTagFilter,
            List<String> blockTerms,
            SearchRanking rk,
            int sMode,
            boolean sAsc,
            boolean dFirst,
            Set<String> deadSet) {
        List<SearchCore.Result> visible = new ArrayList<>(rawItems.size());
        boolean filterType = !fFilter.isEmpty();
        boolean hasAdv = rf.activeCount() > 0;
        boolean hasBlock = !isSavedView && !blockTerms.isEmpty();
        String savedNeedle = isSavedView ? SearchCore.foldedText(sFilterText.trim()) : "";
        int blocked = 0;
        for (SearchCore.Result r : rawItems) {
            if (r == null) continue;
            if (hasBlock && MagnetToolkit.matchesBlocklist(r, blockTerms)) { blocked++; continue; }
            if (filterType && !r.fileTypes.contains(fFilter)) continue;
            if (!isSavedView && !rf.relaxedKeywordMatch && !SearchCore.matchesKeywordScope(r, query, kwScope)) continue;
            if (hasAdv && !rf.matches(r)) continue;
            if (isSavedView && !sTagFilter.isEmpty()) {
                String tag = r.favTag == null ? "" : r.favTag.trim();
                if ("__NONE__".equals(sTagFilter)) {
                    if (!tag.isEmpty()) continue;
                } else if (!sTagFilter.equals(tag)) {
                    continue;
                }
            }
            if (!savedNeedle.isEmpty()) {
                String hay = SearchCore.foldedText((r.title == null ? "" : r.title) + " " + SearchCore.join(" ", r.sources) + " " + r.key + " " + (r.favTag == null ? "" : r.favTag));
                if (!hay.contains(savedNeedle)) continue;
            }
            visible.add(r);
        }
        SearchRanking.Order ord = SearchRanking.Order.values()[Math.max(0, Math.min(3, sMode))];
        List<SearchCore.Result> ranked = rk.sort(visible, ord, dFirst && sMode == 0, sMode > 0 && sAsc);
        List<SearchCore.Result> finalVis = (!isSavedView && !deadSet.isEmpty()) ? MagnetToolkit.demoteDead(ranked, deadSet) : ranked;
        return new FilteredList(finalVis, blocked);
    }

    private PreparedRender computePreparedRender(
            int run, int rawTotal, long ver, boolean isSaved, String q,
            String fFilter, int kwScope, MagnetToolkit.ResultFilter rfCopy,
            String sFilterText, String sTagFilter, List<String> blockTerms,
            SearchRanking rk, int sMode, boolean sAsc, boolean dFirst,
            boolean grpEp, boolean archSame, Set<String> deadSnap,
            List<SearchCore.Result> rawSnap, int expectedSeq) {
        long prepStart = System.currentTimeMillis();
        FilteredList fl = filterAndSortResults(
            rawSnap, isSaved, q, fFilter, kwScope, rfCopy,
            sFilterText, sTagFilter, blockTerms, rk, sMode, sAsc, dFirst, deadSnap);
        if (expectedSeq > 0 && expectedSeq != renderSeq.get()) return null;
        List<SearchCore.Result> visible = fl.visible;
        int collapsible = (!isSaved && !visible.isEmpty()) ? EpisodeGrouper.collapsibleCount(visible) : 0;
        if (expectedSeq > 0 && expectedSeq != renderSeq.get()) return null;
        int sameTitleCount = 0;
        List<EpisodeGrouper.Group> groups;
        if (grpEp && !isSaved && collapsible > 0) {
            groups = EpisodeGrouper.group(visible, archSame, deadSnap);
        } else if (archSame && !isSaved && !visible.isEmpty()) {
            groups = EpisodeGrouper.groupByExactTitle(visible, deadSnap);
            sameTitleCount = Math.max(0, visible.size() - groups.size());
        } else {
            sameTitleCount = (!isSaved && !visible.isEmpty()) ? EpisodeGrouper.sameTitleCollapsibleCount(visible) : 0;
            groups = new ArrayList<>(visible.size());
            for (SearchCore.Result r : visible) {
                groups.add(new EpisodeGrouper.Group(r, null, Collections.singletonList(r)));
            }
        }
        if (expectedSeq > 0) {
            Log.d(TIMING_TAG, "prep stage=offmain n=" + groups.size() + " ms=" + (System.currentTimeMillis() - prepStart));
        }
        return new PreparedRender(run, rawTotal, ver, q, visible, groups, collapsible, sameTitleCount, fl.blockedCount);
    }

    private void render() {
        if (savedViewActive || currentQuery.isEmpty() || results.size() <= 40) {
            renderSync();
            return;
        }
        long dispatchAt = System.currentTimeMillis();
        if (batchDelivered && renderedCount != results.size()) {
            Log.d(TIMING_TAG, "render at=" + (dispatchAt - batchStartedAt) + " results=" + results.size());
        }
        if (renderPending != null) { renderHandler.removeCallbacks(renderPending); renderPending = null; }
        lastRenderAt = dispatchAt;
        final int seq = renderSeq.incrementAndGet();
        final int run = generation;
        final int rawTotal = results.size();
        final long ver = representationVersion;
        renderedCount = rawTotal;
        renderedVersion = ver;
        final boolean isSaved = savedViewActive;
        final String q = currentQuery;
        final String fFilter = fileFilter;
        final int kwScope = keywordScope;
        final MagnetToolkit.ResultFilter rfCopy = resultFilter.copy();
        final String sFilterText = savedFilterText;
        final String sTagFilter = savedTagFilter;
        final List<String> blockTerms = globalBlockTerms;
        final SearchRanking rk = ranking;
        final int sMode = sortMode;
        final boolean sAsc = sortAscending;
        final boolean dFirst = directFirstSort;
        final boolean grpEp = groupEpisodes;
        final boolean archSame = archiveSameTitle;
        final Set<String> deadSnap = deadKeys.isEmpty() ? Collections.emptySet() : new HashSet<>(deadKeys);
        final List<SearchCore.Result> rawSnap = new ArrayList<>(results.values());

        welcomeScroll.setVisibility(View.GONE);
        resultsList.setVisibility(View.VISIBLE);
        updateActiveFiltersBar();

        renderPrepExecutor.execute(() -> {
            if (seq != renderSeq.get() || run != generation || isFinishing() || isDestroyed()) return;
            final PreparedRender prep = computePreparedRender(
                run, rawTotal, ver, isSaved, q, fFilter, kwScope, rfCopy,
                sFilterText, sTagFilter, blockTerms, rk, sMode, sAsc, dFirst,
                grpEp, archSame, deadSnap, rawSnap, seq);
            if (prep == null || seq != renderSeq.get() || run != generation) return;
            renderHandler.post(() -> {
                if (seq != renderSeq.get() || run != generation || isFinishing() || isDestroyed()) return;
                applyPreparedRender(prep);
                if (pending == 0 && !savedViewActive && !currentQuery.isEmpty()
                        && (renderedCount != results.size() || renderedVersion != representationVersion)) {
                    scheduleRender(true);
                }
            });
        });
    }

    private void renderSync() {
        renderSeq.incrementAndGet();
        long now = System.currentTimeMillis();
        if (batchDelivered && renderedCount != results.size()) {
            Log.d(TIMING_TAG, "render at=" + (now - batchStartedAt) + " results=" + results.size());
        }
        if (renderPending != null) { renderHandler.removeCallbacks(renderPending); renderPending = null; }
        lastRenderAt = now;
        int rawTotal = results.size();
        long ver = representationVersion;
        renderedCount = rawTotal;
        renderedVersion = ver;
        Set<String> deadSnap = deadKeys.isEmpty() ? Collections.emptySet() : new HashSet<>(deadKeys);
        List<SearchCore.Result> rawSnap = new ArrayList<>(results.values());
        PreparedRender prep = computePreparedRender(
            generation, rawTotal, ver, savedViewActive, currentQuery, fileFilter, keywordScope,
            resultFilter, savedFilterText, savedTagFilter, globalBlockTerms, ranking,
            sortMode, sortAscending, directFirstSort, groupEpisodes, archiveSameTitle,
            deadSnap, rawSnap, 0);
        applyPreparedRender(prep);
    }

    private void resetLocalFilters(boolean relaxKeyword) {
        fileFilter = "";
        keywordScope = SearchCore.KEYWORD_SCOPE_BOTH;
        savedFilterText = "";
        groupEpisodes = false;
        resultFilter.reset();
        resultFilter.hideSpam = prefs.getBoolean("defaultHideSpam", false);
        resultFilter.relaxedKeywordMatch = relaxKeyword;
        highlightTypes();
        highlightKeywordScope();
        highlightFilterBtn();
    }

    private void addDismissFilterChip(String label, Runnable onDismiss) {
        Button chip = compactButton(label + " ×", 10, TEAL, rippleBg(TEAL_SOFT, 0, 10), onDismiss);
        chip.setPadding(dp(8), dp(1), dp(8), dp(1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(22));
        if (activeFiltersRow.getChildCount() > 0) lp.leftMargin = dp(4);
        activeFiltersRow.addView(chip, lp);
    }

    private void updateActiveFiltersBar() {
        if (activeFiltersScroll == null || activeFiltersRow == null) return;
        if (savedViewActive || (currentQuery.isEmpty() && results.isEmpty())) {
            activeFiltersScroll.setVisibility(View.GONE);
            return;
        }
        activeFiltersRow.removeAllViews();
        if (!onlySourceIds.isEmpty() && !forcedOnlySource && !currentQuery.equalsIgnoreCase("eztv:latest")) {
            addDismissFilterChip("定向:" + onlySourceId, () -> {
                onlySourceIds.clear();
                onlySourceId = "";
                if (!currentQuery.isEmpty()) {
                    String preserved = MagnetToolkit.QuerySpec.stripTargetTokens(activeRawQuery);
                    if (preserved.isEmpty()) preserved = currentQuery;
                    query.setText(preserved);
                    query.setSelection(preserved.length());
                    startSearch(SearchBatch.FIRST);
                } else {
                    updateActiveFiltersBar();
                }
            });
        }
        if (!fileFilter.isEmpty()) {
            addDismissFilterChip("类型:" + fileFilter, () -> {
                fileFilter = "";
                highlightTypes();
                render();
            });
        }
        if (keywordScope != SearchCore.KEYWORD_SCOPE_BOTH) {
            String scLbl = keywordScope == SearchCore.KEYWORD_SCOPE_TITLE ? "只看种子名" : "只看文件名";
            addDismissFilterChip(scLbl, () -> {
                keywordScope = SearchCore.KEYWORD_SCOPE_BOTH;
                highlightKeywordScope();
                render();
            });
        }
        if (resultFilter.tagFilter != null && !resultFilter.tagFilter.isEmpty()) {
            addDismissFilterChip("画质:" + resultFilter.tagFilter, () -> {
                resultFilter.tagFilter = "";
                highlightFilterBtn();
                render();
            });
        }
        if (resultFilter.sourceFilter != null && !resultFilter.sourceFilter.isEmpty()) {
            addDismissFilterChip("来源:" + resultFilter.sourceFilter, () -> {
                resultFilter.sourceFilter = "";
                highlightFilterBtn();
                render();
            });
        }
        if (resultFilter.minSizeBytes > 0 || resultFilter.maxSizeBytes > 0) {
            addDismissFilterChip("体积筛选", () -> {
                resultFilter.minSizeBytes = -1L;
                resultFilter.maxSizeBytes = -1L;
                highlightFilterBtn();
                render();
            });
        }
        if (resultFilter.seedersOnly || resultFilter.minSeeders > 0) {
            addDismissFilterChip("做种筛选", () -> {
                resultFilter.seedersOnly = false;
                resultFilter.minSeeders = -1;
                highlightFilterBtn();
                render();
            });
        }
        if (resultFilter.directOnly) {
            addDismissFilterChip("仅直链", () -> {
                resultFilter.directOnly = false;
                highlightFilterBtn();
                render();
            });
        }
        if (resultFilter.hasFilesOnly) {
            addDismissFilterChip("仅含清单", () -> {
                resultFilter.hasFilesOnly = false;
                highlightFilterBtn();
                render();
            });
        }
        if ((resultFilter.textQuery != null && !resultFilter.textQuery.isEmpty())
                || !resultFilter.inlineExcludes.isEmpty()
                || !resultFilter.inlinePhrases.isEmpty()) {
            addDismissFilterChip("词过滤", () -> {
                resultFilter.textQuery = "";
                resultFilter.inlineExcludes.clear();
                resultFilter.inlinePhrases.clear();
                highlightFilterBtn();
                render();
            });
        }
        if (resultFilter.relaxedKeywordMatch) {
            addDismissFilterChip("宽松匹配", () -> {
                resultFilter.relaxedKeywordMatch = false;
                highlightFilterBtn();
                render();
            });
        }
        if (resultFilter.hideSpam && !prefs.getBoolean("defaultHideSpam", false)) {
            addDismissFilterChip("屏蔽垃圾", () -> {
                resultFilter.hideSpam = false;
                highlightFilterBtn();
                render();
            });
        }
        activeFiltersScroll.setVisibility(activeFiltersRow.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    private void applyPreparedRender(PreparedRender prep) {
        if (prep == null) return;
        long renderStart = System.currentTimeMillis();
        welcomeScroll.setVisibility(View.GONE);
        resultsList.setVisibility(View.VISIBLE);
        updateActiveFiltersBar();

        List<SearchCore.Result> visible = prep.visible;
        List<EpisodeGrouper.Group> groups = prep.groups;
        int collapsible = prep.collapsible;
        int sameTitleCount = prep.sameTitleCount;
        lastBlockedCount = prep.blockedCount;
        lastVisibleCount = visible.size();
        Log.d(TIMING_TAG, "ui stage=sorted ms=" + (System.currentTimeMillis() - renderStart));
        multiSelectBtn.setVisibility(!results.isEmpty() ? View.VISIBLE : View.GONE);
        multiSelectBtn.setText(multiSelectMode ? "退出多选" : "多选");
        multiSelectBtn.setTextColor(multiSelectMode ? Color.WHITE : TEAL);
        multiSelectBtn.setBackground(rippleBg(multiSelectMode ? TEAL : TEAL_SOFT, 0, 8));
        updateBatchBar();

        if (multiSelectMode) {
            Set<String> visiblePrimaryKeys = new HashSet<>(groups.size() * 2);
            for (EpisodeGrouper.Group g : groups) {
                if (g.primary == null) continue;
                visiblePrimaryKeys.add(g.primary.key);
                if (g.variants.size() > 1 && !selectedKeys.contains(g.primary.key)) {
                    for (SearchCore.Result v : g.variants) {
                        if (selectedKeys.remove(v.key)) {
                            selectedKeys.add(g.primary.key);
                            break;
                        }
                    }
                }
            }
            selectedKeys.retainAll(visiblePrimaryKeys);
            updateBatchBar();
        }
        // Capture the user's current scroll anchor when scrolled past the top so background
        // streaming merges never jump the card under the user's finger.
        int headerCount = resultsList != null ? resultsList.getHeaderViewsCount() : 0;
        String anchorKey = null;
        int anchorTop = 0;
        if (!savedViewActive && currentQuery.equals(lastRenderedQuery)
                && resultsList != null && resultsList.getChildCount() > 0) {
            int firstPos = resultsList.getFirstVisiblePosition();
            int firstTop = resultsList.getChildAt(0).getTop();
            if (firstPos >= headerCount && (firstPos > headerCount || firstTop < 0)) {
                int adapterPos = firstPos - headerCount;
                if (adapterPos >= 0 && adapterPos < resultAdapter.getCount()) {
                    EpisodeGrouper.Group cur = resultAdapter.getItem(adapterPos);
                    if (cur != null && cur.primary != null) {
                        anchorKey = cur.primary.key;
                        anchorTop = firstTop;
                    }
                }
            }
        }

        resultAdapter.setGroups(groups);
        Log.d(TIMING_TAG, "ui stage=cards n=" + groups.size() + " ms=" + (System.currentTimeMillis() - renderStart));

        if (!savedViewActive) {
            SearchCore.Result pinned = null;
            if (directFirstSort) {
                for (SearchCore.Result candidate : visible) {
                    if (SearchCore.hasDirectTorrent(candidate) && !deadKeys.contains(candidate.key)) { pinned = candidate; break; }
                }
            }
            List<SearchCore.Result> pinnedVariants = pinned == null ? Collections.emptyList() : Collections.singletonList(pinned);
            boolean pinnedSameTitle = false;
            if (pinned != null && !multiSelectMode) {
                outerPinned:
                for (EpisodeGrouper.Group g : groups) {
                    for (SearchCore.Result v : g.variants) {
                        if (v.key.equals(pinned.key)) {
                            pinnedVariants = g.variants;
                            pinnedSameTitle = g.sameTitleGroup;
                            break outerPinned;
                        }
                    }
                }
            }
            boolean suggestGrouping = collapsible >= 3 && (collapsible * 10 >= visible.size() || collapsible >= 15);
            boolean showSameTitle = !groupEpisodes && sameTitleCount > 0;
            boolean showEpBtn = suggestGrouping || (groupEpisodes && collapsible > 0);
            boolean showLoading = results.isEmpty() && pending > 0 && !currentQuery.isEmpty();
            boolean showEmpty = results.isEmpty() && pending == 0 && !currentQuery.isEmpty();
            boolean showFilteredEmpty = visible.isEmpty() && !results.isEmpty();
            boolean hasExplicitFilter = !fileFilter.isEmpty() || keywordScope != SearchCore.KEYWORD_SCOPE_BOTH
                || resultFilter.activeCount() > 0 || !savedFilterText.isEmpty();
            String headerSig = (pinned != null && !multiSelectMode ? (pinned.key + ":" + pinned.title + ":" + pinnedVariants.size() + ":" + pinnedSameTitle) : "")
                + "|" + showSameTitle + ":" + archiveSameTitle + ":" + sameTitleCount
                + "|" + showEpBtn + ":" + groupEpisodes + ":" + collapsible
                + "|" + showLoading + ":" + (showLoading ? pending : 0)
                + "|" + showEmpty + "|" + showFilteredEmpty + ":" + results.size() + ":" + hasExplicitFilter + ":" + resultFilter.relaxedKeywordMatch;

            if (!headerSig.equals(lastHeaderSignature)) {
                lastHeaderSignature = headerSig;
                listHeaderBox.removeAllViews();
                if (pinned != null && !multiSelectMode) {
                    final SearchCore.Result pinnedResult = pinned;
                    final List<SearchCore.Result> finalPinnedVariants = pinnedVariants;
                    final boolean finalPinnedSameTitle = pinnedSameTitle;
                    Button direct = compactButton("直链优先 · " + pinned.title, 12, OK_GREEN, rippleBg(OK_GREEN_SOFT, OK_GREEN, 10),
                        () -> details(pinnedResult, finalPinnedVariants, finalPinnedSameTitle));
                    direct.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                    direct.setPadding(dp(12), dp(6), dp(12), dp(6));
                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, dp(34));
                    dlp.bottomMargin = dp(6);
                    listHeaderBox.addView(direct, dlp);
                }
                if (showSameTitle) {
                    String stLabel = archiveSameTitle
                        ? "已归档 " + sameTitleCount + " 条完全同名不同磁链（点详情切换验活） · 展开全部"
                        : "发现 " + sameTitleCount + " 条完全同名不同磁链 · 点击归档";
                    Button stBtn = compactButton(stLabel, 11, archiveSameTitle ? TEAL : INK,
                        rippleBg(archiveSameTitle ? TEAL_SOFT : SURFACE, archiveSameTitle ? 0 : BORDER, 8), () -> {
                            archiveSameTitle = !archiveSameTitle;
                            prefs.edit().putBoolean("archiveSameTitle", archiveSameTitle).apply();
                            render();
                        });
                    stBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
                    LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(-1, dp(28));
                    stlp.bottomMargin = dp(6);
                    listHeaderBox.addView(stBtn, stlp);
                }
                if (showEpBtn) {
                    String epLabel = groupEpisodes
                        ? "剧集分组：已折叠 " + collapsible + " 个同集重复版本 · 点击展开全部"
                        : "检测到 " + collapsible + " 条同集多版本 · 点击按剧集折叠";
                    Button epBtn = compactButton(epLabel, 11, groupEpisodes ? Color.WHITE : TEAL,
                        rippleBg(groupEpisodes ? TEAL : TEAL_SOFT, 0, 8), () -> {
                            groupEpisodes = !groupEpisodes;
                            render();
                        });
                    epBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
                    LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, dp(30));
                    elp.bottomMargin = dp(6);
                    listHeaderBox.addView(epBtn, elp);
                }
                if (showLoading) {
                    LinearLayout box = new LinearLayout(this);
                    box.setOrientation(LinearLayout.VERTICAL);
                    box.setBackground(strokeBg(SURFACE, BORDER, 12));
                    box.setPadding(dp(14), dp(16), dp(14), dp(16));
                    TextView loadingTitle = text("正在并行检索 " + pending + " 个来源…", 16, INK);
                    loadingTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                    box.addView(loadingTitle);
                    gap(box, 6);
                    box.addView(text("高速来源优先返回，首批结果到达后立即展示，慢来源继续后台补齐。", 13, MUTED));
                    listHeaderBox.addView(box);
                } else if (showEmpty) {
                    LinearLayout empty = new LinearLayout(this);
                    empty.setOrientation(LinearLayout.VERTICAL);
                    empty.setBackground(strokeBg(SURFACE, BORDER, 12));
                    empty.setPadding(dp(14), dp(16), dp(14), dp(16));
                    TextView emptyTitle = text("没有取得可用结果", 18, INK);
                    emptyTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                    empty.addView(emptyTitle);
                    gap(empty, 8);
                    empty.addView(text("展开上方“来源状态”可区分访问失败与本页无结果；可更换关键词，或切换来源预设。", 13, MUTED));
                    listHeaderBox.addView(empty);
                } else if (showFilteredEmpty) {
                    LinearLayout filtered = new LinearLayout(this);
                    filtered.setOrientation(LinearLayout.VERTICAL);
                    filtered.setBackground(strokeBg(SURFACE, BORDER, 12));
                    filtered.setPadding(dp(14), dp(14), dp(14), dp(14));
                    filtered.addView(text(hasExplicitFilter
                        ? "当前共有 " + results.size() + " 条磁力，但筛选条件无匹配项"
                        : "当前共有 " + results.size() + " 条磁力，均因标题/文件名未严格包含全部关键词被隐藏", 14, INK));
                    gap(filtered, 8);
                    if (hasExplicitFilter) {
                        LinearLayout row = horizontal();
                        equal(row, compactButton("重置筛选条件", 12, TEAL, rippleBg(TEAL_SOFT, 0, 8), () -> {
                            resetLocalFilters(false);
                            if (savedViewActive) renderSavedView(); else render();
                        }), 34, 0);
                        equal(row, compactButton("放宽匹配显示全部", 12, Color.WHITE, rippleBg(TEAL, 0, 8), () -> {
                            resetLocalFilters(true);
                            if (savedViewActive) renderSavedView(); else render();
                        }), 34, 6);
                        filtered.addView(row);
                    } else {
                        filtered.addView(compactButton("放宽关键词匹配，显示全部 " + results.size() + " 条", 12, Color.WHITE, rippleBg(TEAL, 0, 8), () -> {
                            resetLocalFilters(true);
                            if (savedViewActive) renderSavedView(); else render();
                        }), new LinearLayout.LayoutParams(-1, dp(34)));
                    }
                    listHeaderBox.addView(filtered);
                }
            }
        } else {
            lastHeaderSignature = "";
        }

        if (anchorKey != null && resultsList != null) {
            int newIdx = -1;
            for (int i = 0; i < groups.size(); i++) {
                EpisodeGrouper.Group g = groups.get(i);
                if (g.primary != null && anchorKey.equals(g.primary.key)) { newIdx = i; break; }
                for (SearchCore.Result v : g.variants) {
                    if (anchorKey.equals(v.key)) { newIdx = i; break; }
                }
                if (newIdx >= 0) break;
            }
            if (newIdx >= 0) {
                resultsList.setSelectionFromTop(newIdx + headerCount, anchorTop);
            }
        }
        lastRenderedQuery = currentQuery;

        String footerSig = groups.size() >= 8 ? ("top:" + groups.size()) : "";
        if (!footerSig.equals(lastFooterSignature)) {
            lastFooterSignature = footerSig;
            listFooterBox.removeAllViews();
            if (groups.size() >= 8) {
                Button topBtn = compactButton("已展示全部 " + groups.size() + " 条 · 返回顶部 ↑", 11, TEAL, rippleBg(SURFACE, BORDER, 10), () -> {
                    if (resultsList != null) resultsList.smoothScrollToPosition(0);
                });
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, dp(32));
                tlp.bottomMargin = dp(6);
                listFooterBox.addView(topBtn, tlp);
            }
        }

        if (!currentQuery.isEmpty()) {
            updateSummary();
            Log.d(TIMING_TAG, "ui stage=summary ms=" + (System.currentTimeMillis() - renderStart));
            updatePageActions();
            Log.d(TIMING_TAG, "ui stage=actions ms=" + (System.currentTimeMillis() - renderStart));
        }
    }

    private SearchSessionCache.Snapshot captureCurrentSnapshot() {
        int scrollIdx = resultsList != null ? resultsList.getFirstVisiblePosition() : 0;
        int scrollTop = 0;
        if (resultsList != null && resultsList.getChildCount() > 0) {
            scrollTop = resultsList.getChildAt(0).getTop();
        }
        // Preserve in-flight sources as WAITING in the snapshot so theme-switch/rotation mid-search never drops retry cursors.
        SearchPages pagesCopy = new SearchPages();
        pagesCopy.restore(pages.snapshot());
        if (!inFlightPages.isEmpty()) {
            for (Map.Entry<String, Integer> entry : inFlightPages.entrySet()) {
                pagesCopy.record(entry.getKey(), entry.getValue(), SearchPages.Outcome.WAITING);
            }
        }
        String raw = activeRawQuery.isEmpty() ? query.getText().toString().trim() : activeRawQuery;
        String key = SearchSessionCache.makeKey(raw, activePreset.id, onlySourceId);
        int packedSort = (sortMode & 3) | (sortAscending ? 16 : 0);
        return new SearchSessionCache.Snapshot(
            key, raw, currentQuery, activePreset.id, onlySourceId,
            savedViewActive, savedFilterText, savedTagFilter, System.currentTimeMillis(),
            page, fileFilter, keywordScope, packedSort, groupEpisodes,
            scrollIdx, scrollTop, results, aliasToPrimaryKey, sourceSeenKeys,
            sourceHitCounts, pagesCopy.snapshot(), resultFilter
        );
    }

    private void saveToLruCache() {
        if (pending > 0 || savedViewActive || currentQuery.isEmpty() || results.isEmpty()) return;
        SearchSessionCache.shared().put(captureCurrentSnapshot());
    }

    private void restoreFromSnapshot(SearchSessionCache.Snapshot snap, boolean fromThemeRecreate) {
        if (snap == null) return;
        autoRemaining = 0;
        lastHeaderSignature = "";
        lastFooterSignature = "";
        lastRenderedQuery = "";
        multiSelectMode = false;
        selectedKeys.clear();
        clearHealth();
        results.clear();
        results.putAll(snap.results);
        aliasToPrimaryKey.clear();
        aliasToPrimaryKey.putAll(snap.aliasToPrimaryKey);
        sourceSeenKeys.clear();
        for (Map.Entry<String, Set<String>> e : snap.sourceSeenKeys.entrySet()) {
            sourceSeenKeys.put(e.getKey(), new HashSet<>(e.getValue()));
        }
        sourceHitCounts.clear();
        sourceHitCounts.putAll(snap.sourceHitCounts);
        pages.restore(snap.pagesSnapshot);
        page = snap.page;
        currentQuery = snap.upstreamQuery;
        activeRawQuery = snap.rawQuery;
        activePreset = SourcePresets.Preset.fromId(snap.presetId);
        if (!forcedOnlySource) {
            syncOnlySourceIdsFromCsv(snap.onlySourceId);
        }
        fileFilter = snap.fileFilter;
        keywordScope = snap.keywordScope;
        sortMode = snap.sortMode & 3;
        sortAscending = (snap.sortMode & 16) != 0 && sortMode > 0;
        groupEpisodes = snap.groupEpisodes;
        savedViewActive = snap.savedViewActive;
        savedFilterText = snap.savedFilterText;
        savedTagFilter = snap.savedTagFilter;
        resultFilter.copyFrom(snap.filterCopy);
        ranking = new SearchRanking(currentQuery);
        batchDelivered = true;
        pending = 0;
        representationVersion++;
        query.setText(snap.rawQuery);
        query.setSelection(snap.rawQuery.length());
        if (sourceSuggestScroll != null) sourceSuggestScroll.setVisibility(View.GONE);
        highlightPresets();
        highlightTypes();
        highlightKeywordScope();
        highlightSort();
        highlightFilterBtn();
        if (!savedViewActive && (!snap.sourceHitCounts.isEmpty() || !currentQuery.isEmpty())) {
            ensureHealthToolbar();
            updateHealthSummaryView();
            healthToggle.setVisibility(View.VISIBLE);
            updateHealthToggle();
        }
        if (savedViewActive) {
            activeFavSearch = null;
            renderSavedView();
        } else {
            renderSync();
            if (currentQuery.isEmpty() && !results.isEmpty()) {
                updatePageActions();
                summary.setText("本地磁链 · " + results.size() + " 项");
            } else if (!fromThemeRecreate) {
                toast("已秒开内存缓存（" + results.size() + " 条 · 再点搜索可强制刷新）");
            }
        }
        final int idx = snap.scrollIndex;
        final int top = snap.scrollTop;
        if (resultsList != null && idx > 0) {
            resultsList.post(() -> resultsList.setSelectionFromTop(idx, top));
        }
    }

    /**
     * 0.1.956: per-source page ceiling for sources that are provably wasteful at depth.
     * Measured on the 41-round baseline (Round 152): solidtorrents spent 289,146 ms across 21
     * pages for ZERO unique magnets (its HTML fallback costs ~13.8 s/page), and csv_c0025
     * (ebb.la over plain HTTP) spent 190,102 ms on a single page, also for zero. Together they
     * were 11% of the whole sweep's time. They still contribute at higher depths, so they are
     * capped rather than removed.
     */
    private static int maxPagesFor(String id) {
        if (id == null) return Integer.MAX_VALUE;
        if ("solidtorrents".equals(id)) return 3;
        if ("csv_c0025".equals(id)) return 1;
        // 0.1.985: verified result-set boundaries. Both hosts answer 200 forever but run out of
        // rows at a fixed depth, so advertising more pages converts the tail into quiet-limit
        // failures instead of "clean end of results".
        //   animes.garden/resources/N?search=…   page 1 = 155,656 B / 6 magnets,
        //                                        pages 2 and 3 = the same 144,930 B empty page
        //   torrentkitty.best/search/…/N-1.html  page 1 = 111,837 B / 20 magnets,
        //                                        pages 9 / 10 / 11 = ~53 KB with zero magnets
        if ("csv_c0007".equals(id)) return 1;   // animes.garden
        if ("csv_c0095".equals(id)) return 8;   // torrentkitty.best
        // 0.1.994: BitlordSearch borrows the single in-app verification channel that 1337x
        // also needs, and a solve costs ~12 s per page. One page (20 rows) keeps the source
        // usable without starving 1337x; deeper pages add duplicates far more often than
        // new keys. Measured in R243: quiet=0 on both pages, hits=0 on both.
        // 0.1.1013: every sharkibox detail page costs ~15 s through the solver bridge (its own
        // Cloudflare), so a 10-detail page took 90 s in R264 and 74 s in R266 for zero rows.
        // One page is enough; detail_limit/detail_workers are capped in the catalogue.
        if ("csv_c0070".equals(id)) return 1;
        if ("bitlordsearch".equals(id)) return 1;
        return Integer.MAX_VALUE;
    }

    private boolean hasDispatchableNext(long now) {
        Set<String> effectiveFast = effectiveVerifiedFastIds();
        for (SearchCore.Source source : sources) {
            if (!onlySourceIds.isEmpty()) {
                if (!onlySourceIds.contains(source.id()) || !source.isRunnable()) continue;
            } else {
                if (!enabled(source)) continue;
                if (!SourcePresets.matches(source, activePreset, effectiveFast)) continue;
                if (SourceHealth.cooling(source.id(), now)) continue;
            }
            if (pages.requestPage(source.id(), false) != null) {
                if (pages.requestPage(source.id(), false).intValue() > maxPagesFor(source.id())) continue;
                return true;
            }
        }
        return false;
    }

    private void updatePageActions() {
        long now = System.currentTimeMillis();
        Set<String> effectiveFast = effectiveVerifiedFastIds();
        boolean canContinue = false, canRetry = false;
        for (SearchCore.Source source : sources) {
            if (!onlySourceIds.isEmpty()) {
                if (!onlySourceIds.contains(source.id()) || !source.isRunnable()) continue;
            } else {
                if (!enabled(source)) continue;
                if (!SourcePresets.matches(source, activePreset, effectiveFast)) continue;
            }
            if (!canContinue && (!onlySourceIds.isEmpty() || !SourceHealth.cooling(source.id(), now))
                    && pages.requestPage(source.id(), false) != null) canContinue = true;
            if (!canRetry && pages.requestPage(source.id(), true) != null) canRetry = true;
            if (canContinue && canRetry) break;
        }
        boolean autoActive = autoRemaining > 0;
        more.setVisibility(canContinue ? View.VISIBLE : View.GONE);
        retry.setVisibility(canRetry ? View.VISIBLE : View.GONE);
        auto.setVisibility((canContinue || autoActive) ? View.VISIBLE : View.GONE);
        auto.setText(autoActive ? "停止连续翻页 · 剩 " + autoRemaining : "连续翻页（自动补齐）");
        more.setEnabled(batchDelivered && pending == 0 && !autoActive);
        retry.setEnabled(batchDelivered && pending == 0 && !autoActive);
        auto.setEnabled(autoActive || (batchDelivered && pending == 0));
    }

    /** Continue every source that still has a page cursor, one round at a time. */
    private void toggleAuto() {
        if (autoRemaining > 0) {
            autoRemaining = 0;
            if (autoPending != null) { renderHandler.removeCallbacks(autoPending); autoPending = null; }
            updatePageActions();
            toast("已停止连续翻页");
            return;
        }
        autoRemaining = autoPageLimit();
        updatePageActions();
        autoStep();
    }

    private void autoStep() {
        if (autoRemaining <= 0) return;
        if (!hasDispatchableNext(System.currentTimeMillis())) {
            Log.d(TIMING_TAG, "auto_end remaining=" + autoRemaining);
            autoRemaining = 0;
            updatePageActions();
            toast("已到当前可查询来源的末页");
            return;
        }
        autoRemaining--;
        startSearch(SearchBatch.NEXT);
    }

    private void scheduleAuto() {
        if (autoRemaining <= 0) return;
        if (autoPending != null) renderHandler.removeCallbacks(autoPending);
        autoPending = () -> { autoPending = null; autoStep(); };
        renderHandler.postDelayed(autoPending, 400);
    }

    private void buildTypeBar() {
        HorizontalScrollView scroller = new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        LinearLayout line = horizontal();
        typeButtons = new Button[TYPE_LABELS.length];
        for (int i = 0; i < TYPE_LABELS.length; i++) {
            final int index = i;
            Button b = compactButton(TYPE_LABELS[i], 11, TEAL, null, () -> {
                fileFilter = TYPE_VALUES[index];
                if (resultsList != null) resultsList.setSelection(0);
                highlightTypes();
                if (savedViewActive) renderSavedView();
                else if (!results.isEmpty()) render();
            });
            b.setPadding(dp(11), dp(2), dp(11), dp(2));
            typeButtons[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(28));
            if (i > 0) lp.leftMargin = dp(4);
            line.addView(b, lp);
        }
        scroller.addView(line);
        root.addView(scroller, new LinearLayout.LayoutParams(-1, dp(30)));
        highlightTypes();
    }

    private void highlightTypes() {
        for (int i = 0; i < typeButtons.length; i++) {
            boolean active = fileFilter.equals(TYPE_VALUES[i]);
            typeButtons[i].setTextColor(active ? Color.WHITE : TEAL);
            typeButtons[i].setBackground(rippleBg(active ? TEAL : SURFACE, active ? 0 : BORDER, 14));
        }
    }

    private void buildKeywordScopeBar() {
        final String[] labels = {"两者", "只看种子名", "只看文件名"};
        LinearLayout bar = horizontal();
        keywordButtons = new Button[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int mode = i;
            Button b = compactButton(labels[i], 11, TEAL, null, () -> {
                keywordScope = mode;
                if (resultsList != null) resultsList.setSelection(0);
                highlightKeywordScope();
                if (savedViewActive) renderSavedView();
                else if (!results.isEmpty()) render();
            });
            keywordButtons[i] = b;
            equal(bar, b, 28, i > 0 ? 4 : 0);
        }
        filterBtn = compactButton("高级筛选", 11, TEAL, null, this::showFilterDialog);
        equal(bar, filterBtn, 28, 4);
        root.addView(bar, new LinearLayout.LayoutParams(-1, dp(30)));
        highlightKeywordScope();
        highlightFilterBtn();
    }

    private void highlightKeywordScope() {
        for (int i = 0; i < keywordButtons.length; i++) {
            boolean active = keywordScope == i;
            keywordButtons[i].setTextColor(active ? Color.WHITE : TEAL);
            keywordButtons[i].setBackground(rippleBg(active ? TEAL : SURFACE, active ? 0 : BORDER, 8));
        }
    }

    private void highlightFilterBtn() {
        if (filterBtn == null) return;
        int n = resultFilter.activeCount();
        filterBtn.setText(n > 0 ? "筛选·" + n : "高级筛选");
        filterBtn.setTextColor(n > 0 ? Color.WHITE : TEAL);
        filterBtn.setBackground(rippleBg(n > 0 ? TEAL : SURFACE, n > 0 ? 0 : BORDER, 8));
    }

    private void buildSortBar() {
        LinearLayout bar = horizontal();
        for (int i = 0; i < 4; i++) {
            final int mode = i;
            Button b = compactButton(SORT_LABELS[i], 12, TEAL, null, () -> {
                if (sortMode == mode) {
                    if (mode == 0) return;
                    sortAscending = !sortAscending;
                } else {
                    sortMode = mode;
                    sortAscending = false;
                }
                if (resultsList != null) resultsList.setSelection(0);
                highlightSort();
                if (savedViewActive) renderSavedView();
                else if (!results.isEmpty()) render();
            });
            sortButtons[i] = b;
            equal(bar, b, 30, i > 0 ? 4 : 0);
        }
        highlightSort();
        root.addView(bar);
    }

    private void highlightSort() {
        for (int i = 0; i < sortButtons.length; i++) {
            Button b = sortButtons[i];
            if (b == null) continue;
            boolean active = i == sortMode;
            String label = SORT_LABELS[i];
            if (active && i > 0) {
                label = label + (sortAscending ? " ↑" : " ↓");
            }
            b.setText(label);
            b.setTextColor(active ? Color.WHITE : TEAL);
            b.setBackground(rippleBg(active ? TEAL : SURFACE, active ? 0 : BORDER, 8));
        }
    }

    private void reloadGlobalBlocklist() {
        globalBlockTerms = MagnetToolkit.parseBlocklist(prefs.getString("globalBlocklist", ""));
    }

    private List<SearchCore.Result> sortedResults() {
        FilteredList fl = filterAndSortResults(
            results.values(), savedViewActive, currentQuery, fileFilter, keywordScope,
            resultFilter, savedFilterText, savedTagFilter, globalBlockTerms,
            ranking, sortMode, sortAscending, directFirstSort, deadKeys);
        lastBlockedCount = fl.blockedCount;
        return fl.visible;
    }

    private void showFilterDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(8), dp(14), dp(8));

        box.addView(text("结果内二次检索（即时生效，支持 -排除词）", 12, INK));
        EditText subQuery = new EditText(this);
        subQuery.setSingleLine();
        subQuery.setTextSize(13);
        subQuery.setHint("例如：24.04 1080p -beta -cam");
        subQuery.setText(resultFilter.textQuery);
        box.addView(subQuery);
        gap(box, 6);

        // Quick media tag filter chips
        final String[] tagVals = {"", "4K", "1080P", "中字", "蓝光", "HEVC"};
        final String[] tagLabels = {"不限", "4K", "1080P", "中字", "蓝光", "HEVC"};
        final String[] chosenTag = {resultFilter.tagFilter == null ? "" : resultFilter.tagFilter};
        final Button[] tagBtns = new Button[tagVals.length];
        box.addView(text("画质 / 字幕标签", 12, INK));
        gap(box, 4);
        LinearLayout tagRow = horizontal();
        Runnable refreshTags = () -> {
            for (int i = 0; i < tagBtns.length; i++) {
                boolean on = chosenTag[0].equals(tagVals[i]);
                tagBtns[i].setTextColor(on ? Color.WHITE : TEAL);
                tagBtns[i].setBackground(rippleBg(on ? TEAL : SURFACE, on ? 0 : BORDER, 8));
            }
        };
        for (int i = 0; i < tagVals.length; i++) {
            final String tv = tagVals[i];
            tagBtns[i] = compactButton(tagLabels[i], 11, TEAL, null, () -> { chosenTag[0] = tv; refreshTags.run(); });
            equal(tagRow, tagBtns[i], 28, i > 0 ? 3 : 0);
        }
        refreshTags.run();
        box.addView(tagRow);
        gap(box, 8);

        // Size presets (exact match avoids overwriting custom inline min:/max: bounds when user leaves size untouched)
        final String[] szLabels = {"不限", "≥100MB", "≥1GB", "≥5GB", "≤500MB"};
        final long[] szMin = {-1L, 100_000_000L, 1_000_000_000L, 5_000_000_000L, -1L};
        final long[] szMax = {-1L, -1L, -1L, -1L, 500_000_000L};
        int initSz = -1;
        for (int i = 0; i < szLabels.length; i++) {
            if (resultFilter.minSizeBytes == szMin[i] && resultFilter.maxSizeBytes == szMax[i]) {
                initSz = i;
                break;
            }
        }
        final int[] chosenSz = {initSz};
        final Button[] szBtns = new Button[szLabels.length];
        String szHeading = "体积范围";
        if (initSz < 0) {
            StringBuilder customDesc = new StringBuilder("体积范围（保留当前自定义：");
            if (resultFilter.minSizeBytes > 0) customDesc.append("≥").append(humanSize(resultFilter.minSizeBytes));
            if (resultFilter.minSizeBytes > 0 && resultFilter.maxSizeBytes > 0) customDesc.append(" ~ ");
            if (resultFilter.maxSizeBytes > 0) customDesc.append("≤").append(humanSize(resultFilter.maxSizeBytes));
            customDesc.append("）");
            szHeading = customDesc.toString();
        }
        box.addView(text(szHeading, 12, INK));
        gap(box, 4);
        LinearLayout szRow = horizontal();
        Runnable refreshSz = () -> {
            for (int i = 0; i < szBtns.length; i++) {
                boolean on = chosenSz[0] == i;
                szBtns[i].setTextColor(on ? Color.WHITE : TEAL);
                szBtns[i].setBackground(rippleBg(on ? TEAL : SURFACE, on ? 0 : BORDER, 8));
            }
        };
        for (int i = 0; i < szLabels.length; i++) {
            final int idx = i;
            szBtns[i] = compactButton(szLabels[i], 10, TEAL, null, () -> { chosenSz[0] = idx; refreshSz.run(); });
            equal(szRow, szBtns[i], 28, i > 0 ? 3 : 0);
        }
        refreshSz.run();
        box.addView(szRow);
        gap(box, 8);

        // Quality toggles
        final CheckBox cbDirect = new CheckBox(this);
        cbDirect.setText("仅显示含直链 .torrent 种子");
        cbDirect.setChecked(resultFilter.directOnly);
        box.addView(cbDirect);

        final CheckBox cbSeeds = new CheckBox(this);
        cbSeeds.setText("仅显示站点标注有做种数 (>0)");
        cbSeeds.setChecked(resultFilter.seedersOnly);
        box.addView(cbSeeds);

        final CheckBox cbFiles = new CheckBox(this);
        cbFiles.setText("仅显示公开多文件清单的种子");
        cbFiles.setChecked(resultFilter.hasFilesOnly);
        box.addView(cbFiles);

        final CheckBox cbSpam = new CheckBox(this);
        cbSpam.setText("过滤疑似广告 / 极小体积伪装种子");
        cbSpam.setChecked(resultFilter.hideSpam);
        box.addView(cbSpam);

        final CheckBox cbRelaxed = new CheckBox(this);
        cbRelaxed.setText("宽松匹配（显示跨语种 / 站点别名结果）");
        cbRelaxed.setChecked(resultFilter.relaxedKeywordMatch);
        box.addView(cbRelaxed);

        final CheckBox cbGroupEp = new CheckBox(this);
        cbGroupEp.setText("按剧集折叠同集多版本（如 S01E01 / 第01集）");
        cbGroupEp.setChecked(groupEpisodes);
        box.addView(cbGroupEp);

        final CheckBox cbSameTitle = new CheckBox(this);
        cbSameTitle.setText("自动归档完全同名的不同磁链（详情内切换验活）");
        cbSameTitle.setChecked(archiveSameTitle);
        box.addView(cbSameTitle);

        // Top source filter from current result set
        final String[] chosenSrc = {resultFilter.sourceFilter == null ? "" : resultFilter.sourceFilter};
        if (!results.isEmpty()) {
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (SearchCore.Result r : results.values()) {
                for (String s : r.sources) {
                    Integer c = counts.get(s);
                    counts.put(s, c == null ? 1 : c + 1);
                }
            }
            List<Map.Entry<String, Integer>> sortedSrc = new ArrayList<>(counts.entrySet());
            sortedSrc.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
            int cap = Math.min(6, sortedSrc.size());
            if (cap > 0) {
                gap(box, 6);
                box.addView(text("按本轮命中来源筛选", 12, INK));
                gap(box, 4);
                HorizontalScrollView sScroll = new HorizontalScrollView(this);
                LinearLayout sRow = horizontal();
                final List<String> sNames = new ArrayList<>();
                sNames.add("");
                for (int i = 0; i < cap; i++) sNames.add(sortedSrc.get(i).getKey());
                final Button[] sBtns = new Button[sNames.size()];
                Runnable refreshSrc = () -> {
                    for (int i = 0; i < sBtns.length; i++) {
                        boolean on = chosenSrc[0].equals(sNames.get(i));
                        sBtns[i].setTextColor(on ? Color.WHITE : TEAL);
                        sBtns[i].setBackground(rippleBg(on ? TEAL : SURFACE, on ? 0 : BORDER, 8));
                    }
                };
                for (int i = 0; i < sNames.size(); i++) {
                    final String sn = sNames.get(i);
                    String lbl = sn.isEmpty() ? "全部来源" : sn + "(" + counts.get(sn) + ")";
                    sBtns[i] = compactButton(lbl, 11, TEAL, null, () -> { chosenSrc[0] = sn; refreshSrc.run(); });
                    sBtns[i].setPadding(dp(8), dp(2), dp(8), dp(2));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(28));
                    if (i > 0) lp.leftMargin = dp(4);
                    sRow.addView(sBtns[i], lp);
                }
                refreshSrc.run();
                sScroll.addView(sRow);
                box.addView(sScroll);
            }
        }

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        alertDialog()
            .setTitle("高级本地筛选")
            .setView(sv)
            .setPositiveButton("应用", (d, w) -> {
                resultFilter.textQuery = subQuery.getText().toString().trim();
                resultFilter.tagFilter = chosenTag[0];
                if (chosenSz[0] >= 0) {
                    resultFilter.minSizeBytes = szMin[chosenSz[0]];
                    resultFilter.maxSizeBytes = szMax[chosenSz[0]];
                }
                resultFilter.directOnly = cbDirect.isChecked();
                resultFilter.seedersOnly = cbSeeds.isChecked();
                resultFilter.hasFilesOnly = cbFiles.isChecked();
                resultFilter.hideSpam = cbSpam.isChecked();
                resultFilter.relaxedKeywordMatch = cbRelaxed.isChecked();
                resultFilter.sourceFilter = chosenSrc[0];
                groupEpisodes = cbGroupEp.isChecked();
                archiveSameTitle = cbSameTitle.isChecked();
                prefs.edit().putBoolean("archiveSameTitle", archiveSameTitle).apply();
                highlightFilterBtn();
                if (savedViewActive) renderSavedView();
                else if (!results.isEmpty()) render();
            })
            .setNeutralButton("重置", (d, w) -> {
                resultFilter.reset();
                resultFilter.hideSpam = prefs.getBoolean("defaultHideSpam", false);
                groupEpisodes = false;
                archiveSameTitle = true;
                prefs.edit().putBoolean("archiveSameTitle", true).apply();
                highlightFilterBtn();
                if (savedViewActive) renderSavedView();
                else if (!results.isEmpty()) render();
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void toggleMultiSelect() {
        multiSelectMode = !multiSelectMode;
        selectedKeys.clear();
        if (savedViewActive) {
            renderSavedView();
        } else {
            render();
        }
    }

    private void updateBatchBar() {
        if (multiSelectMode) {
            pageActions.setVisibility(View.GONE);
            batchActions.setVisibility(View.VISIBLE);
            int n = selectedKeys.size();
            batchCopyBtn.setText("复制(" + n + ")");
            batchFavBtn.setText(savedViewActive ? ("分组/移除(" + n + ")") : ("收藏(" + n + ")"));
            batchExportBtn.setText("导出(" + n + ")");
            batchShareBtn.setText("分享");
        } else {
            batchActions.setVisibility(View.GONE);
            pageActions.setVisibility(View.VISIBLE);
        }
    }

    private void batchToggleSelectAll() {
        List<SearchCore.Result> visible = resultAdapter.currentPrimaries();
        boolean allPicked = !visible.isEmpty();
        for (SearchCore.Result r : visible) {
            if (!selectedKeys.contains(r.key)) { allPicked = false; break; }
        }
        if (allPicked) {
            selectedKeys.clear();
        } else {
            for (SearchCore.Result r : visible) selectedKeys.add(r.key);
        }
        updateBatchBar();
        resultAdapter.notifyDataSetChanged();
    }

    private List<SearchCore.Result> selectedPublicResults() {
        List<SearchCore.Result> out = new ArrayList<>();
        for (String k : selectedKeys) {
            SearchCore.Result r = results.get(k);
            if (r != null && !r.privateTorrent) out.add(r);
        }
        return out;
    }

    private void batchCopySelected() {
        List<SearchCore.Result> picked = selectedPublicResults();
        if (picked.isEmpty()) { toast("请先选择至少一条公开磁链"); return; }
        StringBuilder sb = new StringBuilder();
        int copied = 0;
        boolean truncated = false;
        for (SearchCore.Result r : picked) {
            String link = effectiveMagnet(r, false);
            if (sb.length() + link.length() + 1 > MAX_CLIPBOARD_CHARS) { truncated = true; break; }
            if (sb.length() > 0) sb.append('\n');
            sb.append(link);
            copied++;
        }
        if (!copyToClipboard("磁迹批量磁链", sb.toString(), "批量磁链超出剪贴板限制，请改用“导出”")) return;
        if (truncated) {
            toast("已复制前 " + copied + "/" + picked.size() + " 条（达剪贴板上限，完整列表请点“导出”）");
        } else {
            toast("已批量复制 " + copied + " 条磁链");
        }
    }

    private void batchExportSelected() {
        List<SearchCore.Result> picked = selectedPublicResults();
        if (picked.isEmpty()) { toast("请先选择至少一条公开磁链"); return; }
        exportMagnetsToFile("magnetscope-selected", picked);
    }

    private void batchSaveSelected() {
        if (savedViewActive) {
            if (selectedKeys.isEmpty()) { toast("请先选择至少一项收藏"); return; }
            final List<String> keysCopy = new ArrayList<>(selectedKeys);
            String[] opts = {"批量设置收藏分组标签…", "从本机收藏中批量移除 (" + keysCopy.size() + " 项)"};
            alertDialog()
                .setTitle("批量管理已选收藏 (" + keysCopy.size() + " 项)")
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        batchTagSavedKeysDialog(keysCopy);
                    } else if (which == 1) {
                        int removed = unsaveBatch(keysCopy);
                        selectedKeys.clear();
                        toast("已批量移除 " + removed + " 项收藏");
                        activeFavSearch = null;
                        renderSavedView();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
            return;
        }
        List<SearchCore.Result> toSave = new ArrayList<>();
        for (String k : selectedKeys) {
            SearchCore.Result r = results.get(k);
            if (r != null && !savedKeys.contains(r.key)) toSave.add(r);
        }
        int added = toSave.isEmpty() ? 0 : saveBatchSilent(toSave);
        toast(added > 0 ? "已批量收藏 " + added + " 项" : "所选项均已在收藏中");
        resultAdapter.notifyDataSetChanged();
    }

    private void batchTagSavedKeysDialog(List<String> targetKeys) {
        LinkedHashSet<String> knownTags = new LinkedHashSet<>();
        for (String d : DEFAULT_FAV_TAGS) knownTags.add(d);
        for (String savedTag : savedTags.values()) {
            if (savedTag != null && !savedTag.trim().isEmpty()) knownTags.add(savedTag.trim());
        }
        List<String> options = new ArrayList<>();
        options.add("清除分组（未分组）");
        options.addAll(knownTags);
        options.add("自定义新分组…");
        String[] items = options.toArray(new String[0]);
        alertDialog()
            .setTitle("批量设置收藏分组")
            .setItems(items, (d, which) -> {
                if (which == 0) {
                    applyBatchFavTag(targetKeys, "");
                } else if (which == items.length - 1) {
                    EditText input = new EditText(this);
                    input.setSingleLine();
                    input.setHint("输入自定义分组名");
                    alertDialog().setTitle("自定义收藏分组").setView(input)
                        .setPositiveButton("确定", (d2, w2) -> {
                            String custom = input.getText().toString().trim();
                            if (custom.length() > 16) custom = custom.substring(0, 16);
                            applyBatchFavTag(targetKeys, custom);
                        })
                        .setNegativeButton("取消", null).show();
                } else {
                    applyBatchFavTag(targetKeys, items[which]);
                }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void applyBatchFavTag(List<String> targetKeys, String tag) {
        String cleanTag = tag == null ? "" : tag.trim();
        List<SearchCore.Result> toUpdate = new ArrayList<>();
        for (String k : targetKeys) {
            SearchCore.Result r = results.get(k);
            if (r != null) {
                r.favTag = cleanTag;
                toUpdate.add(r);
            }
        }
        int updated = saveBatchSilent(toUpdate, true);
        toast(cleanTag.isEmpty() ? ("已清除 " + updated + " 项分组") : ("已将 " + updated + " 项归入 #" + cleanTag));
        activeFavSearch = null;
        renderSavedView();
    }

    private void batchShareSelected() {
        List<SearchCore.Result> picked = selectedPublicResults();
        if (picked.isEmpty()) { toast("请先选择至少一条公开磁链"); return; }
        StringBuilder sb = new StringBuilder();
        int cap = 0;
        for (SearchCore.Result r : picked) {
            String block = r.title + "\n" + effectiveMagnet(r, false) + "\n\n";
            if (sb.length() + block.length() > MAX_CLIPBOARD_CHARS) break;
            sb.append(block);
            cap++;
        }
        shareText("磁迹分享 " + cap + " 条磁链", sb.toString().trim());
    }

    private void exportMagnetsToFile(String prefix, List<SearchCore.Result> items) {
        String content = MagnetToolkit.formatExportText(items, customTrackers(), prefs.getBoolean("autoEnrichTrackers", false));
        if (content.isEmpty()) { toast("没有可导出的公开磁链"); return; }
        SearchSessionCache.shared().setPendingExport(content);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(new Date());
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TITLE, prefix + "-" + stamp + ".txt");
        try {
            startActivityForResult(i, REQ_EXPORT_TXT);
        } catch (ActivityNotFoundException e) {
            SearchSessionCache.shared().takePendingExport();
            toast("系统未提供文件保存选择器");
        }
    }

    private String humanSize(long bytes) {
        if (bytes >= 1000000000000L) return String.format(Locale.ROOT, "%.2f TB", bytes / 1e12);
        if (bytes >= 1000000000L) return String.format(Locale.ROOT, "%.2f GB", bytes / 1e9);
        if (bytes >= 1000000L) return String.format(Locale.ROOT, "%.1f MB", bytes / 1e6);
        if (bytes >= 1000L) return String.format(Locale.ROOT, "%.1f kB", bytes / 1e3);
        return bytes + " B";
    }

    private String metaLine(SearchCore.Result r) {
        int fCount = r.sourceFileNames.size();
        int mLen = r.magnet == null ? 0 : r.magnet.length();
        if (r.metaLineCache != null
                && r.metaCacheSize == r.sizeBytes
                && r.metaCacheSeeds == r.seeders
                && r.metaCacheDate == r.dateMs
                && r.metaCacheFilesCount == fCount
                && r.metaCacheMagLen == mLen) {
            return r.metaLineCache;
        }
        List<String> parts = new ArrayList<>(5);
        if (r.sizeBytes >= 0) parts.add("大小 " + humanSize(r.sizeBytes));
        if (r.seeders >= 0) parts.add("做种 " + r.seeders);
        if (r.dateMs >= 0) parts.add("索引时间 " + uiDateUtc.format(new Date(r.dateMs)));
        if (fCount > 0) parts.add(fCount + " 文件");
        int trCount = MagnetToolkit.countTrackers(r.magnet);
        if (trCount > 0) parts.add(trCount + " Tracker");
        String built = parts.isEmpty() ? "" : SearchCore.join(" · ", parts);
        r.metaCacheSize = r.sizeBytes;
        r.metaCacheSeeds = r.seeders;
        r.metaCacheDate = r.dateMs;
        r.metaCacheFilesCount = fCount;
        r.metaCacheMagLen = mLen;
        r.metaLineCache = built;
        return built;
    }

    private static final int PILL_POOL_SIZE = 10;

    private final class CardHolder {
        final LinearLayout box;
        final Drawable normalBg;
        final Drawable pickedBg;
        final TextView title;
        final LinearLayout badges;
        final TextView[] pills = new TextView[PILL_POOL_SIZE];
        final GradientDrawable[] pillBgs = new GradientDrawable[PILL_POOL_SIZE];
        final TextView metaView;
        final Button variantsBtn;
        final LinearLayout controls;
        boolean lastPicked = false;
        SearchCore.Result boundResult;
        EpisodeGrouper.Group boundGroup;

        CardHolder(LinearLayout box, Drawable normalBg, Drawable pickedBg, TextView title,
                   LinearLayout badges, TextView metaView, Button variantsBtn, LinearLayout controls) {
            this.box = box;
            this.normalBg = normalBg;
            this.pickedBg = pickedBg;
            this.title = title;
            this.badges = badges;
            this.metaView = metaView;
            this.variantsBtn = variantsBtn;
            this.controls = controls;
        }
    }

    private final class ResultListAdapter extends BaseAdapter {
        private List<EpisodeGrouper.Group> items = Collections.emptyList();

        void setGroups(List<EpisodeGrouper.Group> next) {
            this.items = next == null ? Collections.emptyList() : next;
            notifyDataSetChanged();
        }

        List<SearchCore.Result> currentPrimaries() {
            List<SearchCore.Result> out = new ArrayList<>(items.size());
            for (EpisodeGrouper.Group g : items) if (g != null && g.primary != null) out.add(g.primary);
            return out;
        }

        @Override public int getCount() { return items.size(); }
        @Override public EpisodeGrouper.Group getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            CardHolder h;
            if (convertView == null) {
                FrameLayout wrap = new FrameLayout(MainActivity.this);
                wrap.setPadding(0, 0, 0, dp(6));

                LinearLayout box = new LinearLayout(MainActivity.this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setPadding(dp(12), dp(10), dp(12), dp(8));
                Drawable normalBg = rippleBg(SURFACE, BORDER, 12);
                Drawable pickedBg = rippleBg(SELECTED_BG, TEAL, 12);
                box.setBackground(normalBg);

                TextView title = text("", 14, INK);
                title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                title.setMaxLines(2);
                title.setEllipsize(TextUtils.TruncateAt.END);
                box.addView(title);
                gap(box, 4);

                HorizontalScrollView badgeScroll = new HorizontalScrollView(MainActivity.this);
                badgeScroll.setHorizontalScrollBarEnabled(false);
                badgeScroll.setFocusable(false);
                badgeScroll.setFocusableInTouchMode(false);
                LinearLayout badges = horizontal();
                badgeScroll.addView(badges);
                box.addView(badgeScroll);

                TextView metaView = text("", 11, MUTED);
                metaView.setMaxLines(2);
                metaView.setEllipsize(TextUtils.TruncateAt.END);
                metaView.setPadding(0, dp(3), 0, 0);
                box.addView(metaView);

                Button variantsBtn = compactButton("", 11, TEAL, rippleBg(TEAL_SOFT, 0, 8), () -> { });
                variantsBtn.setFocusable(false);
                variantsBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                variantsBtn.setPadding(dp(10), dp(2), dp(10), dp(2));
                LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, dp(28));
                vlp.topMargin = dp(5);
                variantsBtn.setVisibility(View.GONE);
                box.addView(variantsBtn, vlp);

                gap(box, 6);
                LinearLayout controls = horizontal();
                Button dlBtn = compactButton("下载", 12, Color.WHITE, rippleBg(TEAL, 0, 8), () -> { });
                Button cpBtn = compactButton("复制", 12, TEAL, rippleBg(TEAL_SOFT, 0, 8), () -> { });
                Button dtBtn = compactButton("详情", 12, INK, rippleBg(BG, BORDER, 8), () -> { });
                dlBtn.setFocusable(false);
                cpBtn.setFocusable(false);
                dtBtn.setFocusable(false);
                equal(controls, dlBtn, 32, 0);
                equal(controls, cpBtn, 32, 6);
                equal(controls, dtBtn, 32, 6);
                box.addView(controls);

                h = new CardHolder(box, normalBg, pickedBg, title, badges, metaView, variantsBtn, controls);
                for (int i = 0; i < PILL_POOL_SIZE; i++) {
                    TextView pill = text("", 10, TEAL);
                    GradientDrawable pbg = bg(TEAL_SOFT, 6);
                    pill.setBackground(pbg);
                    pill.setPadding(dp(6), dp(2), dp(6), dp(2));
                    pill.setSingleLine(true);
                    LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-2, -2);
                    plp.rightMargin = dp(4);
                    pill.setVisibility(View.GONE);
                    badges.addView(pill, plp);
                    h.pills[i] = pill;
                    h.pillBgs[i] = pbg;
                }

                final CardHolder holder = h;
                box.setOnClickListener(v -> {
                    SearchCore.Result cur = holder.boundResult;
                    if (cur == null) return;
                    if (multiSelectMode) {
                        if (selectedKeys.contains(cur.key)) selectedKeys.remove(cur.key);
                        else selectedKeys.add(cur.key);
                        updateBatchBar();
                        notifyDataSetChanged();
                    } else {
                        List<SearchCore.Result> vs = holder.boundGroup != null ? holder.boundGroup.variants : Collections.singletonList(cur);
                        boolean stMode = holder.boundGroup != null && holder.boundGroup.sameTitleGroup;
                        details(cur, vs, stMode);
                    }
                });
                box.setOnLongClickListener(v -> {
                    SearchCore.Result cur = holder.boundResult;
                    if (cur == null || multiSelectMode) return false;
                    showCardQuickActions(cur);
                    return true;
                });
                variantsBtn.setOnClickListener(v -> {
                    EpisodeGrouper.Group g = holder.boundGroup;
                    if (g == null) return;
                    if (g.sameTitleGroup) details(g.primary, g.variants, true);
                    else showEpisodeVariantsDialog(g);
                });
                dlBtn.setOnClickListener(v -> { if (holder.boundResult != null) openMagnet(holder.boundResult, true); });
                cpBtn.setOnClickListener(v -> { if (holder.boundResult != null) copyMagnet(holder.boundResult, false); });
                dtBtn.setOnClickListener(v -> {
                    if (holder.boundResult != null) {
                        List<SearchCore.Result> vs = holder.boundGroup != null ? holder.boundGroup.variants : Collections.singletonList(holder.boundResult);
                        boolean stMode = holder.boundGroup != null && holder.boundGroup.sameTitleGroup;
                        details(holder.boundResult, vs, stMode);
                    }
                });

                wrap.addView(box, new FrameLayout.LayoutParams(-1, -2));
                wrap.setTag(h);
                convertView = wrap;
            } else {
                h = (CardHolder) convertView.getTag();
            }

            EpisodeGrouper.Group group = items.get(position);
            SearchCore.Result r = group.primary;
            h.boundGroup = group;
            h.boundResult = r;

            boolean picked = multiSelectMode && selectedKeys.contains(r.key);
            if (picked != h.lastPicked) {
                h.box.setBackground(picked ? h.pickedBg : h.normalBg);
                h.lastPicked = picked;
            }
            h.title.setText(multiSelectMode ? ((picked ? "☑ " : "☐ ") + r.title) : r.title);

            // Bind pooled badge pills with zero View/Drawable allocations
            int pIdx = 0;
            if (group.episode != null && pIdx < PILL_POOL_SIZE) {
                bindPill(h, pIdx++, group.episode.label, Color.WHITE, TEAL);
            }
            if (group.sameTitleGroup && group.extraCount() > 0 && pIdx < PILL_POOL_SIZE) {
                bindPill(h, pIdx++, "同名 ×" + group.variants.size() + " 磁链", Color.WHITE, TEAL);
            }
            if (SearchCore.hasDirectTorrent(r) && pIdx < PILL_POOL_SIZE) {
                bindPill(h, pIdx++, "直链种子", OK_GREEN, OK_GREEN_SOFT);
            }
            if (savedKeys.contains(r.key) && pIdx < PILL_POOL_SIZE) {
                String tagVal = effectiveFavTag(r);
                String favPill = !tagVal.isEmpty() ? ("#" + tagVal) : "已收藏";
                bindPill(h, pIdx++, favPill, WARN, WARN_SOFT);
            } else if (group.extraCount() > 0 && pIdx < PILL_POOL_SIZE) {
                boolean anySaved = false;
                for (SearchCore.Result v : group.variants) {
                    if (savedKeys.contains(v.key)) { anySaved = true; break; }
                }
                if (anySaved) bindPill(h, pIdx++, "含已收藏", WARN, WARN_SOFT);
            }
            if (deadKeys.contains(r.key) && pIdx < PILL_POOL_SIZE) {
                bindPill(h, pIdx++, "已标死种", MUTED, BG);
            }
            if (MagnetToolkit.isLikelySpam(r) && pIdx < PILL_POOL_SIZE) {
                bindPill(h, pIdx++, "疑似广告", WARN, WARN_SOFT);
            }
            if (pIdx < PILL_POOL_SIZE) {
                String srcSummary = r.sources.size() <= 1
                    ? SearchCore.join("", r.sources)
                    : r.sources.iterator().next() + " +" + (r.sources.size() - 1) + " 源";
                if (!srcSummary.isEmpty()) bindPill(h, pIdx++, srcSummary, TEAL, TEAL_SOFT);
            }
            for (String tag : MagnetToolkit.extractMediaTags(r)) {
                if (pIdx >= PILL_POOL_SIZE) break;
                bindPill(h, pIdx++, tag, TAG_INK, TAG_BG);
            }
            int typeCap = 0;
            for (String ft : r.fileTypes) {
                if (pIdx >= PILL_POOL_SIZE || typeCap >= 2) break;
                bindPill(h, pIdx++, ft, MUTED, BG);
                typeCap++;
            }
            for (int i = pIdx; i < PILL_POOL_SIZE; i++) {
                h.pills[i].setVisibility(View.GONE);
            }

            String meta = metaLine(r);
            StringBuilder detail = new StringBuilder();
            if (!meta.isEmpty()) detail.append(meta);
            if (!r.note.isEmpty()) {
                if (detail.length() > 0) detail.append('\n');
                detail.append(r.note);
            }
            if (detail.length() > 0) {
                h.metaView.setText(detail.toString());
                h.metaView.setVisibility(View.VISIBLE);
            } else {
                h.metaView.setVisibility(View.GONE);
            }

            if (group.extraCount() > 0) {
                if (group.sameTitleGroup) {
                    h.variantsBtn.setText("含 " + group.variants.size() + " 条同名不同磁链 · 点详情切换验活 ▸");
                } else {
                    h.variantsBtn.setText("同集 +" + group.extraCount() + " 个可选版本（画质 / 字幕） ▾");
                }
                h.variantsBtn.setVisibility(View.VISIBLE);
            } else {
                h.variantsBtn.setVisibility(View.GONE);
            }

            h.controls.setVisibility(multiSelectMode ? View.GONE : View.VISIBLE);
            return convertView;
        }

        private void bindPill(CardHolder h, int idx, String label, int textColor, int fillColor) {
            TextView tv = h.pills[idx];
            tv.setText(label);
            tv.setTextColor(textColor);
            h.pillBgs[idx].setColor(fillColor);
            tv.setVisibility(View.VISIBLE);
        }
    }

    private String effectiveFavTag(SearchCore.Result r) {
        if (r == null) return "";
        if (r.favTag != null && !r.favTag.trim().isEmpty()) return r.favTag.trim();
        String cached = savedTags.get(r.key);
        return cached == null ? "" : cached;
    }

    private void showCardQuickActions(SearchCore.Result r) {
        boolean isSaved = savedKeys.contains(r.key);
        String curTag = effectiveFavTag(r);
        String favAction = isSaved
            ? ("修改收藏分组" + (curTag.isEmpty() ? "" : "（当前 #" + curTag + "）"))
            : "收藏并设置分组";
        String cleanTitle = MagnetToolkit.cleanSearchTitle(r.title);
        String[] actions = {
            "复制磁链",
            "复制增强磁链（含公共节点）",
            "复制 InfoHash",
            "离线二维码（扫码传链）",
            favAction,
            "以净化片名续搜：" + (cleanTitle.length() > 18 ? cleanTitle.substring(0, 18) + "…" : cleanTitle),
            "加入全局屏蔽词库…"
        };
        alertDialog()
            .setTitle(r.title)
            .setItems(actions, (d, which) -> {
                if (which == 0) copyMagnet(r, false);
                else if (which == 1) copyMagnet(r, true);
                else if (which == 2) {
                    String h = MagnetToolkit.extractInfoHash(r.magnet);
                    if (h.isEmpty()) { toast("无可用哈希"); return; }
                    if (copyToClipboard("InfoHash", h, null)) {
                        toast("已复制哈希：" + h.substring(0, Math.min(12, h.length())) + "…");
                    }
                } else if (which == 3) {
                    showQrDialog(r);
                } else if (which == 4) {
                    if (r.favTag == null || r.favTag.isEmpty()) r.favTag = curTag;
                    chooseFavTagDialog(r, null, null);
                } else if (which == 5) {
                    reSearchCleanTitle(r.title);
                } else if (which == 6) {
                    quickAddBlockWordDialog(r.title);
                }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void reSearchCleanTitle(String rawTitle) {
        String clean = MagnetToolkit.cleanSearchTitle(rawTitle);
        if (clean.isEmpty()) { toast("无可搜索标题"); return; }
        query.setText(clean);
        query.setSelection(clean.length());
        startSearch(SearchBatch.FIRST);
    }

    private void quickAddBlockWordDialog(String sampleTitle) {
        EditText ed = new EditText(this);
        ed.setSingleLine();
        ed.setTextSize(13);
        ed.setHint("输入要屏蔽的关键词（如 cam、宣传片、广告词）");
        if (sampleTitle != null && sampleTitle.length() <= 24) ed.setText(sampleTitle);
        alertDialog()
            .setTitle("快速添加全局屏蔽词")
            .setMessage("来源标题：" + (sampleTitle == null ? "" : sampleTitle) + "\n添加后将永久在本地隐藏命中该词的条目。")
            .setView(ed)
            .setPositiveButton("添加并过滤", (d, w) -> {
                String addedRaw = ed.getText().toString().trim();
                if (addedRaw.isEmpty()) { toast("请输入屏蔽词"); return; }
                String existing = prefs.getString("globalBlocklist", "");
                List<String> merged = MagnetToolkit.parseBlocklist(existing + "\n" + addedRaw);
                prefs.edit().putString("globalBlocklist", SearchCore.join("\n", merged)).apply();
                reloadGlobalBlocklist();
                if (!savedViewActive && !results.isEmpty()) render();
                toast("已加入屏蔽词库（当前共 " + merged.size() + " 条）");
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void showEpisodeVariantsDialog(EpisodeGrouper.Group group) {
        if (group == null || group.variants.isEmpty()) return;
        String[] labels = new String[group.variants.size()];
        for (int i = 0; i < group.variants.size(); i++) {
            SearchCore.Result v = group.variants.get(i);
            List<String> tags = MagnetToolkit.extractMediaTags(v.title);
            String tagStr = tags.isEmpty() ? "" : "[" + SearchCore.join("/", tags) + "] ";
            String sizeStr = v.sizeBytes >= 0 ? " · " + humanSize(v.sizeBytes) : "";
            String seedStr = v.seeders >= 0 ? " · 做种 " + v.seeders : "";
            labels[i] = tagStr + v.title + sizeStr + seedStr;
        }
        String heading = group.episode != null ? group.episode.label + " · 共 " + labels.length + " 个版本" : "同集版本";
        alertDialog()
            .setTitle(heading)
            .setItems(labels, (d, which) -> {
                if (which >= 0 && which < group.variants.size()) details(group.variants.get(which), group.variants, false);
            })
            .setNegativeButton("关闭", null)
            .show();
    }

    private TextView fileTypeIcon(String name) {
        TextView icon = text(SearchCore.fileTypeGlyph(name), 14, Color.WHITE);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(bg(SearchCore.fileTypeColor(name), 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(30), dp(30));
        lp.rightMargin = dp(8);
        icon.setLayoutParams(lp);
        return icon;
    }

    private void renderFilePreview(LinearLayout box, SearchCore.Result r, boolean expanded, boolean loadingTorrent, String torrentError) {
        box.removeAllViews();
        boolean published = !r.sourceFileNames.isEmpty();
        final List<String> names = new ArrayList<>(published ? r.sourceFileNames : r.fileNames);
        if (names.isEmpty()) names.add(r.title);
        String noteSuffix = "";
        Matcher reported = REPORTED_FILES_PATTERN.matcher(r.note);
        if (!published && reported.find()) noteSuffix = "；站点报告 " + reported.group(1) + " 个文件但未公开名称";
        if (loadingTorrent) noteSuffix += "（正在解析直链种子清单…）";
        else if (torrentError != null && !torrentError.isEmpty() && !published) {
            noteSuffix += "（直链清单暂不可用：" + torrentError + "）";
        }
        final boolean[] sortBySize = {false};
        final int[] visibleCap = {expanded ? 140 : FILE_PREVIEW_INITIAL_CAP};
        final String[] currentFilter = {""};
        final Runnable[] renderRowsHolder = new Runnable[1];

        LinearLayout headRow = horizontal();
        TextView head = text("文件预览 · " + names.size() + " 项" + (published ? "（来源公开文件清单）" : "（来源未公开清单，按标题推断）") + noteSuffix, 12, TEAL);
        head.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        head.setPadding(0, dp(2), dp(6), dp(2));
        headRow.addView(head, new LinearLayout.LayoutParams(0, -2, 1f));
        if (!r.sourceFileSizes.isEmpty() && names.size() >= 2) {
            Button sortFilesBtn = compactButton("按大小 ↓", 10, TEAL, rippleBg(SURFACE, BORDER, 8), () -> { });
            sortFilesBtn.setPadding(dp(7), dp(2), dp(7), dp(2));
            sortFilesBtn.setOnClickListener(v -> {
                sortBySize[0] = !sortBySize[0];
                sortFilesBtn.setText(sortBySize[0] ? "原序" : "按大小 ↓");
                sortFilesBtn.setTextColor(sortBySize[0] ? Color.WHITE : TEAL);
                sortFilesBtn.setBackground(rippleBg(sortBySize[0] ? TEAL : SURFACE, sortBySize[0] ? 0 : BORDER, 8));
                renderRowsHolder[0].run();
            });
            headRow.addView(sortFilesBtn, new LinearLayout.LayoutParams(-2, dp(24)));
        }
        box.addView(headRow);
        if (names.size() >= 2) {
            String typeSummary = MagnetToolkit.summarizeFileTypes(names);
            if (!typeSummary.isEmpty()) {
                TextView sumView = text("分类汇总：" + typeSummary, 10, MUTED);
                sumView.setPadding(0, 0, 0, dp(4));
                box.addView(sumView);
            }
        }
        final LinearLayout listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        renderRowsHolder[0] = () -> {
            listContainer.removeAllViews();
            String q = SearchCore.foldedText(currentFilter[0]).trim();
            List<String> matched = new ArrayList<>();
            if (q.isEmpty()) {
                matched.addAll(names);
            } else {
                for (String n : names) {
                    if (SearchCore.foldedText(n).contains(q)) matched.add(n);
                }
            }
            if (matched.isEmpty()) {
                listContainer.addView(text("未在文件清单中匹配到：" + currentFilter[0].trim(), 11, MUTED));
                return;
            }
            if (sortBySize[0] && !r.sourceFileSizes.isEmpty()) {
                matched.sort((a, b) -> {
                    Long sa = r.sourceFileSizes.get(a);
                    Long sb = r.sourceFileSizes.get(b);
                    long va = sa == null ? -1L : sa;
                    long vb = sb == null ? -1L : sb;
                    return Long.compare(vb, va);
                });
            }
            int cap = !q.isEmpty() ? Math.max(visibleCap[0], 120) : visibleCap[0];
            int limit = Math.min(matched.size(), cap);
            for (int i = 0; i < limit; i++) {
                final String name = matched.get(i);
                LinearLayout row = horizontal();
                row.setPadding(0, dp(3), 0, dp(3));
                row.addView(fileTypeIcon(name));
                TextView label = text(name, 12, INK);
                label.setMaxLines(2);
                label.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));
                String badge = SearchCore.primaryFileType(name);
                Long fileSize = r.sourceFileSizes.get(name);
                if (fileSize != null && fileSize > 0) {
                    badge = humanSize(fileSize) + " · " + badge;
                }
                TextView type = text(badge, 10, MUTED);
                type.setPadding(dp(6), 0, 0, 0);
                row.addView(type);
                row.setOnClickListener(v -> {
                    if (copyToClipboard("文件名", name, null)) {
                        String shortName = name.length() > 28 ? name.substring(0, 28) + "…" : name;
                        toast("已复制文件名：" + shortName);
                    }
                });
                listContainer.addView(row);
            }
            if (matched.size() > limit) {
                int step = Math.min(100, matched.size() - limit);
                Button showMore = compactButton(
                    "继续展开 " + step + " 项（已显示 " + limit + " / " + matched.size() + "）",
                    11, TEAL, rippleBg(TEAL_SOFT, 0, 8), () -> {
                        visibleCap[0] = limit + 100;
                        renderRowsHolder[0].run();
                    });
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, dp(30));
                slp.topMargin = dp(4);
                listContainer.addView(showMore, slp);
            }
        };
        if (names.size() > 6) {
            EditText fileFilterBox = new EditText(this);
            fileFilterBox.setSingleLine();
            fileFilterBox.setTextSize(12);
            fileFilterBox.setTextColor(INK);
            fileFilterBox.setHintTextColor(MUTED);
            fileFilterBox.setBackground(strokeBg(SURFACE, BORDER, 6));
            fileFilterBox.setPadding(dp(8), dp(4), dp(8), dp(4));
            fileFilterBox.setHint("筛查文件清单（共 " + names.size() + " 项，如 mkv / 字幕 / E01）");
            fileFilterBox.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    currentFilter[0] = s == null ? "" : s.toString();
                    renderRowsHolder[0].run();
                }
                @Override public void afterTextChanged(Editable s) { }
            });
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, dp(32));
            flp.bottomMargin = dp(4);
            box.addView(fileFilterBox, flp);
        }
        renderRowsHolder[0].run();
        box.addView(listContainer);
    }

    private List<String> customTrackers() {
        List<String> custom = MagnetToolkit.parseCustomTrackers(prefs.getString("customTrackers", ""));
        if (custom.isEmpty()) return MagnetToolkit.DEFAULT_PUBLIC_TRACKERS;
        List<String> merged = new ArrayList<>(custom);
        merged.addAll(MagnetToolkit.DEFAULT_PUBLIC_TRACKERS);
        return merged;
    }

    private String effectiveMagnet(SearchCore.Result r, boolean forceEnrich) {
        if (r == null) return "";
        if (r.privateTorrent) return r.magnet;
        if (forceEnrich || prefs.getBoolean("autoEnrichTrackers", false)) {
            return MagnetToolkit.enrichWithTrackers(r.magnet, customTrackers());
        }
        return r.magnet;
    }

    private String preferredDownloaderPkg() {
        return prefs.getString("downloaderPkg", "com.delphicoder.flud").trim();
    }

    private String preferredDownloaderLabel() {
        String pkg = preferredDownloaderPkg();
        if (pkg.isEmpty()) return "系统选择下载";
        if ("com.delphicoder.flud".equals(pkg)) return "Flud 下载";
        if ("org.proninyaroslav.libretorrent".equals(pkg)) return "LibreTorrent 下载";
        if ("com.xunlei.downloadprovider".equals(pkg)) return "迅雷下载";
        return "默认下载器";
    }

    private void details(SearchCore.Result r) {
        details(r, r == null ? Collections.emptyList() : Collections.singletonList(r), true);
    }

    private void details(SearchCore.Result initial, List<SearchCore.Result> rawVariants) {
        details(initial, rawVariants, true);
    }

    private String formatVariantTab(int index, SearchCore.Result v) {
        boolean isDead = deadKeys.contains(v.key);
        StringBuilder sb = new StringBuilder(isDead ? "✗ 磁链 " : "磁链 ").append(index + 1);
        int clues = 0;
        if (SearchCore.hasDirectTorrent(v)) { sb.append(" · 直链"); clues++; }
        if (v.seeders >= 0 && clues < 2) { sb.append(" · ").append(v.seeders).append("种"); clues++; }
        if (v.sizeBytes > 0 && clues < 2) { sb.append(" · ").append(humanSize(v.sizeBytes)); clues++; }
        int tr = MagnetToolkit.countTrackers(v.magnet);
        if (tr > 0 && clues < 2) { sb.append(" · ").append(tr).append("TR"); clues++; }
        if (clues == 0) {
            String h = MagnetToolkit.extractInfoHash(v.magnet);
            if (h.length() >= 6) sb.append(" · #").append(h.substring(0, 6));
        }
        return sb.toString();
    }

    private void details(SearchCore.Result initial, List<SearchCore.Result> rawVariants, final boolean sameTitleMode) {
        if (initial == null) return;
        final List<SearchCore.Result> variants = new ArrayList<>();
        Set<String> seenVar = new HashSet<>();
        if (rawVariants != null) {
            for (SearchCore.Result v : rawVariants) {
                if (v != null && seenVar.add(v.key)) variants.add(v);
            }
        }
        if (seenVar.add(initial.key)) variants.add(0, initial);
        int startIdx = 0;
        for (int i = 0; i < variants.size(); i++) {
            if (variants.get(i).key.equals(initial.key)) { startIdx = i; break; }
        }

        LinearLayout dialogRoot = new LinearLayout(this);
        dialogRoot.setOrientation(LinearLayout.VERTICAL);

        final AlertDialog[] detailDlgHolder = new AlertDialog[1];
        final java.util.concurrent.atomic.AtomicInteger switchGen = new java.util.concurrent.atomic.AtomicInteger(0);
        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(8), dp(16), dp(8));

        final ScrollView scroll = new ScrollView(this);
        scroll.setFocusableInTouchMode(true);
        scroll.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        scroll.addView(body);

        final Button[] tabBtns = variants.size() > 1 ? new Button[variants.size()] : null;
        final int[] activeIdx = {startIdx};
        final Runnable[] refreshTabsHolder = new Runnable[1];
        final java.util.function.IntConsumer[] selectVariantHolder = new java.util.function.IntConsumer[1];

        refreshTabsHolder[0] = () -> {
            if (tabBtns == null) return;
            for (int i = 0; i < tabBtns.length; i++) {
                boolean on = i == activeIdx[0];
                boolean isDead = deadKeys.contains(variants.get(i).key);
                tabBtns[i].setText(formatVariantTab(i, variants.get(i)));
                if (on) {
                    tabBtns[i].setTextColor(Color.WHITE);
                    tabBtns[i].setBackground(rippleBg(isDead ? WARN : TEAL, 0, 8));
                } else {
                    tabBtns[i].setTextColor(isDead ? MUTED : TEAL);
                    tabBtns[i].setBackground(rippleBg(isDead ? BG : SURFACE, BORDER, 8));
                }
                tabBtns[i].setTypeface(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL);
            }
        };

        selectVariantHolder[0] = idx -> {
            if (idx < 0 || idx >= variants.size()) return;
            activeIdx[0] = idx;
            refreshTabsHolder[0].run();
            SearchCore.Result cand = variants.get(idx);
            if (detailDlgHolder[0] != null) detailDlgHolder[0].setTitle(cand.title);
            bindDetailBody(body, cand, variants, detailDlgHolder, switchGen, idx, sameTitleMode, refreshTabsHolder[0], selectVariantHolder[0]);
            scroll.scrollTo(0, 0);
        };

        if (variants.size() > 1) {
            LinearLayout switcherWrap = new LinearLayout(this);
            switcherWrap.setOrientation(LinearLayout.VERTICAL);
            switcherWrap.setPadding(dp(16), dp(8), dp(16), dp(4));

            LinearLayout switcherBox = new LinearLayout(this);
            switcherBox.setOrientation(LinearLayout.VERTICAL);
            switcherBox.setBackground(strokeBg(BG, BORDER, 10));
            switcherBox.setPadding(dp(10), dp(7), dp(10), dp(7));
            String headCap = sameTitleMode
                ? "同名备选磁链 · 共 " + variants.size() + " 条不同哈希（切换验证活种）"
                : "同集可选版本 · 共 " + variants.size() + " 条不同磁链（切换对比）";
            TextView swHead = text(headCap, 11, TEAL);
            swHead.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            switcherBox.addView(swHead);
            gap(switcherBox, 5);

            HorizontalScrollView tabScroll = new HorizontalScrollView(this);
            tabScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout tabRow = horizontal();

            for (int i = 0; i < variants.size(); i++) {
                final int idx = i;
                Button tb = compactButton(formatVariantTab(i, variants.get(i)), 11, TEAL, null, () -> {
                    if (activeIdx[0] == idx) return;
                    selectVariantHolder[0].accept(idx);
                });
                tb.setPadding(dp(9), dp(2), dp(9), dp(2));
                tabBtns[i] = tb;
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, dp(28));
                if (i > 0) tlp.leftMargin = dp(5);
                tabRow.addView(tb, tlp);
            }
            refreshTabsHolder[0].run();
            tabScroll.addView(tabRow);
            switcherBox.addView(tabScroll);
            switcherWrap.addView(switcherBox);
            dialogRoot.addView(switcherWrap);
        }

        dialogRoot.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        bindDetailBody(body, variants.get(startIdx), variants, detailDlgHolder, switchGen, startIdx, sameTitleMode, refreshTabsHolder[0], selectVariantHolder[0]);

        detailDlgHolder[0] = alertDialog()
            .setTitle(variants.get(startIdx).title)
            .setView(dialogRoot)
            .setNegativeButton("关闭", null)
            .create();
        detailDlgHolder[0].setOnDismissListener(d -> switchGen.incrementAndGet());
        detailDlgHolder[0].show();
        scroll.post(() -> {
            scroll.requestFocus();
            scroll.scrollTo(0, 0);
        });
    }

    private void bindDetailBody(LinearLayout content, SearchCore.Result r, List<SearchCore.Result> variants,
            AlertDialog[] detailDlgHolder, java.util.concurrent.atomic.AtomicInteger switchGen,
            int variantIdx, boolean sameTitleMode, Runnable refreshTabs, java.util.function.IntConsumer selectVariant) {
        final int gen = switchGen.incrementAndGet();
        final int variantTotal = variants.size();
        content.removeAllViews();

        String when = uiTimestamp.format(new Date(r.observedAt));
        boolean validPage = SearchCore.isHttpUrl(r.page);
        String pageUrl = validPage ? r.page.trim() : "无";
        String types = r.fileTypes.isEmpty() ? "未提供文件类型" : SearchCore.join("、", r.fileTypes);
        List<String> trackers = MagnetToolkit.extractTrackers(r.magnet);
        String infoHash = MagnetToolkit.extractInfoHash(r.magnet);

        final Button[] tagBtnHolder = new Button[1];

        // Row 1: Primary download, copy, favorite
        LinearLayout actionRow1 = horizontal();
        equal(actionRow1, compactButton(preferredDownloaderLabel(), 12, Color.WHITE, rippleBg(TEAL, 0, 8), () -> openMagnet(r, true)), 36, 0);
        equal(actionRow1, compactButton("复制磁力", 12, TEAL, rippleBg(TEAL_SOFT, 0, 8), () -> copyMagnet(r, false)), 36, 6);
        final Button[] favBtnHolder = new Button[1];
        favBtnHolder[0] = compactButton(savedKeys.contains(r.key) ? "取消收藏" : "收藏", 12, INK, rippleBg(BG, BORDER, 8), () -> {
            if (savedKeys.contains(r.key)) {
                unsave(r.key);
                r.favTag = "";
                favBtnHolder[0].setText("收藏");
                if (tagBtnHolder[0] != null) tagBtnHolder[0].setText("收藏分组");
            } else {
                save(r);
                favBtnHolder[0].setText("取消收藏");
            }
            if (savedViewActive) renderSavedView();
            else if (!currentQuery.isEmpty() || !results.isEmpty()) render();
        });
        equal(actionRow1, favBtnHolder[0], 36, 6);
        content.addView(actionRow1);
        gap(content, 6);

        // Row 2: Magnet utility tools (enrich trackers, copy hash, clean magnet, share)
        LinearLayout actionRow2 = horizontal();
        equal(actionRow2, compactButton("增强磁链", 11, TEAL, rippleBg(TEAL_SOFT, 0, 8), () -> copyMagnet(r, true)), 32, 0);
        equal(actionRow2, compactButton("复制哈希", 11, INK, rippleBg(SURFACE, BORDER, 8), () -> {
            if (infoHash.isEmpty()) { toast("无可用哈希"); return; }
            if (copyToClipboard("InfoHash", infoHash, null)) {
                toast("已复制哈希：" + infoHash.substring(0, Math.min(12, infoHash.length())) + "…");
            }
        }), 32, 4);
        equal(actionRow2, compactButton("精简磁链", 11, INK, rippleBg(SURFACE, BORDER, 8), () -> {
            if (r.privateTorrent) { toast("私有种子请直接使用原 .torrent 文件"); return; }
            String clean = MagnetToolkit.stripTrackers(r.magnet);
            if (copyToClipboard(r.title, clean, null)) {
                toast("已复制精简磁链（不含 Tracker）");
            }
        }), 32, 4);
        equal(actionRow2, compactButton("分享", 11, INK, rippleBg(SURFACE, BORDER, 8), () -> {
            if (r.privateTorrent) { toast("私有种子请通过原 .torrent 交接"); return; }
            shareText(r.title, r.title + "\n" + effectiveMagnet(r, false));
        }), 32, 4);
        content.addView(actionRow2);
        gap(content, 6);

        // Row 3: Alternate downloader, offline QR code, favorite group tag, clean-title re-search
        LinearLayout actionRow3 = horizontal();
        equal(actionRow3, compactButton("换下载器", 11, INK, rippleBg(SURFACE, BORDER, 8), () -> openMagnet(r, false)), 30, 0);
        equal(actionRow3, compactButton("二维码", 11, TEAL, rippleBg(TEAL_SOFT, 0, 8), () -> showQrDialog(r)), 30, 4);
        String existingTag = effectiveFavTag(r);
        if ((r.favTag == null || r.favTag.isEmpty()) && !existingTag.isEmpty()) r.favTag = existingTag;
        String tagCap = !existingTag.isEmpty() ? ("分组:" + existingTag) : "收藏分组";
        tagBtnHolder[0] = compactButton(tagCap, 11, INK, rippleBg(SURFACE, BORDER, 8),
            () -> chooseFavTagDialog(r, favBtnHolder[0], tagBtnHolder[0]));
        equal(actionRow3, tagBtnHolder[0], 30, 4);
        equal(actionRow3, compactButton("搜同类", 11, TEAL, rippleBg(SURFACE, BORDER, 8), () -> {
            if (detailDlgHolder[0] != null) detailDlgHolder[0].dismiss();
            reSearchCleanTitle(r.title);
        }), 30, 4);
        content.addView(actionRow3);
        gap(content, 5);
        LinearLayout actionRow4 = horizontal();
        int added = 0;
        if (SearchCore.hasDirectTorrent(r)) {
            equal(actionRow4, compactButton("种子直链", 11, OK_GREEN, rippleBg(OK_GREEN_SOFT, OK_GREEN, 8), () -> openUrl(r.torrentUrl)), 30, 0);
            added++;
        }
        if (validPage) {
            equal(actionRow4, compactButton("原始页面", 11, TEAL, rippleBg(SURFACE, BORDER, 8), () -> openUrl(pageUrl)), 30, added > 0 ? 4 : 0);
            added++;
        }
        boolean isDead = deadKeys.contains(r.key);
        Button deadBtn = compactButton(isDead ? "取消死种" : "标死种", 11, isDead ? TEAL : WARN,
            rippleBg(isDead ? TEAL_SOFT : SURFACE, isDead ? 0 : WARN, 8), () -> {
                boolean markedDead = toggleDeadKey(r.key);
                if (refreshTabs != null) refreshTabs.run();
                if (savedViewActive) resultAdapter.notifyDataSetChanged();
                else if (!results.isEmpty()) render();
                if (markedDead && variantTotal > 1) {
                    int nextAlive = -1;
                    for (int step = 1; step < variantTotal; step++) {
                        int cand = (variantIdx + step) % variantTotal;
                        if (!deadKeys.contains(variants.get(cand).key)) { nextAlive = cand; break; }
                    }
                    if (nextAlive >= 0 && selectVariant != null) {
                        toast("已标为死种，已自动切至磁链 " + (nextAlive + 1));
                        selectVariant.accept(nextAlive);
                        return;
                    }
                }
                toast(markedDead ? "已标为死种（列表将自动降权）" : "已恢复为正常磁链");
                if (selectVariant != null) selectVariant.accept(variantIdx);
            });
        equal(actionRow4, deadBtn, 30, added > 0 ? 4 : 0);
        content.addView(actionRow4);
        gap(content, 10);

        // Structured File Preview box right below compact actions.
        LinearLayout files = new LinearLayout(this);
        files.setOrientation(LinearLayout.VERTICAL);
        files.setBackground(strokeBg(BG, BORDER, 10));
        files.setPadding(dp(10), dp(8), dp(10), dp(8));
        boolean willFetchTorrent = r.sourceFileNames.isEmpty() && SearchCore.canFetchUrl(r.torrentUrl);
        renderFilePreview(files, r, false, willFetchTorrent, null);
        content.addView(files);
        gap(content, 8);

        // Expandable Tracker Diagnostic Box
        LinearLayout trBox = new LinearLayout(this);
        trBox.setOrientation(LinearLayout.VERTICAL);
        trBox.setBackground(strokeBg(BG, BORDER, 10));
        trBox.setPadding(dp(10), dp(6), dp(10), dp(6));
        String trHeadText = trackers.isEmpty()
            ? "Tracker · 0 个（点击上方“增强磁链”可追加 " + MagnetToolkit.DEFAULT_PUBLIC_TRACKERS.size() + " 个公共节点）"
            : "Tracker · " + trackers.size() + " 个（点击展开/收起列表）";
        TextView trHead = text(trHeadText, 11, trackers.isEmpty() ? WARN : TEAL);
        trHead.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        trBox.addView(trHead);
        if (!trackers.isEmpty()) {
            TextView trList = text(SearchCore.join("\n", trackers), 10, MUTED);
            trList.setTypeface(Typeface.MONOSPACE);
            trList.setTextIsSelectable(true);
            trList.setPadding(0, dp(4), 0, 0);
            trList.setVisibility(View.GONE);
            trBox.addView(trList);
            trHead.setOnClickListener(v -> trList.setVisibility(trList.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        }
        content.addView(trBox);
        gap(content, 8);

        String metaSummary = metaLine(r);
        StringBuilder metaText = new StringBuilder();
        if (variantTotal > 1) {
            metaText.append("当前磁链：第 ").append(variantIdx + 1).append("/").append(variantTotal)
                .append(sameTitleMode ? " 条同名备选" : " 个同集版本")
                .append(deadKeys.contains(r.key) ? "（已标死种）" : "")
                .append("\n");
        }
        if (r.sources.size() <= 6) {
            metaText.append("来源：").append(SearchCore.join(", ", r.sources));
        } else {
            List<String> headSrc = new ArrayList<>(6);
            int c = 0;
            for (String s : r.sources) { headSrc.add(s); if (++c >= 6) break; }
            metaText.append("来源：").append(SearchCore.join(", ", headSrc)).append(" 等共 ").append(r.sources.size()).append(" 个来源");
        }
        metaText.append("\n哈希：").append(infoHash.isEmpty() ? r.key : infoHash);
        if (!metaSummary.isEmpty()) metaText.append("\n参数：").append(metaSummary);
        metaText.append("\n读取时间：").append(when);
        if (!r.note.isEmpty()) metaText.append("\n说明：").append(r.note);
        metaText.append("\n原始页面：").append(pageUrl);
        metaText.append("\n文件类型：").append(types);
        if (r.torrentUrl != null) metaText.append("\n种子直链：").append(r.torrentUrl);
        TextView meta = text(metaText.toString(), 11, MUTED);
        meta.setTextIsSelectable(true);
        content.addView(meta);
        gap(content, 8);

        TextView magnetBox = text(r.magnet, 11, INK);
        magnetBox.setTypeface(Typeface.MONOSPACE);
        magnetBox.setTextIsSelectable(true);
        magnetBox.setBackground(strokeBg(BG, BORDER, 8));
        magnetBox.setPadding(dp(8), dp(6), dp(8), dp(6));
        content.addView(magnetBox);

        if (willFetchTorrent) {
            detailExecutor.submit(() -> {
                try {
                    Map<String, String> headers = new LinkedHashMap<>();
                    headers.put("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36");
                    headers.put("Accept", "application/x-bittorrent,application/octet-stream,*/*;q=0.8");
                    if (validPage) headers.put("Referer", pageUrl);
                    byte[] bytes = SearchCore.getWithHeaders(r.torrentUrl, headers);
                    SearchCore.Result parsed = SearchCore.torrent(bytes, "种子直链文件清单");
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed() || switchGen.get() != gen) return;
                        SearchCore.Result updated = r.copySnapshot();
                        for (String name : parsed.sourceFileNames) updated.addFileName(name);
                        updated.sourceFileSizes.putAll(parsed.sourceFileSizes);
                        if (updated.sizeBytes <= 0 && parsed.sizeBytes > 0) updated.sizeBytes = parsed.sizeBytes;
                        if (updated.dateMs < 0 && parsed.dateMs >= 0) updated.dateMs = parsed.dateMs;
                        updated.metaLineCache = null;
                        updated.prewarmSearchCaches();
                        if (variantIdx >= 0 && variantIdx < variants.size()) {
                            variants.set(variantIdx, updated);
                        }
                        if (results.containsKey(updated.key)) {
                            results.put(updated.key, updated);
                            representationVersion++;
                        }
                        renderFilePreview(files, updated, false, false, null);
                        if (resultAdapter != null) resultAdapter.notifyDataSetChanged();
                        if (savedKeys.contains(updated.key)) saveSilent(updated);
                    });
                } catch (Exception failure) {
                    final String why = SearchCore.describeFailure(failure);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed() || switchGen.get() != gen) return;
                        renderFilePreview(files, r, false, false, why);
                    });
                }
            });
        }
    }

    private void showQrDialog(SearchCore.Result r) {
        if (r == null) return;
        if (r.privateTorrent) {
            toast("私有种子请直接使用原 .torrent 文件，不建议通过磁链二维码传播");
            return;
        }
        final String minimalLink = "magnet:?xt=" + r.key;
        final String cleanLink = MagnetToolkit.stripTrackers(r.magnet);
        final String trackedLink = MagnetToolkit.capTrackers(effectiveMagnet(r, true), 10);
        final int[] qrMode = {cleanLink.getBytes(StandardCharsets.UTF_8).length > 900 ? 0 : 1};

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(8));

        final int padPx = dp(8);
        ImageView qrImage = new ImageView(this);
        qrImage.setScaleType(ImageView.ScaleType.CENTER);
        qrImage.setBackgroundColor(Color.WHITE);
        qrImage.setPadding(padPx, padPx, padPx, padPx);
        box.addView(qrImage, new LinearLayout.LayoutParams(dp(256), dp(256)));
        gap(box, 8);

        TextView caption = text("", 11, MUTED);
        caption.setGravity(Gravity.CENTER);
        box.addView(caption);
        gap(box, 8);

        final String[] modeLabels = {"极简哈希", "标准磁链", "含Tracker"};
        final Button[] modeBtns = new Button[3];
        LinearLayout modeRow = horizontal();
        box.addView(modeRow, new LinearLayout.LayoutParams(-1, dp(32)));

        final Bitmap[] currentBmp = {null};
        final String[] activeQrPayload = {cleanLink};
        final java.util.concurrent.atomic.AtomicInteger qrGen = new java.util.concurrent.atomic.AtomicInteger(0);
        final int targetPx = dp(240);
        Runnable refreshModeBtns = () -> {
            for (int i = 0; i < modeBtns.length; i++) {
                boolean on = qrMode[0] == i;
                modeBtns[i].setTextColor(on ? Color.WHITE : TEAL);
                modeBtns[i].setBackground(rippleBg(on ? TEAL : SURFACE, on ? 0 : BORDER, 8));
            }
        };
        Runnable drawQr = () -> {
            final int gen = qrGen.incrementAndGet();
            final int mode = qrMode[0];
            String cand = mode == 0 ? minimalLink : (mode == 2 ? trackedLink : cleanLink);
            final boolean autoDowngraded = cand.getBytes(StandardCharsets.UTF_8).length > 2900;
            if (autoDowngraded) {
                cand = minimalLink;
            }
            final String target = cand;
            activeQrPayload[0] = target;
            refreshModeBtns.run();
            caption.setText("正在生成二维码…");
            detailExecutor.submit(() -> {
                try {
                    final MiniQrCode qr = MiniQrCode.encode(target);
                    final Bitmap bmp = renderQrBitmap(qr, targetPx);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed() || qrGen.get() != gen) {
                            if (!bmp.isRecycled()) bmp.recycle();
                            return;
                        }
                        Bitmap prev = currentBmp[0];
                        currentBmp[0] = bmp;
                        int exactViewDim = bmp.getWidth() + padPx * 2;
                        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(exactViewDim, exactViewDim);
                        qrImage.setLayoutParams(qlp);
                        android.graphics.drawable.BitmapDrawable drawable =
                            new android.graphics.drawable.BitmapDrawable(getResources(), bmp);
                        drawable.setFilterBitmap(false);
                        drawable.setDither(false);
                        qrImage.setImageDrawable(drawable);
                        if (prev != null && !prev.isRecycled()) prev.recycle();
                        String modeDesc = autoDowngraded
                            ? "超长自动降为极简哈希"
                            : (mode == 0 ? "极简哈希（超远距秒扫）" : (mode == 2 ? "含公共节点磁链" : "标准磁链（带片名）"));
                        caption.setText(modeDesc + " · V" + qr.version + " (" + qr.size + "×" + qr.size + ") · 扫码直传电脑/NAS");
                    });
                } catch (Exception e) {
                    final String msg = e.getMessage();
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed() && qrGen.get() == gen) {
                            caption.setText("二维码生成失败：" + msg);
                        }
                    });
                }
            });
        };
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            modeBtns[i] = compactButton(modeLabels[i], 11, TEAL, null, () -> {
                if (qrMode[0] == idx) return;
                qrMode[0] = idx;
                drawQr.run();
            });
            equal(modeRow, modeBtns[i], 30, i > 0 ? 4 : 0);
        }
        drawQr.run();

        AlertDialog qrDlg = alertDialog()
            .setTitle("离线磁链二维码")
            .setView(box)
            .setPositiveButton("复制当前磁链", (d, w) -> {
                String link = activeQrPayload[0];
                if (copyToClipboard(r.title, link, null)) toast("已复制二维码对应磁链");
            })
            .setNegativeButton("关闭", null)
            .create();
        qrDlg.setOnDismissListener(d -> {
            qrGen.incrementAndGet();
            qrImage.setImageDrawable(null);
            if (currentBmp[0] != null && !currentBmp[0].isRecycled()) {
                currentBmp[0].recycle();
                currentBmp[0] = null;
            }
        });
        qrDlg.show();
        if (qrDlg.getWindow() != null) {
            WindowManager.LayoutParams wlp = qrDlg.getWindow().getAttributes();
            wlp.screenBrightness = 1.0f;
            qrDlg.getWindow().setAttributes(wlp);
        }
    }

    private static Bitmap renderQrBitmap(MiniQrCode qr, int targetPx) {
        int quiet = 4;
        int totalMods = qr.size + quiet * 2;
        int scale = Math.max(2, targetPx / totalMods);
        int dim = totalMods * scale;
        int[] pixels = new int[dim * dim];
        Arrays.fill(pixels, Color.WHITE);
        for (int my = 0; my < qr.size; my++) {
            for (int mx = 0; mx < qr.size; mx++) {
                if (!qr.getModule(mx, my)) continue;
                int py0 = (my + quiet) * scale;
                int px0 = (mx + quiet) * scale;
                for (int dy = 0; dy < scale; dy++) {
                    int rowOff = (py0 + dy) * dim + px0;
                    for (int dx = 0; dx < scale; dx++) pixels[rowOff + dx] = Color.BLACK;
                }
            }
        }
        return Bitmap.createBitmap(pixels, dim, dim, Bitmap.Config.ARGB_8888);
    }

    private void chooseFavTagDialog(SearchCore.Result r, Button favBtn, Button tagBtn) {
        LinkedHashSet<String> knownTags = new LinkedHashSet<>();
        for (String d : DEFAULT_FAV_TAGS) knownTags.add(d);
        for (String savedTag : savedTags.values()) {
            if (savedTag != null && !savedTag.trim().isEmpty()) knownTags.add(savedTag.trim());
        }
        if (r != null && r.favTag != null && !r.favTag.trim().isEmpty()) knownTags.add(r.favTag.trim());
        List<String> options = new ArrayList<>();
        options.add("清除分组（未分组）");
        options.addAll(knownTags);
        options.add("自定义新分组…");
        String[] items = options.toArray(new String[0]);
        alertDialog()
            .setTitle("设置收藏分组标签")
            .setItems(items, (d, which) -> {
                if (which == 0) {
                    applyFavTag(r, "", favBtn, tagBtn);
                } else if (which == items.length - 1) {
                    EditText input = new EditText(this);
                    input.setSingleLine();
                    input.setHint("输入自定义分组名（如：美剧、教程）");
                    input.setText(r.favTag == null ? "" : r.favTag);
                    alertDialog().setTitle("自定义收藏分组").setView(input)
                        .setPositiveButton("确定", (d2, w2) -> {
                            String custom = input.getText().toString().trim();
                            if (custom.length() > 16) custom = custom.substring(0, 16);
                            applyFavTag(r, custom, favBtn, tagBtn);
                        })
                        .setNegativeButton("取消", null).show();
                } else {
                    applyFavTag(r, items[which], favBtn, tagBtn);
                }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void applyFavTag(SearchCore.Result r, String tag, Button favBtn, Button tagBtn) {
        r.favTag = tag == null ? "" : tag.trim();
        saveBatchSilent(Collections.singletonList(r), true);
        if (favBtn != null) favBtn.setText("取消收藏");
        if (tagBtn != null) tagBtn.setText(r.favTag.isEmpty() ? "收藏分组" : ("分组:" + r.favTag));
        toast(r.favTag.isEmpty() ? "已清除分组并保存收藏" : "已归入收藏分组：#" + r.favTag);
        if (savedViewActive) {
            activeFavSearch = null;
            renderSavedView();
        } else if (!results.isEmpty()) {
            resultAdapter.notifyDataSetChanged();
        }
    }

    private void openMagnet(SearchCore.Result r, boolean usePreferred) {
        String prefPkg = usePreferred ? preferredDownloaderPkg() : "";
        if (r.torrentUri != null && r.torrentUri.startsWith("content://")) {
            Uri uri = Uri.parse(r.torrentUri);
            Intent file = new Intent(Intent.ACTION_VIEW);
            file.setDataAndType(uri, "application/x-bittorrent");
            file.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            file.setClipData(ClipData.newRawUri("原始种子文件", uri));
            if (!prefPkg.isEmpty()) file.setPackage(prefPkg);
            try { startActivity(!prefPkg.isEmpty() ? file : Intent.createChooser(file, "选择种子下载器")); }
            catch (ActivityNotFoundException e) {
                if (!prefPkg.isEmpty()) {
                    openMagnet(r, false);
                } else {
                    toast("未找到支持 .torrent 的下载器应用");
                }
            }
            catch (SecurityException e) {
                alertDialog().setTitle("请重新导入种子文件")
                    .setMessage("原文件的读取授权已失效，请重新选择原始 .torrent 文件。")
                    .setPositiveButton("重新导入", (d, w) -> pickTorrent()).setNegativeButton("取消", null).show();
            }
            return;
        }
        if (r.privateTorrent) {
            alertDialog().setTitle("请使用原始种子文件").setMessage(r.note).setPositiveButton("知道了", null).show();
            return;
        }
        String link = effectiveMagnet(r, false);
        if (link.length() > 12000) link = MagnetToolkit.capTrackers(link, 25);
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(link));
        if (!prefPkg.isEmpty()) i.setPackage(prefPkg);
        try { startActivity(!prefPkg.isEmpty() ? i : Intent.createChooser(i, "选择下载器")); }
        catch (ActivityNotFoundException e) {
            if (!prefPkg.isEmpty()) {
                // Auto-fallback to system magnet chooser when preferred package (e.g. Flud) is not installed.
                try {
                    startActivity(Intent.createChooser(new Intent(Intent.ACTION_VIEW, Uri.parse(link)), "选择下载器"));
                    return;
                } catch (ActivityNotFoundException ignored) { }
            }
            alertDialog().setTitle("未找到可用下载器")
                .setMessage("当前设备未安装支持 magnet 磁力链接的下载客户端。可安装 Flud、LibreTorrent 等客户端后再试，或先复制磁链。")
                .setPositiveButton("Flud 官方页面", (d, w) -> openUrl("https://play.google.com/store/apps/details?id=com.delphicoder.flud"))
                .setNeutralButton("复制磁链", (d, w) -> copyMagnet(r, false))
                .setNegativeButton("关闭", null).show();
        }
    }

    /** Safe clipboard write guarding Android Binder 1 MiB limit & ROM security errors. */
    private boolean copyToClipboard(String label, String textBody, String tooLargeMsg) {
        if (textBody == null) return false;
        if (textBody.length() > MAX_CLIPBOARD_CHARS) {
            toast(tooLargeMsg != null ? tooLargeMsg : "内容超过剪贴板安全上限，请改用文件导出");
            return false;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm == null) { toast("系统剪贴板不可用"); return false; }
            cm.setPrimaryClip(ClipData.newPlainText(label == null ? "磁迹" : label, textBody));
            return true;
        } catch (RuntimeException e) {
            toast(tooLargeMsg != null ? tooLargeMsg : "写入剪贴板失败，请改用文件导出");
            return false;
        }
    }

    private void copyMagnet(SearchCore.Result r, boolean forceEnrich) {
        if (r.privateTorrent) {
            alertDialog().setTitle("请交接原始种子文件")
                .setMessage("磁链不携带 private 标记。请用下载器打开导入的原始 .torrent 文件，以保留元数据和私有种子设置。")
                .setPositiveButton("知道了", null).show();
            return;
        }
        String link = effectiveMagnet(r, forceEnrich);
        if (copyToClipboard(r.title, link, null)) {
            toast(forceEnrich ? "已复制增强磁链（含公共 Tracker）" : "磁力已复制");
        }
    }

    private void shareText(String subject, String textBody) {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_SUBJECT, subject);
        i.putExtra(Intent.EXTRA_TEXT, textBody);
        try { startActivity(Intent.createChooser(i, "分享磁力链接")); }
        catch (ActivityNotFoundException e) { toast("未找到可分享的应用"); }
    }

    private void extractFromClipboard() {
        String clipText = "";
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).getText();
                if (cs != null) clipText = cs.toString();
            }
        } catch (Exception ignored) { }

        List<SearchCore.Result> extracted = MagnetToolkit.extractMagnetsFromText(clipText);
        if (!extracted.isEmpty()) {
            loadExtractedResults(extracted);
            return;
        }
        EditText pasteBox = new EditText(this);
        pasteBox.setMinLines(5);
        pasteBox.setGravity(Gravity.TOP);
        pasteBox.setTextSize(12);
        pasteBox.setHint("粘贴包含磁力链接（magnet:?...）或 40 位 BTIH 哈希的任意文本，支持一次提取多条");
        alertDialog()
            .setTitle("批量提取磁链 / 哈希")
            .setView(pasteBox)
            .setPositiveButton("提取", (d, w) -> {
                List<SearchCore.Result> list = MagnetToolkit.extractMagnetsFromText(pasteBox.getText().toString());
                if (list.isEmpty()) { toast("未在文本中识别到有效磁链或 40 位哈希"); return; }
                loadExtractedResults(list);
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void loadExtractedResults(List<SearchCore.Result> extracted) {
        if (!savedViewActive && !currentQuery.isEmpty() && !results.isEmpty()) saveToLruCache();
        cancel();
        results.clear();
        aliasToPrimaryKey.clear();
        for (SearchCore.Result r : extracted) mergeResult(r);
        showLocal("剪贴板提取 · " + results.size() + " 条磁链");
        toast("已识别并去重 " + results.size() + " 条磁链");
    }

    private void openUrl(String url) {
        if (!SearchCore.isHttpUrl(url)) {
            toast("链接地址无效或协议不受支持");
            return;
        }
        try {
            String host = new java.net.URL(url.trim()).getHost();
            if (SearchCore.isBlockedHost(host)) {
                toast("拒绝打开受限本机或内网地址");
                return;
            }
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url.trim().replace(" ", "%20"))));
        } catch (ActivityNotFoundException e) {
            toast("没有可打开此地址的浏览器");
        } catch (Exception e) {
            toast("无法打开链接：" + e.getMessage());
        }
    }

    private void incoming(String raw) {
        try {
            String norm = SearchCore.normalizeMagnet(raw);
            String dn = MagnetToolkit.extractDisplayName(norm);
            String title = dn.isEmpty() ? "导入的磁力" : dn;
            SearchCore.Result r = new SearchCore.Result(title, norm, "", "本地导入", "哈希已规范化 · 未测元数据或做种状态");
            if (!savedViewActive && !currentQuery.isEmpty() && !results.isEmpty()) saveToLruCache();
            cancel();
            results.clear();
            aliasToPrimaryKey.clear();
            mergeResult(r);
            showLocal("本地导入 · 1 项");
        } catch (Exception e) { toast(e.getMessage()); }
    }

    private void reloadSavedKeys() {
        savedKeys.clear();
        savedTags.clear();
        try {
            JSONArray a = new JSONArray(prefs.getString("saved", "[]"));
            for (int i = 0; i < a.length(); i++) {
                try {
                    JSONObject v = a.optJSONObject(i);
                    if (v == null) continue;
                    String m = v.optString("magnet", "");
                    if (!m.isEmpty()) {
                        String key = SearchCore.identity(SearchCore.normalizeMagnet(m));
                        savedKeys.add(key);
                        String tag = v.optString("favTag", "").trim();
                        if (!tag.isEmpty()) savedTags.put(key, tag);
                    }
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
    }

    private void saveSilent(SearchCore.Result r) {
        if (r == null) return;
        saveBatchSilent(Collections.singletonList(r));
    }

    /** Single-pass O(N) batched favorites save: 1 JSON parse + 1 SharedPreferences write regardless of batch size. */
    private int saveBatchSilent(Collection<SearchCore.Result> items) {
        return saveBatchSilent(items, false);
    }

    private int saveBatchSilent(Collection<SearchCore.Result> items, boolean overwriteEmptyTag) {
        if (items == null || items.isEmpty()) return 0;
        try {
            JSONArray old = new JSONArray(prefs.getString("saved", "[]"));
            LinkedHashMap<String, JSONObject> byKey = new LinkedHashMap<>();
            List<JSONObject> unkeyed = new ArrayList<>();
            for (int i = 0; i < old.length(); i++) {
                try {
                    JSONObject v = old.optJSONObject(i);
                    if (v == null) continue;
                    String m = v.optString("magnet", "");
                    if (m.isEmpty()) unkeyed.add(v);
                    else byKey.put(SearchCore.identity(SearchCore.normalizeMagnet(m)), v);
                } catch (Exception ignored) { }
            }
            int written = 0;
            for (SearchCore.Result r : items) {
                if (r == null) continue;
                String tag = r.favTag == null ? "" : r.favTag.trim();
                SearchCore.Result toStore = r;
                JSONObject existing = byKey.get(r.key);
                if (existing != null) {
                    try {
                        SearchCore.Result prevRes = SearchCore.fromSavedJson(existing);
                        prevRes.merge(r);
                        if (!overwriteEmptyTag && tag.isEmpty() && prevRes.favTag != null && !prevRes.favTag.trim().isEmpty()) {
                            tag = prevRes.favTag.trim();
                            r.favTag = tag;
                        }
                        prevRes.favTag = tag;
                        toStore = prevRes;
                    } catch (Exception ignored) {
                        if (!overwriteEmptyTag && tag.isEmpty()) {
                            String prevTag = existing.optString("favTag", "").trim();
                            if (!prevTag.isEmpty()) {
                                r.favTag = prevTag;
                                tag = prevTag;
                            }
                        }
                    }
                }
                byKey.put(toStore.key, SearchCore.savedJson(toStore));
                savedKeys.add(toStore.key);
                if (!tag.isEmpty()) savedTags.put(toStore.key, tag);
                else savedTags.remove(toStore.key);
                written++;
            }
            JSONArray out = new JSONArray();
            for (JSONObject v : unkeyed) out.put(v);
            for (JSONObject v : byKey.values()) out.put(v);
            prefs.edit().putString("saved", out.toString()).apply();
            return written;
        } catch (Exception ignored) { return 0; }
    }

    private void save(SearchCore.Result r) {
        try {
            saveSilent(r);
            toast("已收藏到本机");
        } catch (Exception e) { toast("收藏失败：" + e.getMessage()); }
    }

    private int unsaveBatch(Collection<String> keysToRemove) {
        if (keysToRemove == null || keysToRemove.isEmpty()) return 0;
        Set<String> targetSet = new HashSet<>(keysToRemove);
        List<SearchCore.Result> targetObjs = new ArrayList<>();
        for (String k : targetSet) {
            SearchCore.Result r = results.get(k);
            if (r != null) targetObjs.add(r);
        }
        int removed = 0;
        try {
            JSONArray old = new JSONArray(prefs.getString("saved", "[]")), out = new JSONArray();
            for (int i = 0; i < old.length(); i++) {
                try {
                    JSONObject v = old.optJSONObject(i);
                    if (v == null) continue;
                    String m = v.optString("magnet", "");
                    if (m.isEmpty()) { out.put(v); continue; }
                    String norm = SearchCore.normalizeMagnet(m);
                    String entryKey = SearchCore.identity(norm);
                    boolean match = targetSet.contains(entryKey);
                    if (!match && !targetObjs.isEmpty()) {
                        SearchCore.Result probe = new SearchCore.Result("p", norm, "", "s", "");
                        for (SearchCore.Result t : targetObjs) {
                            if (SearchCore.sameTorrent(t, probe)) { match = true; break; }
                        }
                    }
                    if (match) {
                        savedKeys.remove(entryKey);
                        savedTags.remove(entryKey);
                        removed++;
                    } else {
                        out.put(v);
                    }
                } catch (Exception ignored) { }
            }
            prefs.edit().putString("saved", out.toString()).apply();
            for (String k : targetSet) {
                savedKeys.remove(k);
                savedTags.remove(k);
                if (savedViewActive) {
                    results.remove(k);
                    aliasToPrimaryKey.values().removeIf(v -> k.equals(v));
                }
            }
            if (savedViewActive && results.isEmpty()) activeFavSearch = null;
        } catch (Exception ignored) { }
        return removed;
    }

    private void unsave(String key) {
        int removed = unsaveBatch(Collections.singletonList(key));
        toast(removed > 0 ? "已从收藏移除" : "已同步收藏状态");
    }

    private void showSaved() {
        if (!savedViewActive && (!currentQuery.isEmpty() || !results.isEmpty())) {
            if (!currentQuery.isEmpty() && !results.isEmpty() && pending == 0) saveToLruCache();
            preSavedSnapshot = captureCurrentSnapshot();
        }
        cancel();
        autoRemaining = 0;
        results.clear();
        aliasToPrimaryKey.clear();
        clearHealth();
        savedViewActive = true;
        activeRawQuery = "";
        activeFavSearch = null;
        lastHeaderSignature = "";
        lastFooterSignature = "";
        savedFilterText = "";
        savedTagFilter = "";
        fileFilter = "";
        resultFilter.reset();
        highlightTypes();
        highlightFilterBtn();
        multiSelectMode = false;
        selectedKeys.clear();
        int skipped = 0;
        try {
            JSONArray a = new JSONArray(prefs.getString("saved", "[]"));
            for (int i = 0; i < a.length(); i++) {
                try {
                    JSONObject obj = a.optJSONObject(i);
                    if (obj != null) mergeResult(SearchCore.fromSavedJson(obj));
                } catch (Exception ignored) { skipped++; }
            }
        } catch (Exception e) { toast("收藏读取失败"); }
        if (skipped > 0) toast("已跳过 " + skipped + " 条损坏的收藏记录");
        reloadSavedKeys();
        loadDeadKeys();
        renderSavedView();
    }

    private void renderSavedView() {
        currentQuery = "";
        if (!forcedOnlySource) {
            onlySourceIds.clear();
            onlySourceId = "";
        }
        pages.reset();
        if (results.isEmpty() && multiSelectMode) {
            multiSelectMode = false;
            selectedKeys.clear();
        }
        renderSync();
        updatePageActions();

        if (activeFavSearch == null || listHeaderBox.getChildCount() == 0) {
            listHeaderBox.removeAllViews();
            LinearLayout headerBox = new LinearLayout(this);
            headerBox.setOrientation(LinearLayout.VERTICAL);
            headerBox.setPadding(0, 0, 0, dp(6));

            LinearLayout savedActions = horizontal();
            savedActions.setPadding(0, dp(2), 0, dp(6));
            equal(savedActions, compactButton("复制磁链", 11, TEAL, rippleBg(TEAL_SOFT, 0, 8), () -> {
                StringBuilder all = new StringBuilder();
                int count = 0;
                boolean truncated = false;
                for (SearchCore.Result r : sortedResults()) {
                    if (r.privateTorrent) continue;
                    String link = effectiveMagnet(r, false);
                    if (all.length() + link.length() + 1 > MAX_CLIPBOARD_CHARS) { truncated = true; break; }
                    if (all.length() > 0) all.append('\n');
                    all.append(link);
                    count++;
                }
                if (all.length() == 0) { toast("没有可导出的公开磁链"); return; }
                if (!copyToClipboard("磁迹收藏导出", all.toString(), "收藏磁链过大，请改用“导出.txt”")) return;
                toast(truncated ? "已复制前 " + count + " 条（完整列表请用“导出.txt”）" : "已复制全部 " + count + " 条公开磁链");
            }), 34, 0);
            equal(savedActions, compactButton("导出.txt", 11, INK, rippleBg(SURFACE, BORDER, 8),
                () -> exportMagnetsToFile("magnetscope-favorites", sortedResults())), 34, 4);
            equal(savedActions, compactButton("备份/导入", 11, INK, rippleBg(SURFACE, BORDER, 8), this::showSavedBackupDialog), 34, 4);
            equal(savedActions, compactButton("清空", 11, WARN, rippleBg(SURFACE, WARN, 8), () ->
                alertDialog().setTitle("清空本机收藏？")
                    .setPositiveButton("清空", (d, w) -> { prefs.edit().remove("saved").apply(); reloadSavedKeys(); showSaved(); })
                    .setNegativeButton("取消", null).show()
            ), 34, 4);
            headerBox.addView(savedActions);

            if (!results.isEmpty()) {
                // Horizontal favorite group tag chips (全部 / 待下 / 影视 / 软件 / 学习 / 自定义 / 未分组)
                LinkedHashSet<String> tagSet = new LinkedHashSet<>();
                for (String t : DEFAULT_FAV_TAGS) tagSet.add(t);
                for (SearchCore.Result r : results.values()) {
                    if (r.favTag != null && !r.favTag.trim().isEmpty()) tagSet.add(r.favTag.trim());
                }
                HorizontalScrollView tagScroll = new HorizontalScrollView(this);
                tagScroll.setHorizontalScrollBarEnabled(false);
                LinearLayout tagRow = horizontal();
                List<String[]> chips = new ArrayList<>();
                chips.add(new String[]{"", "全部分组"});
                for (String t : tagSet) chips.add(new String[]{t, "#" + t});
                chips.add(new String[]{"__NONE__", "未分组"});
                for (int i = 0; i < chips.size(); i++) {
                    final String val = chips.get(i)[0];
                    boolean on = savedTagFilter.equals(val);
                    Button cb = compactButton(chips.get(i)[1], 11, on ? Color.WHITE : TEAL,
                        rippleBg(on ? TEAL : SURFACE, on ? 0 : BORDER, 12), () -> {
                            savedTagFilter = val;
                            activeFavSearch = null;
                            renderSavedView();
                        });
                    cb.setPadding(dp(8), dp(2), dp(8), dp(2));
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, dp(26));
                    if (i > 0) clp.leftMargin = dp(4);
                    tagRow.addView(cb, clp);
                }
                tagScroll.addView(tagRow);
                LinearLayout.LayoutParams tslp = new LinearLayout.LayoutParams(-1, -2);
                tslp.bottomMargin = dp(6);
                headerBox.addView(tagScroll, tslp);

                EditText favSearch = new EditText(this);
                favSearch.setSingleLine();
                favSearch.setTextSize(13);
                favSearch.setTextColor(INK);
                favSearch.setHintTextColor(MUTED);
                favSearch.setBackground(strokeBg(SURFACE, BORDER, 8));
                favSearch.setPadding(dp(10), dp(6), dp(10), dp(6));
                favSearch.setHint("搜索收藏标题、分组、来源或哈希…");
                favSearch.setText(savedFilterText);
                favSearch.setSelection(savedFilterText.length());
                favSearch.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                    @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                        savedFilterText = s == null ? "" : s.toString();
                        List<SearchCore.Result> vis = sortedResults();
                        List<EpisodeGrouper.Group> groups = new ArrayList<>(vis.size());
                        for (SearchCore.Result r : vis) {
                            groups.add(new EpisodeGrouper.Group(r, null, Collections.singletonList(r)));
                        }
                        resultAdapter.setGroups(groups);
                        lastVisibleCount = vis.size();
                        if (multiSelectMode) {
                            Set<String> visKeys = new HashSet<>(vis.size() * 2);
                            for (SearchCore.Result r : vis) visKeys.add(r.key);
                            selectedKeys.retainAll(visKeys);
                            updateBatchBar();
                        }
                        String footerSig = groups.size() >= 8 ? ("top:" + groups.size()) : "";
                        if (!footerSig.equals(lastFooterSignature)) {
                            lastFooterSignature = footerSig;
                            listFooterBox.removeAllViews();
                            if (groups.size() >= 8) {
                                Button topBtn = compactButton("已展示全部 " + groups.size() + " 条 · 返回顶部 ↑", 11, TEAL, rippleBg(SURFACE, BORDER, 10), () -> {
                                    if (resultsList != null) resultsList.smoothScrollToPosition(0);
                                });
                                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, dp(32));
                                tlp.bottomMargin = dp(6);
                                listFooterBox.addView(topBtn, tlp);
                            }
                        }
                        updateSavedEmptyHint(headerBox, vis.isEmpty());
                        summary.setText(savedFilterText.trim().isEmpty() && savedTagFilter.isEmpty() && vis.size() == results.size()
                            ? "本机收藏 · " + results.size() + " 项"
                            : "本机收藏 · " + vis.size() + "/" + results.size() + " 项");
                    }
                    @Override public void afterTextChanged(Editable s) { }
                });
                activeFavSearch = favSearch;
                headerBox.addView(favSearch, new LinearLayout.LayoutParams(-1, dp(36)));
                updateSavedEmptyHint(headerBox, resultAdapter.getCount() == 0);
            } else {
                TextView emptyFav = text("暂无本机收藏，可在任意搜索结果详情中点“收藏”或通过“备份/导入”批量导入。", 12, MUTED);
                emptyFav.setPadding(dp(4), dp(8), dp(4), dp(8));
                headerBox.addView(emptyFav);
            }
            listHeaderBox.addView(headerBox);
        } else if (listHeaderBox.getChildCount() > 0 && listHeaderBox.getChildAt(0) instanceof LinearLayout) {
            updateSavedEmptyHint((LinearLayout) listHeaderBox.getChildAt(0), resultAdapter.getCount() == 0);
        }
        summary.setText(savedFilterText.trim().isEmpty() && savedTagFilter.isEmpty() && lastVisibleCount == results.size()
            ? "本机收藏 · " + results.size() + " 项"
            : "本机收藏 · " + Math.max(0, lastVisibleCount) + "/" + results.size() + " 项");
    }

    private void updateSavedEmptyHint(LinearLayout headerBox, boolean showEmpty) {
        View existing = headerBox.findViewWithTag("saved_empty_hint");
        if (showEmpty && !results.isEmpty()) {
            if (existing == null) {
                TextView none = text("未找到匹配的收藏项", 13, MUTED);
                none.setTag("saved_empty_hint");
                none.setPadding(dp(6), dp(12), dp(6), dp(8));
                headerBox.addView(none);
            }
        } else if (existing != null) {
            headerBox.removeView(existing);
        }
    }

    private void showSavedBackupDialog() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(8), dp(14), dp(4));

        final AlertDialog[] dlgHolder = new AlertDialog[1];
        LinearLayout fileRow = horizontal();
        equal(fileRow, compactButton("导出 .json 文件", 11, Color.WHITE, rippleBg(TEAL, 0, 8), () -> {
            String raw = prefs.getString("saved", "[]");
            if ("[]".equals(raw.trim())) { toast("暂无收藏可备份"); return; }
            SearchSessionCache.shared().setPendingExport(raw);
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(new Date());
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/json");
            i.putExtra(Intent.EXTRA_TITLE, "magnetscope-favorites-" + stamp + ".json");
            try {
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                startActivityForResult(i, REQ_EXPORT_JSON);
            } catch (ActivityNotFoundException e) {
                SearchSessionCache.shared().takePendingExport();
                toast("系统未提供文件保存选择器");
            }
        }), 34, 0);
        equal(fileRow, compactButton("从文件导入", 11, TEAL, rippleBg(TEAL_SOFT, 0, 8), () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            try {
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                startActivityForResult(i, REQ_IMPORT_SAVED);
            } catch (ActivityNotFoundException e) {
                toast("系统未提供文件选择器");
            }
        }), 34, 6);
        body.addView(fileRow);
        gap(body, 8);

        EditText box = new EditText(this);
        box.setMinLines(5);
        box.setGravity(Gravity.TOP);
        box.setTextSize(11);
        box.setHint("或直接粘贴 JSON 备份数组 / 含多条磁链与哈希的文本");
        body.addView(box);

        dlgHolder[0] = alertDialog()
            .setTitle("收藏备份与导入")
            .setMessage("支持保存/读取 .json 持久化文件，或通过剪贴板一键复制与粘贴导入合并。")
            .setView(body)
            .setNeutralButton("复制 JSON 备份", (d, w) -> {
                String raw = prefs.getString("saved", "[]");
                if (copyToClipboard("磁迹收藏 JSON 备份", raw, "收藏 JSON 较大超过剪贴板限制，请点“导出 .json 文件”")) {
                    toast("已复制收藏 JSON 备份");
                }
            })
            .setPositiveButton("导入合并", (d, w) -> importSavedText(box.getText().toString().trim()))
            .setNegativeButton("取消", null)
            .show();
    }

    private void importSavedText(String input) {
        if (input == null) { toast("输入为空"); return; }
        String stripped = input;
        if (!stripped.isEmpty() && stripped.charAt(0) == '\uFEFF') stripped = stripped.substring(1);
        if (stripped.trim().isEmpty()) { toast("输入为空"); return; }
        String trimmed = stripped.trim();
        List<SearchCore.Result> batch = new ArrayList<>();
        int skipped = 0;
        if (trimmed.startsWith("[")) {
            try {
                JSONArray arr = new JSONArray(trimmed);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.optJSONObject(i);
                    if (obj == null) { skipped++; continue; }
                    try {
                        batch.add(SearchCore.fromSavedJson(obj));
                    } catch (Exception ignored) {
                        skipped++;
                    }
                }
            } catch (Exception e) { toast("JSON 格式无效：" + e.getMessage()); return; }
        } else {
            batch.addAll(MagnetToolkit.extractMagnetsFromText(trimmed));
        }
        if (batch.isEmpty()) {
            toast(skipped > 0 ? "未导入有效记录（" + skipped + " 条记录已损坏）" : "未识别到可导入的收藏或磁链");
            return;
        }
        int imported = saveBatchSilent(batch);
        toast("已导入合并 " + imported + " 项收藏" + (skipped > 0 ? "（跳过 " + skipped + " 条损坏项）" : ""));
        showSaved();
    }

    private void sourceSettings(String initialQuery) {
        final List<SearchCore.Source> runnable = new ArrayList<>();
        for (SearchCore.Source s : sources) if (s.isRunnable()) runnable.add(s);
        final boolean[] checked = new boolean[runnable.size()];
        for (int i = 0; i < runnable.size(); i++) checked[i] = enabled(runnable.get(i));

        EditText searchBox = new EditText(this);
        searchBox.setSingleLine();
        searchBox.setTextSize(13);
        searchBox.setHint("搜索来源名称或标识（共 " + runnable.size() + " 个）");
        if (initialQuery != null && !initialQuery.isEmpty()) searchBox.setText(initialQuery);

        final List<Integer> visibleIdx = new ArrayList<>();
        final ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_multiple_choice, new ArrayList<>());
        ListView list = new ListView(this);
        list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        list.setAdapter(adapter);
        list.setOnTouchListener((v, ev) -> {
            ViewParent p = v.getParent();
            if (p != null) {
                int act = ev.getActionMasked();
                p.requestDisallowInterceptTouchEvent(act != MotionEvent.ACTION_UP && act != MotionEvent.ACTION_CANCEL);
            }
            return false;
        });

        Runnable rebuildList = () -> {
            String q = SearchCore.foldedText(searchBox.getText().toString()).trim();
            String qCompact = q.replace(" ", "").replace("-", "");
            visibleIdx.clear();
            adapter.setNotifyOnChange(false);
            adapter.clear();
            for (int i = 0; i < runnable.size(); i++) {
                SearchCore.Source s = runnable.get(i);
                String lblLow = SearchCore.foldedText(s.label());
                String idLow = SearchCore.foldedText(s.id());
                if (!q.isEmpty() && !lblLow.contains(q) && !idLow.contains(q)
                        && (qCompact.isEmpty() || (!lblLow.replace(" ", "").replace("-", "").contains(qCompact)
                            && !idLow.replace(" ", "").replace("-", "").contains(qCompact)))) continue;
                visibleIdx.add(i);
                adapter.add(s.label());
            }
            adapter.notifyDataSetChanged();
            for (int pos = 0; pos < visibleIdx.size(); pos++) {
                list.setItemChecked(pos, checked[visibleIdx.get(pos)]);
            }
        };
        list.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < visibleIdx.size()) {
                checked[visibleIdx.get(pos)] = list.isItemChecked(pos);
            }
        });
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { rebuildList.run(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        rebuildList.run();

        // Scenario preset quick-selector row inside Source Settings
        HorizontalScrollView presetScroll = new HorizontalScrollView(this);
        presetScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout presetRow = horizontal();
        final SourcePresets.Preset[] chosenPreset = {activePreset};
        SourcePresets.Preset[] allPresets = SourcePresets.Preset.values();
        final Button[] pBtns = new Button[allPresets.length];
        Runnable refreshPresetBtns = () -> {
            for (int i = 0; i < allPresets.length; i++) {
                boolean on = chosenPreset[0] == allPresets[i];
                pBtns[i].setTextColor(on ? Color.WHITE : TEAL);
                pBtns[i].setBackground(rippleBg(on ? TEAL : SURFACE, on ? 0 : BORDER, 8));
            }
        };
        for (int i = 0; i < allPresets.length; i++) {
            final SourcePresets.Preset pr = allPresets[i];
            pBtns[i] = compactButton(pr.label, 11, TEAL, null, () -> { chosenPreset[0] = pr; refreshPresetBtns.run(); });
            pBtns[i].setPadding(dp(8), dp(2), dp(8), dp(2));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(26));
            if (i > 0) lp.leftMargin = dp(4);
            presetRow.addView(pBtns[i], lp);
        }
        refreshPresetBtns.run();
        presetScroll.addView(presetRow);

        LinearLayout quickBar = horizontal();
        quickBar.setPadding(0, dp(4), 0, dp(4));
        equal(quickBar, compactButton("全选", 11, TEAL, rippleBg(TEAL_SOFT, 0, 6), () -> {
            for (int idx : visibleIdx) checked[idx] = true;
            rebuildList.run();
        }), 28, 0);
        equal(quickBar, compactButton("全不选", 11, MUTED, rippleBg(BG, BORDER, 6), () -> {
            for (int idx : visibleIdx) checked[idx] = false;
            rebuildList.run();
        }), 28, 4);
        equal(quickBar, compactButton("恢复默认", 11, TEAL, rippleBg(SURFACE, BORDER, 6), () -> {
            for (int i = 0; i < runnable.size(); i++) checked[i] = runnable.get(i).enabledByDefault();
            chosenPreset[0] = SourcePresets.Preset.ALL;
            refreshPresetBtns.run();
            rebuildList.run();
        }), 28, 4);
        equal(quickBar, compactButton("清冷却", 11, WARN, rippleBg(SURFACE, WARN, 6), () -> {
            SourceHealth.clear();
            SharedPreferences.Editor ed = prefs.edit();
            for (String k : new ArrayList<>(prefs.getAll().keySet())) {
                if (k.startsWith("fail.") || k.startsWith("cool.")) ed.remove(k);
            }
            ed.apply();
            toast("已重置全部来源冷却状态");
        }), 28, 4);

        final boolean[] verify = {prefs.getBoolean("browserVerification", true)};
        final boolean[] autoTracker = {prefs.getBoolean("autoEnrichTrackers", false)};
        final boolean[] hideSpamDefault = {prefs.getBoolean("defaultHideSpam", false)};
        final boolean[] directPin = {prefs.getBoolean("directFirstSort", true)};
        final String[] dlPkgs = {"com.delphicoder.flud", "", "org.proninyaroslav.libretorrent", "com.xunlei.downloadprovider"};
        final String[] dlLabels = {"下载器：Flud", "下载器：每次询问", "下载器：LibreTorrent", "下载器：迅雷"};
        String curPkg = preferredDownloaderPkg();
        int curDlIdx = 0;
        for (int i = 0; i < dlPkgs.length; i++) if (dlPkgs[i].equals(curPkg)) { curDlIdx = i; break; }
        final int[] dlIdx = {curDlIdx};

        LinearLayout prefRow1 = horizontal();
        Button dlBtn = button(dlLabels[dlIdx[0]], () -> { });
        dlBtn.setOnClickListener(v -> {
            dlIdx[0] = (dlIdx[0] + 1) % dlPkgs.length;
            dlBtn.setText(dlLabels[dlIdx[0]]);
        });
        Button trBtn = button(autoTracker[0] ? "补全Tracker：开" : "补全Tracker：关", () -> { });
        trBtn.setOnClickListener(v -> {
            autoTracker[0] = !autoTracker[0];
            trBtn.setText(autoTracker[0] ? "补全Tracker：开" : "补全Tracker：关");
        });
        equal(prefRow1, dlBtn, 34, 0);
        equal(prefRow1, trBtn, 34, 4);

        LinearLayout prefRow2 = horizontal();
        Button spamBtn = button(hideSpamDefault[0] ? "广告过滤：开" : "广告过滤：关", () -> { });
        spamBtn.setOnClickListener(v -> {
            hideSpamDefault[0] = !hideSpamDefault[0];
            spamBtn.setText(hideSpamDefault[0] ? "广告过滤：开" : "广告过滤：关");
        });
        Button verifyButton = button(verify[0] ? "浏览器验证：开" : "浏览器验证：关", () -> { });
        verifyButton.setOnClickListener(v -> {
            verify[0] = !verify[0];
            verifyButton.setText(verify[0] ? "浏览器验证：开" : "浏览器验证：关");
        });
        equal(prefRow2, spamBtn, 34, 0);
        equal(prefRow2, verifyButton, 34, 4);

        LinearLayout prefRow3 = horizontal();
        Button directPinBtn = button(directPin[0] ? "直链置顶：开" : "直链置顶：关", () -> { });
        directPinBtn.setOnClickListener(v -> {
            directPin[0] = !directPin[0];
            directPinBtn.setText(directPin[0] ? "直链置顶：开" : "直链置顶：关");
        });
        equal(prefRow3, directPinBtn, 34, 0);
        equal(prefRow3, button("公共 Tracker", this::editCustomTrackersDialog), 34, 4);

        LinearLayout prefRow4 = horizontal();
        String blkCap = globalBlockTerms.isEmpty() ? "屏蔽词库" : "屏蔽词(" + globalBlockTerms.size() + ")";
        equal(prefRow4, button(blkCap, this::editBlocklistDialog), 34, 0);
        String deadCap = deadKeys.isEmpty() ? "清死种" : "清死种(" + deadKeys.size() + ")";
        Button clearDeadBtn = compactButton(deadCap, 11, deadKeys.isEmpty() ? MUTED : WARN,
            rippleBg(SURFACE, deadKeys.isEmpty() ? BORDER : WARN, 8), () -> { });
        clearDeadBtn.setOnClickListener(v -> {
            if (deadKeys.isEmpty()) { toast("当前没有已标记的死种"); return; }
            int n = deadKeys.size();
            deadKeys.clear();
            prefs.edit().remove("deadMagnets").apply();
            clearDeadBtn.setText("清死种");
            clearDeadBtn.setTextColor(MUTED);
            clearDeadBtn.setBackground(rippleBg(SURFACE, BORDER, 8));
            if (savedViewActive) resultAdapter.notifyDataSetChanged();
            else if (!results.isEmpty()) render();
            toast("已清空 " + n + " 条死种标记");
        });
        equal(prefRow4, clearDeadBtn, 34, 4);
        equal(prefRow4, compactButton("本机测速", 11, Color.WHITE, rippleBg(TEAL, 0, 8), () ->
            probeFastSourcesDialog(() -> {
                chosenPreset[0] = SourcePresets.Preset.VERIFIED_FAST;
                refreshPresetBtns.run();
            })), 34, 4);

        // 0.1.941: autopagination depth is now user-facing. Default 4 keeps an interactive
        // search around 3-4 minutes; offline/acceptance runs raise it (measured: 4 rounds
        // ~3,000 magnets, 16 rounds ~5,000-5,400). Cycles 1..40 in the button itself so the
        // dialog needs no extra input widget.
        LinearLayout prefRow5 = horizontal();
        final int[] pageLimit = {autoPageLimit()};
        Button pageLimitBtn = button("翻页深度：" + pageLimit[0], () -> { });
        pageLimitBtn.setOnClickListener(v -> {
            pageLimit[0] = pageLimit[0] >= AUTO_LIMIT_MAX ? 1 : pageLimit[0] + 1;
            pageLimitBtn.setText("翻页深度：" + pageLimit[0]);
        });
        equal(prefRow5, pageLimitBtn, 34, 0);
        equal(prefRow5, compactButton("设为 16（离线全量）", 11, Color.WHITE, rippleBg(TEAL, 0, 8), () -> {
            pageLimit[0] = 16;
            pageLimitBtn.setText("翻页深度：16");
        }), 34, 4);

        EditText bridgeField = new EditText(this);
        bridgeField.setTextSize(12);
        bridgeField.setSingleLine();
        bridgeField.setHint("求解桥地址，例如 http://10.0.2.2:8191");
        bridgeField.setText(prefs.getString("solverBridge", ""));
        EditText relayField = new EditText(this);
        relayField.setTextSize(12);
        relayField.setSingleLine();
        relayField.setHint("正文代理地址，例如 http://10.0.2.2:8192/?url=");
        relayField.setText(prefs.getString("bodyRelay", ""));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(6), dp(12), dp(4));
        box.addView(presetScroll);
        gap(box, 4);
        box.addView(searchBox, new LinearLayout.LayoutParams(-1, dp(38)));
        box.addView(quickBar);
        box.addView(list, new LinearLayout.LayoutParams(-1, dp(148)));
        gap(box, 6);
        box.addView(prefRow1);
        gap(box, 4);
        box.addView(prefRow2);
        gap(box, 4);
        box.addView(prefRow3);
        gap(box, 4);
        box.addView(prefRow4);
        gap(box, 4);
        box.addView(prefRow5);
        box.addView(bridgeField, new LinearLayout.LayoutParams(-1, dp(36)));
        box.addView(relayField, new LinearLayout.LayoutParams(-1, dp(36)));

        ScrollView settingsScroll = new ScrollView(this);
        settingsScroll.addView(box);
        AlertDialog settingsDlg = alertDialog().setTitle("搜索源与实用偏好").setView(settingsScroll)
            .setPositiveButton("保存", null)
            .setNeutralButton("自定义源", (d, w) -> customSources())
            .setNegativeButton("取消", null)
            .create();
        settingsDlg.setOnShowListener(d -> settingsDlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String bridgeInput = bridgeField.getText().toString().trim();
            String relayInput = relayField.getText().toString().trim();
            if (!bridgeInput.isEmpty()) {
                try {
                    bridgeInput = SolverBridge.normalize(bridgeInput);
                } catch (IOException badBridge) {
                    bridgeField.setError("格式示例：http://127.0.0.1:8191 或 http://10.0.2.2:8194");
                    toast("求解桥格式无效：" + badBridge.getMessage());
                    return;
                }
            }
            if (!relayInput.isEmpty() && !isAllowedBodyRelay(relayInput)) {
                relayField.setError("仅允许本机回环代理或公开 HTTPS 代理（禁止内网地址）");
                toast("正文代理仅允许本机回环地址或公开 HTTPS 地址");
                return;
            }
            SharedPreferences.Editor edit = prefs.edit();
            boolean allSelected = true;
            int enabledCount = 0;
            for (int i = 0; i < runnable.size(); i++) {
                edit.putBoolean("source." + runnable.get(i).id(), checked[i]);
                if (checked[i]) enabledCount++;
                else allSelected = false;
            }
            edit.putBoolean("allSourcesOn", allSelected);
            edit.putString("sourcePreset", chosenPreset[0].id);
            edit.putString("downloaderPkg", dlPkgs[dlIdx[0]]);
            edit.putBoolean("autoEnrichTrackers", autoTracker[0]);
            edit.putBoolean("defaultHideSpam", hideSpamDefault[0]);
            edit.putBoolean("directFirstSort", directPin[0]);
            edit.putBoolean("browserVerification", verify[0]);
            edit.putInt("autoPageLimit", Math.max(1, Math.min(AUTO_LIMIT_MAX, pageLimit[0])));
            edit.putString("solverBridge", bridgeInput);
            edit.putString("bodyRelay", relayInput);
            edit.apply();
            SolverBridge.resetBridgeCircuit();
            activePreset = chosenPreset[0];
            directFirstSort = directPin[0];
            resultFilter.hideSpam = hideSpamDefault[0];
            SearchSessionCache.shared().clear();
            if (pending > 0) cancel();
            loadSources();
            highlightPresets();
            highlightFilterBtn();
            if (!results.isEmpty() && !savedViewActive) render();
            else if (currentQuery.isEmpty() && !savedViewActive) updateReadySummary();
            toast("已保存（" + activePreset.label + " · 启用 " + enabledCount + "/" + runnable.size() + "）");
            settingsDlg.dismiss();
        }));
        settingsDlg.show();
    }

    private void editBlocklistDialog() {
        EditText ed = new EditText(this);
        ed.setMinLines(5);
        ed.setGravity(Gravity.TOP);
        ed.setTextSize(12);
        ed.setHint("每行或用逗号分隔一个屏蔽词（例如：cam, 宣传片, 加微信），匹配标题或文件名时自动隐藏");
        ed.setText(prefs.getString("globalBlocklist", ""));
        alertDialog()
            .setTitle("全局屏蔽词库（持久黑名单）")
            .setMessage("所有搜索结果会自动在本地过滤命中以下关键词的条目，留空则不屏蔽。")
            .setView(ed)
            .setPositiveButton("保存", (d, w) -> {
                List<String> terms = MagnetToolkit.parseBlocklist(ed.getText().toString());
                prefs.edit().putString("globalBlocklist", SearchCore.join("\n", terms)).apply();
                reloadGlobalBlocklist();
                if (!savedViewActive && !results.isEmpty()) render();
                toast(terms.isEmpty() ? "已清空全局屏蔽词库" : "已保存 " + terms.size() + " 条屏蔽词");
            })
            .setNeutralButton("清空", (d, w) -> {
                prefs.edit().remove("globalBlocklist").apply();
                reloadGlobalBlocklist();
                if (!savedViewActive && !results.isEmpty()) render();
                toast("已清空全局屏蔽词库");
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void editCustomTrackersDialog() {
        EditText ed = new EditText(this);
        ed.setMinLines(6);
        ed.setGravity(Gravity.TOP);
        ed.setTextSize(11);
        ed.setTypeface(Typeface.MONOSPACE);
        ed.setHint("每行一个 Tracker 地址（udp://、http://、https://、wss://），留空则仅用内置 10 个公共节点");
        ed.setText(prefs.getString("customTrackers", ""));
        alertDialog()
            .setTitle("自定义公共 Tracker 列表")
            .setMessage("自定义节点会优先追加到“增强磁链”与自动补全中，内置 10 个精选公共 Tracker 仍会保留兜底。")
            .setView(ed)
            .setPositiveButton("保存", (d, w) -> {
                String raw = ed.getText().toString().trim();
                List<String> valid = MagnetToolkit.parseCustomTrackers(raw);
                prefs.edit().putString("customTrackers", SearchCore.join("\n", valid)).apply();
                toast(valid.isEmpty() ? "已清空自定义节点（使用默认 10 个）" : "已保存 " + valid.size() + " 个自定义 Tracker");
            })
            .setNeutralButton("重置默认", (d, w) -> {
                prefs.edit().remove("customTrackers").apply();
                toast("已恢复默认公共 Tracker");
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void customSources() {
        EditText edit = new EditText(this);
        edit.setTextSize(13);
        edit.setMinLines(6);
        edit.setGravity(Gravity.TOP);
        edit.setText(prefs.getString("custom", "[]"));
        AlertDialog dialog = alertDialog()
            .setTitle("HTML 磁链搜索源 JSON")
            .setMessage("直接读取页面里的磁力链接。使用 {q}、{page} 占位；每次只请求启用的源。最多 8 个。\n例：[{\"name\":\"我的来源\",\"url\":\"https://example.org/search?q={q}&page={page}\"}]")
            .setView(edit)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                JSONArray a = new JSONArray(edit.getText().toString());
                if (a.length() > 8) throw new Exception("最多 8 个自定义源");
                for (int i = 0; i < a.length(); i++) {
                    JSONObject s = a.getJSONObject(i);
                    new SearchCore.MagnetPage("x", s.getString("name"), s.getString("url"));
                }
                prefs.edit().putString("custom", a.toString()).apply();
                SearchSessionCache.shared().clear();
                loadSources();
                dialog.dismiss();
            } catch (Exception e) { edit.setError(e.getMessage()); }
        }));
        dialog.show();
    }

    private void probeFastSourcesDialog(Runnable onSwitchedFast) {
        List<SearchCore.Source> candidates = SourcePresets.probeCandidates(sources, 30);
        if (candidates.isEmpty()) { toast("没有可测速的搜索源"); return; }
        final java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicInteger completed = new java.util.concurrent.atomic.AtomicInteger(0);
        final List<String> fastIds = Collections.synchronizedList(new ArrayList<>());
        final List<String> fastSummary = Collections.synchronizedList(new ArrayList<>());
        final List<Future<?>> probeTasks = new ArrayList<>();
        final List<Runnable> probeWatchdogs = new ArrayList<>();

        TextView statusView = text("正在并行测试 " + candidates.size() + " 个核心搜索源在当前网络的连通性…", 13, INK);
        statusView.setPadding(dp(16), dp(12), dp(16), dp(8));
        TextView detailView = text("提示：单源超时 5 秒，完成后将自动更新「本机畅通」极速池。", 11, MUTED);
        detailView.setPadding(dp(16), 0, dp(16), dp(12));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.addView(statusView);
        body.addView(detailView);

        final int probeGroup = 1_000_000 + (++probeGeneration);
        final Runnable[] stopHolder = new Runnable[1];
        stopHolder[0] = () -> {
            if (!cancelled.compareAndSet(false, true)) return;
            activeProbeCleanups.remove(stopHolder[0]);
            for (Runnable wd : probeWatchdogs) batchHandler.removeCallbacks(wd);
            for (Future<?> f : probeTasks) f.cancel(true);
            try {
                detailExecutor.execute(() -> SearchCore.cancelGroup(probeGroup));
            } catch (RejectedExecutionException ignored) { }
        };
        activeProbeCleanups.add(stopHolder[0]);
        Runnable stopProbe = stopHolder[0];

        AlertDialog dialog = alertDialog()
            .setTitle("本机网络测速优选")
            .setView(body)
            .setPositiveButton("切换到「本机畅通」", (d, w) -> {
                selectPreset(SourcePresets.Preset.VERIFIED_FAST);
                if (onSwitchedFast != null) onSwitchedFast.run();
            })
            .setNegativeButton("关闭", (d, w) -> stopProbe.run())
            .create();
        dialog.setOnDismissListener(d -> stopProbe.run());
        dialog.show();
        Button posBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (posBtn != null) posBtn.setEnabled(false);

        final int total = candidates.size();
        final long batchT0 = System.currentTimeMillis();
        final long hardCapMs = 14000L;
        for (SearchCore.Source s : candidates) {
            final String probeTaskTag = "probe:" + probeGroup + ":" + s.id();
            final java.util.concurrent.atomic.AtomicBoolean settled = new java.util.concurrent.atomic.AtomicBoolean(false);
            final java.util.concurrent.atomic.AtomicLong probeStart = new java.util.concurrent.atomic.AtomicLong(0L);
            final java.util.concurrent.atomic.AtomicInteger liveHits = new java.util.concurrent.atomic.AtomicInteger(0);
            final java.util.function.BiConsumer<Boolean, Integer> finishProbe = (okHit, hitCount) -> {
                if (!settled.compareAndSet(false, true)) return;
                long beganVal = probeStart.get();
                final long took = beganVal > 0L ? Math.max(1L, System.currentTimeMillis() - beganVal) : 5000L;
                final boolean fastHit = Boolean.TRUE.equals(okHit) && took <= 6000L;
                if (fastHit) {
                    fastIds.add(s.id().toLowerCase(Locale.ROOT));
                    fastSummary.add(s.label() + " (" + String.format(Locale.ROOT, "%.1fs", took / 1000.0) + ", " + hitCount + "条)");
                }
                int doneCount = completed.incrementAndGet();
                runOnUiThread(() -> {
                    if (cancelled.get() || isFinishing() || isDestroyed()) return;
                    if (fastHit) {
                        sourceLatency.put(s.id(), took);
                        dirtyLatencies.put(s.id(), took);
                    }
                    int okCnt = fastIds.size();
                    if (doneCount < total) {
                        statusView.setText("已测 " + doneCount + "/" + total + " · 畅通高速源 " + okCnt + " 个");
                    } else {
                        statusView.setText("测速完成！发现 " + okCnt + "/" + total + " 个本机高速畅通源");
                        if (!fastIds.isEmpty()) {
                            verifiedFastIds.clear();
                            verifiedFastIds.addAll(fastIds);
                            dirtyVerifiedFast = true;
                            flushDirtyPrefs();
                            SearchSessionCache.shared().clear();
                            if (currentQuery.isEmpty() && !savedViewActive) welcome();
                            if (posBtn != null) posBtn.setEnabled(true);
                        } else {
                            flushDirtyPrefs();
                        }
                    }
                    synchronized (fastSummary) {
                        if (!fastSummary.isEmpty()) {
                            int cap = Math.min(8, fastSummary.size());
                            detailView.setText("已响应：" + SearchCore.join("、", fastSummary.subList(0, cap))
                                + (fastSummary.size() > cap ? " 等 " + fastSummary.size() + " 源" : ""));
                        }
                    }
                });
            };
            Future<?> f = probeExecutor.submit(() -> {
                if (cancelled.get() || settled.get()) return;
                probeStart.set(System.currentTimeMillis());
                boolean ok = false;
                int hits = 0;
                SearchCore.setRequestScope(probeGroup, probeTaskTag);
                try {
                    List<SearchCore.Result> res = new ArrayList<>();
                    s.search("ubuntu", 1, res, r -> {
                        if (r != null) liveHits.incrementAndGet();
                    });
                    hits = Math.max(res.size(), liveHits.get());
                    ok = hits > 0;
                } catch (ArchiveSource.PartialResults partial) {
                    hits = Math.max(partial.results.size(), liveHits.get());
                    ok = hits > 0;
                } catch (Exception | LinkageError ignored) {
                    hits = liveHits.get();
                    ok = hits > 0;
                } finally {
                    SearchCore.setRequestScope(0, null);
                    SearchCore.clearTask(probeTaskTag);
                }
                finishProbe.accept(ok, hits);
            });
            probeTasks.add(f);
            Runnable wd = new Runnable() {
                @Override public void run() {
                    if (settled.get() || cancelled.get()) return;
                    long now = System.currentTimeMillis();
                    long began = probeStart.get();
                    if (now - batchT0 >= hardCapMs) {
                        f.cancel(true);
                        detailExecutor.submit(() -> SearchCore.cancelTask(probeTaskTag));
                        int got = liveHits.get();
                        finishProbe.accept(got > 0, got);
                        return;
                    }
                    if (began == 0L) {
                        batchHandler.postDelayed(this, 500L);
                        return;
                    }
                    long rem = 5000L - (now - began);
                    if (rem > 0) {
                        batchHandler.postDelayed(this, Math.min(rem, hardCapMs - (now - batchT0)));
                        return;
                    }
                    f.cancel(true);
                    detailExecutor.submit(() -> SearchCore.cancelTask(probeTaskTag));
                    int got = liveHits.get();
                    finishProbe.accept(got > 0, got);
                }
            };
            probeWatchdogs.add(wd);
            batchHandler.postDelayed(wd, 500L);
        }
    }

    private OutputStream openTruncatedOutputStream(Uri uri) throws IOException {
        try {
            OutputStream out = getContentResolver().openOutputStream(uri, "wt");
            if (out != null) return out;
        } catch (IOException | IllegalArgumentException | UnsupportedOperationException ignored) {
        }
        return getContentResolver().openOutputStream(uri);
    }

    private void pickTorrent() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("*/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try { startActivityForResult(i, REQ_IMPORT_TORRENT); }
        catch (ActivityNotFoundException e) { toast("系统未提供文件选择器"); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) {
            if (request == REQ_EXPORT_TXT || request == REQ_EXPORT_JSON) {
                SearchSessionCache.shared().takePendingExport();
            }
            return;
        }
        Uri uri = data.getData();
        if (uri == null) {
            if (request == REQ_EXPORT_TXT || request == REQ_EXPORT_JSON) {
                SearchSessionCache.shared().takePendingExport();
            }
            toast("未选择文件");
            return;
        }
        if (!"content".equalsIgnoreCase(uri.getScheme())) {
            if (request == REQ_EXPORT_TXT || request == REQ_EXPORT_JSON) {
                SearchSessionCache.shared().takePendingExport();
            }
            toast("仅支持通过系统文档选择器授权的 content:// 文件");
            return;
        }
        if (request == REQ_EXPORT_TXT || request == REQ_EXPORT_JSON) {
            final boolean isJson = request == REQ_EXPORT_JSON;
            String pendingBody = SearchSessionCache.shared().takePendingExport();
            if ((pendingBody == null || pendingBody.isEmpty()) && isJson) {
                String fallbackSaved = prefs.getString("saved", "[]");
                if (!"[]".equals(fallbackSaved.trim())) pendingBody = fallbackSaved;
            }
            if (pendingBody == null || pendingBody.isEmpty()) return;
            final String content = pendingBody;
            detailExecutor.submit(() -> {
                try (OutputStream out = openTruncatedOutputStream(uri)) {
                    if (out == null) throw new IOException("无法打开目标文件");
                    out.write(content.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) toast(isJson ? "已成功导出收藏 JSON 备份文件" : "已成功导出磁链清单 (.txt)"); });
                } catch (Exception e) {
                    runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) toast("导出失败：" + e.getMessage()); });
                }
            });
            return;
        }
        if (request == REQ_IMPORT_SAVED) {
            detailExecutor.submit(() -> {
                try (InputStream in = getContentResolver().openInputStream(uri); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    if (in == null) throw new IOException("文件不可读");
                    byte[] buf = new byte[8192]; int n;
                    while ((n = in.read(buf)) >= 0) {
                        if (out.size() + n > SearchCore.MAX_BYTES) throw new IOException("备份文件超过 4 MiB");
                        out.write(buf, 0, n);
                    }
                    final String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
                    runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) importSavedText(text); });
                } catch (Exception e) {
                    runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) toast("读取备份文件失败：" + e.getMessage()); });
                }
            });
            return;
        }
        if (request != REQ_IMPORT_TORRENT) return;
        if ("content".equalsIgnoreCase(uri.getScheme())) {
            try {
                int flags = data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION;
                if (flags != 0) getContentResolver().takePersistableUriPermission(uri, flags);
            } catch (SecurityException e) { toast("文件提供者仅允许本次访问，之后可重新导入"); }
        }
        importTorrentUri(uri);
    }

    private void importTorrentUri(Uri uri) {
        if (uri == null || !"content".equalsIgnoreCase(uri.getScheme())) return;
        if (!savedViewActive && !currentQuery.isEmpty() && !results.isEmpty()) saveToLruCache();
        cancel();
        autoRemaining = 0;
        int run = generation;
        summary.setText("正在读取种子元数据…");
        detailExecutor.submit(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                if (in == null) throw new IOException("文件不可读");
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) >= 0) {
                    if (out.size() + n > SearchCore.MAX_BYTES) throw new IOException("种子文件超过 4 MiB");
                    out.write(buf, 0, n);
                }
                SearchCore.Result r = SearchCore.torrent(out.toByteArray(), "本地 .torrent");
                if ("content".equals(uri.getScheme())) r.torrentUri = uri.toString();
                runOnUiThread(() -> {
                    if (run != generation || isFinishing() || isDestroyed()) return;
                    results.clear();
                    aliasToPrimaryKey.clear();
                    mergeResult(r);
                    showLocal("本地种子 · 1 项");
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (run == generation && !isFinishing() && !isDestroyed()) {
                        summary.setText("导入失败");
                        toast(e.getMessage());
                    }
                });
            }
        });
    }

    private void help() {
        alertDialog().setTitle("关于磁迹 " + appVersion())
            .setMessage("纯 Java 轻量 Android 磁力聚合搜索工具。无登录、无广告、无遥测，历史、收藏与屏蔽词仅保存在本机。\n\n"
                + "• 快捷语法与定向单源：支持 `@源ID` / `site:源ID`（输入 `@` 自动联想所有可执行来源）、`-排除词`、`min:1GB`、`max:500MB`，如 `@archive ubuntu -beta min:1GB`。\n"
                + "• 同名多磁链归档验活：完全同名的不同哈希磁链自动归档为一张卡片（零误删），点进“详情”可在顶部横向切换不同磁链，试错后点“标死种”自动置灰降权并切至下一条备选磁链。\n"
                + "• 场景预设与本机测速：首页或“搜索源”可一键切换 极速精选 / 本机畅通 / 影视剧集 / 动漫番剧 / 中文磁力 / 软件镜像 / 书籍音频，并支持一键本机测速优选。\n"
                + "• 剧集折叠、长按快捷与逐层返回：支持同集多版本折叠、长按卡片快捷操作（复制/二维码/收藏分组/净化片名续搜/拉黑屏蔽词）以及按返回键逐层退回首页并缓存当前结果。\n"
                + "• 详情文件筛查与收藏备份：大合集详情支持文件分类汇总、清单内搜索与点击复制单文件名；支持离线磁链二维码、收藏分组及 `.json` / `.txt` 文件备份导入。\n\n"
                + "提示：本应用仅负责磁力搜索与元数据预览，不内置下载内核，点击下载交给外部独立客户端。")
            .setPositiveButton("知道了", null).show();
    }

    @Override public void onBackPressed() {
        if (sourceSuggestScroll != null && sourceSuggestScroll.getVisibility() == View.VISIBLE) {
            sourceSuggestScroll.setVisibility(View.GONE);
            return;
        }
        if (multiSelectMode) {
            toggleMultiSelect();
            return;
        }
        if (healthScroll != null && healthScroll.getVisibility() == View.VISIBLE) {
            healthScroll.setVisibility(View.GONE);
            updateHealthToggle();
            return;
        }
        if (savedViewActive && preSavedSnapshot != null) {
            SearchSessionCache.Snapshot backSnap = preSavedSnapshot;
            preSavedSnapshot = null;
            cancel();
            restoreFromSnapshot(backSnap, true);
            return;
        }
        if (savedViewActive || !currentQuery.isEmpty() || !results.isEmpty()) {
            if (!savedViewActive && !currentQuery.isEmpty() && !results.isEmpty()) saveToLruCache();
            cancel();
            autoRemaining = 0;
            savedViewActive = false;
            preSavedSnapshot = null;
            activeFavSearch = null;
            currentQuery = "";
            activeRawQuery = "";
            if (!forcedOnlySource) {
                onlySourceIds.clear();
                onlySourceId = "";
            }
            fileFilter = "";
            keywordScope = SearchCore.KEYWORD_SCOPE_BOTH;
            results.clear();
            aliasToPrimaryKey.clear();
            clearHealth();
            pages.reset();
            multiSelectBtn.setVisibility(View.GONE);
            resultFilter.reset();
            resultFilter.hideSpam = prefs.getBoolean("defaultHideSpam", false);
            highlightTypes();
            highlightKeywordScope();
            highlightFilterBtn();
            updatePageActions();
            updateReadySummary();
            welcome();
            return;
        }
        super.onBackPressed();
    }

    private void toast(String value) { Toast.makeText(this, value == null ? "操作失败" : value, Toast.LENGTH_SHORT).show(); }

    private void showLocal(String status) {
        autoRemaining = 0;
        savedViewActive = false;
        activeFavSearch = null;
        multiSelectMode = false;
        selectedKeys.clear();
        fileFilter = "";
        keywordScope = SearchCore.KEYWORD_SCOPE_BOTH;
        resultFilter.reset();
        resultFilter.hideSpam = prefs.getBoolean("defaultHideSpam", false);
        highlightTypes();
        highlightKeywordScope();
        highlightFilterBtn();
        currentQuery = "";
        activeRawQuery = "";
        if (!forcedOnlySource) {
            onlySourceIds.clear();
            onlySourceId = "";
        }
        pages.reset();
        clearHealth();
        renderSync();
        updatePageActions();
        summary.setText(status);
    }

    @Override public void onSaveInstanceState(Bundle out) {
        out.putString("query", query.getText().toString());
        out.putInt("keywordScope", keywordScope);
        if (savedViewActive || !results.isEmpty()) {
            SearchSessionCache.shared().putActive(captureCurrentSnapshot());
        }
        super.onSaveInstanceState(out);
    }

    @Override protected void onPause() {
        flushDirtyPrefs();
        super.onPause();
    }

    @Override protected void onDestroy() {
        flushDirtyPrefs();
        for (Runnable stop : new ArrayList<>(activeProbeCleanups)) {
            try { stop.run(); } catch (Exception ignored) { }
        }
        activeProbeCleanups.clear();
        cancel();
        dismissTrackedDialogs();
        batchHandler.removeCallbacksAndMessages(null);
        renderHandler.removeCallbacksAndMessages(null);
        renderPrepExecutor.shutdownNow();
        probeExecutor.shutdownNow();
        executor.shutdownNow();
        detailExecutor.shutdownNow();
        if (watchdogThread != null) watchdogThread.quitSafely();
        super.onDestroy();
    }
}

