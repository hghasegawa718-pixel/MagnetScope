package org.magnetscope.app;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MagnetDownload publishes search rows without hashes; its public json_info endpoint
 * returns the BTIH, size and index time for a hyphen-separated batch of row ids.
 */
public final class MagnetDownloadSource implements SearchCore.Source {
    @Override public int timeoutMs() { return 90000; }
    private static final String ORIGIN = "https://www.magnetdownload.com";
    private static final String LABEL = "MagnetDownload";
    private static final String READER = "https://r.jinaai.cn/";
    private static final String READER_LEGACY = "https://r.jina.ai/";
    private static final int PAGE_SIZE = 10;
    private static final Pattern ID = Pattern.compile("^/info/(\\d+)$");
    private static final Pattern BTIH = Pattern.compile("(?i)^[a-f0-9]{40}$");
    private static final Pattern ISO_TIME = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}$");

    interface Fetcher { byte[] get(String url) throws IOException; }
    interface HeaderFetcher { byte[] get(String url, Map<String, String> headers) throws IOException; }

    private final Fetcher fetcher;
    private final HeaderFetcher headerFetcher;
    private final Fetcher bridge;

    public MagnetDownloadSource() { this(SearchCore::get, SearchCore::getWithHeaders, null); }
    MagnetDownloadSource(Fetcher fetcher) { this(fetcher, null, null); }
    MagnetDownloadSource(Fetcher fetcher, HeaderFetcher headerFetcher) { this(fetcher, headerFetcher, null); }
    MagnetDownloadSource(Fetcher fetcher, HeaderFetcher headerFetcher, Fetcher bridge) {
        this.fetcher = fetcher;
        this.headerFetcher = headerFetcher;
        this.bridge = bridge;
    }

    /** Use the configured browser bridge for the origin's HTML and JSON_info routes. */
    public static MagnetDownloadSource withBridge(Fetcher direct, HeaderFetcher reader, Fetcher bridge) {
        return new MagnetDownloadSource(direct, reader, bridge);
    }

    @Override public String id() { return "magnetdownload"; }
    @Override public String label() { return LABEL; }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String encoded = SearchCore.enc(query.trim());
        String searchUrl = ORIGIN + "/search/" + encoded + "/" + page + "/";
        String searchBody = fetchBody(searchUrl, "html");
        LinkedHashMap<String, String> ids = parseIds(searchBody, searchUrl);
        if (ids.isEmpty()) return new ArrayList<>();
        String hashes = SearchCore.join("-", new ArrayList<>(ids.keySet()));
        String apiUrl = ORIGIN + "/api/json_info?hashes=" + hashes;
        String apiBody = fetchBody(apiUrl, "text");
        List<SearchCore.Result> rows = parseApi(unwrapText(apiBody));
        if (rows.isEmpty()) throw new IOException("MagnetDownload 详情接口未提供有效信息哈希");
        return rows;
    }

    /** The origin rejects this egress; the official reader mirror keeps the same HTML or JSON bytes. */
    private String fetchBody(String url, String mode) throws IOException {
        IOException last = null;
        if (bridge != null) {
            try {
                String body = new String(bridge.get(url), StandardCharsets.UTF_8);
                boolean valid = !challenged(body) && !body.trim().isEmpty()
                    && (!"html".equals(mode) || body.toLowerCase(Locale.ROOT).contains("<html"))
                    && (!"text".equals(mode) || body.contains("\"result\""));
                if (valid) return body;
                last = new IOException("MagnetDownload 桥返回空正文或挑战页");
            } catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                last = failure;
            }
        }
        try {
            String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
            if (!challenged(body) && !body.trim().isEmpty()) return body;
            if (last == null) last = new IOException("MagnetDownload 返回空正文或挑战页");
        } catch (IOException failure) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            if (last == null) last = failure;
        }
        if (headerFetcher != null) {
            for (String reader : new String[] { READER, READER_LEGACY }) {
                if (!SearchCore.readerAvailable(reader)) continue;
                Map<String, String> headers = new LinkedHashMap<>();
                headers.put("X-Respond-With", mode);
                headers.put("X-Timeout", "30");
                try {
                    String body = new String(headerFetcher.get(reader + url, headers), StandardCharsets.UTF_8);
                    if (challenged(body) || body.trim().isEmpty()) continue;
                    if ("html".equals(mode) && !body.toLowerCase(Locale.ROOT).contains("<html")) continue;
                    if ("text".equals(mode) && !body.contains("\"result\"")) continue;
                    return body;
                } catch (IOException ignored) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
                }
            }
        }
        throw last;
    }

    /** A browser bridge returns JSON inside an HTML pre node; keep the original JSON bytes. */
    static String unwrapText(String body) {
        if (body == null) return "";
        String text = body.trim();
        if (text.startsWith("{") || text.startsWith("[")) return text;
        int start = text.indexOf("<pre>");
        if (start < 0) start = text.indexOf("<pre ");
        if (start >= 0) {
            int open = text.indexOf('>', start);
            int end = text.indexOf("</pre>", start);
            if (open > 0 && end > open) {
                return text.substring(open + 1, end)
                    .replace("&quot;", "\"").replace("&amp;", "&")
                    .replace("&lt;", "<").replace("&gt;", ">").trim();
            }
        }
        return body;
    }

    private static boolean challenged(String body) {
        return body.contains("Just a moment...") || body.contains("cf-challenge")
            || body.contains("安全验证") || body.contains("<title>403");
    }

    /** Row id order comes from the search page; the title is a fallback if the API omits it. */
    static LinkedHashMap<String, String> parseIds(String body, String requestUrl) {
        LinkedHashMap<String, String> ids = new LinkedHashMap<>();
        for (Element link : Jsoup.parse(body, requestUrl).select("a.title[href^=/info/]")) {
            Matcher match = ID.matcher(link.attr("href").trim());
            if (!match.find()) continue;
            String title = link.attr("title").trim();
            if (title.isEmpty()) title = link.text().trim();
            ids.putIfAbsent(match.group(1), title);
        }
        return ids;
    }

    static List<SearchCore.Result> parseApi(String body) throws IOException {
        try {
            JSONObject data = new JSONObject(body);
            if (data.optInt("ret", -1) != 0 || !data.has("result")) {
                throw new IOException("MagnetDownload 详情接口返回错误");
            }
            JSONArray items = data.getJSONArray("result");
            LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                String hash = item.optString("info_hash", "").toLowerCase(Locale.ROOT);
                if (!BTIH.matcher(hash).matches()) continue;
                String title = item.optString("name", "").trim();
                if (title.isEmpty()) title = hash;
                SearchCore.Result row = new SearchCore.Result(title,
                    "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title),
                    ORIGIN + "/info/" + item.optLong("id"), LABEL,
                    "信息哈希、大小与索引时间来自 MagnetDownload · 未测做种状态");
                Object size = item.opt("length");
                if (size instanceof Number) row.sizeBytes = ((Number) size).longValue();
                row.dateMs = parseTime(item.optString("create_time", ""));
                SearchCore.Result previous = rows.putIfAbsent(row.key, row);
                if (previous != null) previous.merge(row);
            }
            return new ArrayList<>(rows.values());
        } catch (org.json.JSONException bad) {
            throw new IOException("MagnetDownload 详情响应不是 JSON", bad);
        }
    }
    private static long parseTime(String text) {
        if (!ISO_TIME.matcher(text).matches()) return -1;
        try {
            SimpleDateFormat formatter = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            formatter.setLenient(false);
            formatter.setTimeZone(TimeZone.getTimeZone("UTC"));
            ParsePosition position = new ParsePosition(0);
            Date parsed = formatter.parse(text, position);
            return parsed != null && position.getIndex() == text.length() ? parsed.getTime() : -1;
        } catch (RuntimeException failure) { return -1; }
    }
}



