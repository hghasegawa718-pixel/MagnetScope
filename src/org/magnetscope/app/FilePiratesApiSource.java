package org.magnetscope.app;

import org.json.JSONObject;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** FilePirates publishes its multi-source result list as a server-sent event stream. */
public final class FilePiratesApiSource implements SearchCore.Source {
    public interface Fetcher { byte[] get(String url) throws IOException; }
    private static final String LABEL = "FilePirates";
    private static final Pattern BTIH = Pattern.compile("(?i)\\b[a-f0-9]{40}\\b");
    private static final Map<String,String> SSE_HEADERS = sseHeaders();
    private static final int MAX_SSE_CHARS = 2 * 1024 * 1024;
    private static final int MAX_LINE_CHARS = 262_144;
    private final Fetcher fetcher;

    public FilePiratesApiSource() { this(FilePiratesApiSource::fetchSse); }
    FilePiratesApiSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "filepirates-api"; }
    @Override public String label() { return LABEL; }
    @Override public boolean supportsPagination() { return false; }

    @Override
    public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<SearchCore.Result>();
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IOException("关键词不能为空");
        String url = "https://filepirates.com/api/stream?q=" + SearchCore.enc(q);
        String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
        String[] lines = body.split("\\r?\\n");
        List<SearchCore.Result> rows = new ArrayList<SearchCore.Result>();
        Set<String> seen = new HashSet<String>();
        String pageUrl = "https://filepirates.com/search?q=" + SearchCore.enc(q);
        String note = "FilePirates 聚合索引；站点报告做种数，未本机实测做种状态";
        for (String line : lines) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
            String trimmed = line.trim();
            if (!trimmed.startsWith("data:")) continue;
            String data = trimmed.substring(5).trim();
            if (data.isEmpty()) continue;
            JSONObject item;
            try { item = new JSONObject(data); } catch (Exception ignored) { continue; }
            JSONObject extras = item.optJSONObject("extras");
            String hash = extras == null ? "" : extras.optString("infohash", "");
            if (hash.isEmpty()) {
                String link = item.optString("url", "");
                Matcher m = BTIH.matcher(link);
                if (m.find()) hash = m.group(0);
            }
            if (!hash.matches("(?i)[a-f0-9]{40}") || !seen.add(hash.toLowerCase(Locale.ROOT))) continue;
            String magnet = item.optString("url", extras == null ? "" : extras.optString("magnet", ""));
            if (!magnet.startsWith("magnet:?")) magnet = "magnet:?xt=urn:btih:" + hash;
            String title = item.optString("title", hash);
            SearchCore.Result row;
            try {
                row = new SearchCore.Result(title, magnet, pageUrl, LABEL, note);
            } catch (IllegalArgumentException badMagnet) {
                row = new SearchCore.Result(title, "magnet:?xt=urn:btih:" + hash + "&dn=" + SearchCore.enc(title), pageUrl, LABEL, note);
            }
            row.addFileName(title);
            long rawSize = item.optLong("size", -1);
            row.sizeBytes = rawSize > 0 ? rawSize : -1;
            if (extras != null) row.seeders = extras.optInt("seeders", -1);
            row.dateMs = SearchCore.parseDateIso(item.optString("date", ""));
            rows.add(row);
        }
        if (rows.isEmpty()) throw new IOException("FilePirates SSE 没有可识别的 BTIH；合同可能已变化");
        return rows;
    }

    private static Map<String,String> sseHeaders() {
        Map<String,String> h = new HashMap<String,String>();
        h.put("Accept", "text/event-stream");
        h.put("Cache-Control", "no-cache");
        h.put("Connection", "close");
        return h;
    }

    private static byte[] fetchSse(String url) throws IOException {
        IOException failure;
        try { return readSseUntilBtih(url); }
        catch (IOException error) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
            failure = error;
        }
        byte[] relayed = SearchCore.relayOnly(url);
        if (relayed != null) return relayed;
        throw failure;
    }

    /** Close the event stream after a full page of BTIH with bounded per-line/total buffer so newline-free streams never OOM. */
    private static byte[] readSseUntilBtih(String url) throws IOException {
        String current = url;
        for (int hop = 0; hop < 4; hop++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
            URL target = new URL(current);
            if (!"https".equalsIgnoreCase(target.getProtocol()) || target.getUserInfo() != null
                    || SearchCore.isBlockedHost(target.getHost())) {
                throw new IOException("仅支持公开无凭据 HTTPS 地址");
            }
            SearchCore.verifyResolvedPublicAddresses(target.getHost());
            HttpURLConnection c = (HttpURLConnection) target.openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(6000);
            c.setInstanceFollowRedirects(false);
            for (Map.Entry<String,String> e : SSE_HEADERS.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
            StringBuilder collected = new StringBuilder();
            int torrents = 0;
            int totalChars = 0;
            SearchCore.trackConn(c);
            try {
                int code = c.getResponseCode();
                if (SearchCore.isRedirectStatus(code)) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) throw new IOException("重定向缺少地址");
                    current = SearchCore.resolveRedirectUrl(target, loc);
                    continue;
                }
                if (code != 200) throw new IOException("FilePirates SSE HTTP " + code);
                try (InputStreamReader reader = new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8)) {
                    char[] buf = new char[8192];
                    StringBuilder curLine = new StringBuilder(1024);
                    int n;
                    boolean stop = false;
                    while (!stop && (n = reader.read(buf)) >= 0) {
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
                        totalChars += n;
                        if (totalChars > MAX_SSE_CHARS) break;
                        for (int i = 0; i < n; i++) {
                            char ch = buf[i];
                            if (ch == '\r') continue;
                            if (ch == '\n') {
                                String line = curLine.toString();
                                curLine.setLength(0);
                                if (line.startsWith("data:")) {
                                    String data = line.substring(5).trim();
                                    if (!data.isEmpty()) {
                                        collected.append(line).append('\n');
                                        try {
                                            JSONObject item = new JSONObject(data);
                                            JSONObject extras = item.optJSONObject("extras");
                                            String hash = extras == null ? "" : extras.optString("infohash", "");
                                            if (hash.matches("(?i)[a-f0-9]{40}")) torrents++;
                                        } catch (Exception ignored) { }
                                    }
                                    if (torrents >= 25) { stop = true; break; }
                                }
                            } else if (curLine.length() < MAX_LINE_CHARS) {
                                curLine.append(ch);
                            } else {
                                throw new IOException("FilePirates SSE 单行超过 256 KiB");
                            }
                        }
                    }
                    if (!stop && curLine.length() > 0 && curLine.toString().startsWith("data:")) {
                        collected.append(curLine).append('\n');
                    }
                }
            } finally { SearchCore.untrackConn(c); c.disconnect(); }
            if (collected.length() == 0) throw new IOException("FilePirates SSE 没有 data 事件");
            return collected.toString().getBytes(StandardCharsets.UTF_8);
        }
        throw new IOException("FilePirates SSE 重定向次数过多");
    }
}
