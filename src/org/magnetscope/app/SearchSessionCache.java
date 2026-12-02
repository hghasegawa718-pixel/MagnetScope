package org.magnetscope.app;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Bounded process-lifetime LRU cache for completed or active magnet search sessions.
 * Enables 0ms instant restoration across Light/Dark theme toggles, rotation, and repeat history taps.
 */
public final class SearchSessionCache {
    public static final int DEFAULT_MAX_ENTRIES = 6;
    public static final long DEFAULT_TTL_MS = 10L * 60L * 1000L;

    public static final class Snapshot {
        public final String cacheKey;
        public final String rawQuery;
        public final String upstreamQuery;
        public final String presetId;
        public final String onlySourceId;
        public final boolean savedViewActive;
        public final String savedFilterText;
        public final String savedTagFilter;
        public final long savedAtMs;
        public final int page;
        public final String fileFilter;
        public final int keywordScope;
        public final int sortMode;
        public final boolean groupEpisodes;
        public final int scrollIndex;
        public final int scrollTop;
        public final LinkedHashMap<String, SearchCore.Result> results;
        public final Map<String, String> aliasToPrimaryKey;
        public final Map<String, Set<String>> sourceSeenKeys;
        public final Map<String, Integer> sourceHitCounts;
        public final SearchPages.Snapshot pagesSnapshot;
        public final MagnetToolkit.ResultFilter filterCopy;

        public Snapshot(
            String cacheKey,
            String rawQuery,
            String upstreamQuery,
            String presetId,
            String onlySourceId,
            boolean savedViewActive,
            String savedFilterText,
            long savedAtMs,
            int page,
            String fileFilter,
            int keywordScope,
            int sortMode,
            boolean groupEpisodes,
            int scrollIndex,
            int scrollTop,
            Map<String, SearchCore.Result> results,
            Map<String, String> aliasToPrimaryKey,
            Map<String, Set<String>> sourceSeenKeys,
            Map<String, Integer> sourceHitCounts,
            SearchPages.Snapshot pagesSnapshot,
            MagnetToolkit.ResultFilter filterSource
        ) {
            this(cacheKey, rawQuery, upstreamQuery, presetId, onlySourceId, savedViewActive, savedFilterText, "",
                savedAtMs, page, fileFilter, keywordScope, sortMode, groupEpisodes, scrollIndex, scrollTop,
                results, aliasToPrimaryKey, sourceSeenKeys, sourceHitCounts, pagesSnapshot, filterSource);
        }

        public Snapshot(
            String cacheKey,
            String rawQuery,
            String upstreamQuery,
            String presetId,
            String onlySourceId,
            boolean savedViewActive,
            String savedFilterText,
            String savedTagFilter,
            long savedAtMs,
            int page,
            String fileFilter,
            int keywordScope,
            int sortMode,
            boolean groupEpisodes,
            int scrollIndex,
            int scrollTop,
            Map<String, SearchCore.Result> results,
            Map<String, String> aliasToPrimaryKey,
            Map<String, Set<String>> sourceSeenKeys,
            Map<String, Integer> sourceHitCounts,
            SearchPages.Snapshot pagesSnapshot,
            MagnetToolkit.ResultFilter filterSource
        ) {
            this.cacheKey = cacheKey == null ? "" : cacheKey;
            this.rawQuery = rawQuery == null ? "" : rawQuery;
            this.upstreamQuery = upstreamQuery == null ? "" : upstreamQuery;
            this.presetId = presetId == null ? "all" : presetId;
            this.onlySourceId = onlySourceId == null ? "" : onlySourceId;
            this.savedViewActive = savedViewActive;
            this.savedFilterText = savedFilterText == null ? "" : savedFilterText;
            this.savedTagFilter = savedTagFilter == null ? "" : savedTagFilter;
            this.savedAtMs = savedAtMs;
            this.page = Math.max(1, page);
            this.fileFilter = fileFilter == null ? "" : fileFilter;
            this.keywordScope = keywordScope;
            this.sortMode = sortMode;
            this.groupEpisodes = groupEpisodes;
            this.scrollIndex = Math.max(0, scrollIndex);
            this.scrollTop = scrollTop;
            this.results = copyResultMap(results);
            this.aliasToPrimaryKey = aliasToPrimaryKey == null ? new HashMap<>() : new HashMap<>(aliasToPrimaryKey);
            this.sourceSeenKeys = new HashMap<>();
            if (sourceSeenKeys != null) {
                for (Map.Entry<String, Set<String>> e : sourceSeenKeys.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        this.sourceSeenKeys.put(e.getKey(), new HashSet<>(e.getValue()));
                    }
                }
            }
            this.sourceHitCounts = sourceHitCounts == null ? new LinkedHashMap<>() : new LinkedHashMap<>(sourceHitCounts);
            this.pagesSnapshot = pagesSnapshot;
            this.filterCopy = filterSource == null ? new MagnetToolkit.ResultFilter() : filterSource.copy();
        }

        Snapshot isolatedCopy() {
            return new Snapshot(cacheKey, rawQuery, upstreamQuery, presetId, onlySourceId,
                savedViewActive, savedFilterText, savedTagFilter, savedAtMs, page, fileFilter,
                keywordScope, sortMode, groupEpisodes, scrollIndex, scrollTop,
                results, aliasToPrimaryKey, sourceSeenKeys, sourceHitCounts, pagesSnapshot, filterCopy);
        }

        private static LinkedHashMap<String, SearchCore.Result> copyResultMap(Map<String, SearchCore.Result> src) {
            LinkedHashMap<String, SearchCore.Result> copy = new LinkedHashMap<>();
            if (src != null) {
                for (Map.Entry<String, SearchCore.Result> e : src.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        copy.put(e.getKey(), e.getValue().copySnapshot());
                    }
                }
            }
            return copy;
        }
    }

    private final int maxEntries;
    private final long ttlMs;
    private final LinkedHashMap<String, Snapshot> lru;
    private Snapshot activeRecreateSnapshot;
    private String pendingExportText;

    private static final SearchSessionCache SHARED = new SearchSessionCache(DEFAULT_MAX_ENTRIES, DEFAULT_TTL_MS);

    public static SearchSessionCache shared() { return SHARED; }

    public SearchSessionCache(int maxEntries, long ttlMs) {
        this.maxEntries = Math.max(1, maxEntries);
        this.ttlMs = Math.max(1000L, ttlMs);
        this.lru = new LinkedHashMap<String, Snapshot>(16, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, Snapshot> eldest) {
                return size() > SearchSessionCache.this.maxEntries;
            }
        };
    }

    public static String makeKey(String rawQuery, String presetId, String onlySourceId) {
        String q = rawQuery == null ? "" : rawQuery.trim().toLowerCase(Locale.ROOT);
        String p = presetId == null ? "all" : presetId.trim().toLowerCase(Locale.ROOT);
        String o = onlySourceId == null ? "" : onlySourceId.trim().toLowerCase(Locale.ROOT);
        return q + "|" + p + "|" + o;
    }

    public synchronized void put(Snapshot snapshot) {
        if (snapshot == null || snapshot.cacheKey.isEmpty() || snapshot.results.isEmpty()) return;
        lru.put(snapshot.cacheKey, snapshot);
    }

    public synchronized Snapshot get(String cacheKey, long nowMs) {
        if (cacheKey == null || cacheKey.isEmpty()) return null;
        Snapshot snap = lru.get(cacheKey);
        if (snap == null) return null;
        if (nowMs - snap.savedAtMs > ttlMs) {
            lru.remove(cacheKey);
            return null;
        }
        return snap.isolatedCopy();
    }

    public synchronized void remove(String cacheKey) {
        if (cacheKey != null) lru.remove(cacheKey);
    }

    public synchronized void putActive(Snapshot snapshot) {
        this.activeRecreateSnapshot = snapshot;
    }

    public synchronized Snapshot takeActive(long nowMs) {
        Snapshot snap = this.activeRecreateSnapshot;
        this.activeRecreateSnapshot = null;
        if (snap == null) return null;
        if (nowMs - snap.savedAtMs > ttlMs) return null;
        return snap;
    }

    public synchronized void setPendingExport(String text) {
        this.pendingExportText = text;
    }

    public synchronized String takePendingExport() {
        String out = this.pendingExportText;
        this.pendingExportText = null;
        return out;
    }

    public synchronized int size() { return lru.size(); }

    public synchronized void clear() {
        lru.clear();
        activeRecreateSnapshot = null;
        pendingExportText = null;
    }
}
