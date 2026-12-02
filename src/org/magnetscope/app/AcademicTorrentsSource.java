package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;

/** Searches the source's published nightly XML catalog locally. */
public final class AcademicTorrentsSource implements SearchCore.Source {
    @Override public int timeoutMs() { return 120000; }
    private static final String BASE = "https://academictorrents.com";
    private static final String CATALOG = BASE + "/database.xml";
    private static final String LABEL = "Academic Torrents";
    private static final Pattern BTIH = Pattern.compile("[a-fA-F0-9]{40}");
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final int PAGE_SIZE = 25;
    private static final long CACHE_TTL_NANOS = TimeUnit.DAYS.toNanos(1);

    interface Fetcher { byte[] get(String url) throws IOException; }

    private static final Object SHARED_LOCK = new Object();
    private static volatile long sharedLoadedAt;
    private static volatile List<Entry> sharedEntries;

    private final Fetcher fetcher;
    private final LongSupplier nanoTime;
    private final boolean useSharedCache;
    private long loadedAt;
    private List<Entry> entries;

    private static final int STREAM_MAX_BYTES = 32 * 1024 * 1024;
    private static final Fetcher STREAMING_DEFAULT = AcademicTorrentsSource::fetchCatalogBytesBounded;

    public AcademicTorrentsSource() { this(STREAMING_DEFAULT, System::nanoTime, true); }

    public static AcademicTorrentsSource withSharedCache(Fetcher fetcher) {
        return new AcademicTorrentsSource(fetcher == null ? STREAMING_DEFAULT : fetcher, System::nanoTime, true);
    }

    AcademicTorrentsSource(Fetcher fetcher, LongSupplier nanoTime) {
        this(fetcher, nanoTime, false);
    }

    private AcademicTorrentsSource(Fetcher fetcher, LongSupplier nanoTime, boolean useSharedCache) {
        this.fetcher = fetcher;
        this.nanoTime = nanoTime;
        this.useSharedCache = useSharedCache;
    }

    @Override public String id() { return "academictorrents"; }

    @Override public String label() { return LABEL; }

    @Override public boolean enabledByDefault() { return true; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String term = normalize(query);
        if (term.isEmpty()) return new ArrayList<>();
        String[] words = term.split(" ");
        List<Entry> phraseMatches = new ArrayList<>();
        List<Entry> titleMatches = new ArrayList<>();
        List<Entry> textMatches = new ArrayList<>();
        for (Entry entry : catalog()) {
            if (entry.normalizedTitle.contains(term)) phraseMatches.add(entry);
            else if (containsTerms(entry.normalizedTitle, words)) titleMatches.add(entry);
            else if (containsTerms(entry.searchText, words)) textMatches.add(entry);
        }
        phraseMatches.addAll(titleMatches);
        phraseMatches.addAll(textMatches);

        long start = (page - 1L) * PAGE_SIZE;
        List<SearchCore.Result> results = new ArrayList<>();
        for (int i = (int) Math.min(start, phraseMatches.size()); i < Math.min(start + PAGE_SIZE, phraseMatches.size()); i++) {
            Entry entry = phraseMatches.get(i);
            SearchCore.Result result = new SearchCore.Result(entry.title,
                    "magnet:?xt=urn:btih:" + entry.hash + "&dn=" + SearchCore.enc(entry.title),
                    BASE + "/details/" + entry.hash, LABEL, "公开学术目录 · 做种状态未知");
            result.sizeBytes = entry.size;
            results.add(result);
        }
        return results;
    }

    private List<Entry> catalog() throws IOException {
        if (useSharedCache) {
            List<Entry> cached = sharedEntries;
            if (cached != null && nanoTime.getAsLong() - sharedLoadedAt < CACHE_TTL_NANOS) return cached;
            synchronized (SHARED_LOCK) {
                if (sharedEntries == null || nanoTime.getAsLong() - sharedLoadedAt >= CACHE_TTL_NANOS) {
                    sharedEntries = parseWithLimit(fetcher.get(CATALOG), fetcher == STREAMING_DEFAULT ? STREAM_MAX_BYTES : SearchCore.MAX_BYTES);
                    sharedLoadedAt = nanoTime.getAsLong();
                }
                return sharedEntries;
            }
        }
        synchronized (this) {
            if (entries == null || nanoTime.getAsLong() - loadedAt >= CACHE_TTL_NANOS) {
                entries = parseWithLimit(fetcher.get(CATALOG), fetcher == STREAMING_DEFAULT ? STREAM_MAX_BYTES : SearchCore.MAX_BYTES);
                loadedAt = nanoTime.getAsLong();
            }
            return entries;
        }
    }

    private static byte[] fetchCatalogBytesBounded(String url) throws IOException {
        java.net.URL target = new java.net.URL(url);
        SearchCore.verifyResolvedPublicAddresses(target.getHost());
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) target.openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(15000);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("User-Agent", SearchCore.USER_AGENT);
        c.setRequestProperty("Accept-Encoding", "gzip, deflate");
        SearchCore.trackConn(c);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("Academic Torrents HTTP " + code);
            java.io.InputStream in = c.getInputStream();
            if (in == null) throw new IOException("Academic Torrents 响应为空");
            try (java.io.InputStream rawIn = in; java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(262144)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = rawIn.read(buf)) >= 0) {
                    if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) {
                        throw new java.io.InterruptedIOException("已取消");
                    }
                    if (out.size() + n > STREAM_MAX_BYTES) throw new IOException("Academic Torrents 目录超过上限");
                    out.write(buf, 0, n);
                }
                return SearchCore.decompress(out.toByteArray(), c.getHeaderField("Content-Encoding"), STREAM_MAX_BYTES);
            }
        } finally {
            SearchCore.untrackConn(c);
            c.disconnect();
        }
    }

    private static List<Entry> parse(byte[] bytes) throws IOException {
        return parseWithLimit(bytes, SearchCore.MAX_BYTES);
    }

    private static List<Entry> parseWithLimit(byte[] bytes, int maxBytes) throws IOException {
        if (bytes.length > maxBytes) throw new IOException("Academic Torrents 目录超过 4 MiB");
        String xml = new String(bytes, StandardCharsets.UTF_8);
        if (!xml.contains("<rss") || !xml.contains("<channel")) {
            throw new IOException("Academic Torrents 目录格式无法识别");
        }
        Map<String, Entry> entries = new LinkedHashMap<>();
        int cursor = 0;
        while (true) {
            if (Thread.currentThread().isInterrupted() || SearchCore.isScopeCancelled()) {
                throw new java.io.InterruptedIOException("已取消");
            }
            int start = xml.indexOf("<item>", cursor);
            if (start < 0) start = xml.indexOf("<item ", cursor);
            if (start < 0) break;
            int end = xml.indexOf("</item>", start);
            if (end < 0) break;
            String chunk = xml.substring(start, end + 7);
            cursor = end + 7;
            Element item = Jsoup.parse(chunk, CATALOG, Parser.xmlParser()).selectFirst("item");
            if (item == null) continue;
            String title = text(item, "title");
            String hash = text(item, "infohash").toLowerCase(Locale.ROOT);
            if (title.isEmpty() || !BTIH.matcher(hash).matches()) continue;
            String link = text(item, "link");
            if (!link.equals(BASE + "/details/" + hash)) continue;
            String sizeText = text(item, "size");
            String description = Jsoup.parseBodyFragment(text(item, "description")).text();
            entries.putIfAbsent(hash, new Entry(title, hash, sizeBytes(sizeText), description));
        }
        if (entries.isEmpty()) throw new IOException("Academic Torrents 目录格式无法识别");
        return new ArrayList<>(entries.values());
    }

    private static String text(Element item, String tag) {
        Element child = item.selectFirst("> " + tag);
        return child == null ? "" : child.text();
    }

    private static long sizeBytes(String text) {
        try {
            return Math.max(-1, Long.parseLong(text));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String normalize(String text) {
        return SEPARATORS.matcher(text.toLowerCase(Locale.ROOT)).replaceAll(" ").trim();
    }

    private static boolean containsTerms(String text, String[] terms) {
        for (String term : terms) if (!text.contains(term)) return false;
        return true;
    }

    private static final class Entry {
        final String title;
        final String hash;
        final long size;
        final String normalizedTitle;
        final String searchText;

        Entry(String title, String hash, long size, String description) {
            this.title = title;
            this.hash = hash;
            this.size = size;
            normalizedTitle = normalize(title);
            searchText = normalizedTitle + " " + normalize(description);
        }
    }
}
