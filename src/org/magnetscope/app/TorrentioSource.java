package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Torrentio's public Stremio stream addon. The keyword is resolved by IMDb's
 * public suggestion endpoint, then that exact title's IMDb id is queried against
 * Torrentio. Every page is one IMDb candidate, so a later page cannot silently
 * reuse an earlier candidate's hash set.
 */
public final class TorrentioSource implements SearchCore.Source {
    private static final String SUGGEST = "https://v2.sg.media-imdb.com/suggestion/%s/%s.json";
    private static final String[] DEFAULT_HOSTS = {"https://torrentio.strem.fun"};
    private static final String DEFAULT_LABEL = "Torrentio（影视）";
    private static final Pattern IMDB = Pattern.compile("(?i)^tt[0-9]{1,9}$");
    private static final Pattern HASH = Pattern.compile("(?i)^[a-fa-f0-9]{40}$");
    private static final Pattern SEEDS = Pattern.compile("👤\\s*([0-9]+)");
    private static final Pattern SIZE = Pattern.compile("(?i)💾\\s*([0-9]+(?:[.,][0-9]+)?\\s*[KMGTPE]i?B)");
    private static final int MAX_CANDIDATES = 6;

    interface Fetcher { byte[] get(String url) throws IOException; }

    private final Fetcher fetcher;
    private final String[] hosts;
    private final String label, sourceId;

    public TorrentioSource() { this(DEFAULT_HOSTS, DEFAULT_LABEL, "torrentio", SearchCore::get); }
    public TorrentioSource(String[] hosts, String label, String sourceId) { this(hosts, label, sourceId, SearchCore::get); }
    TorrentioSource(Fetcher fetcher) { this(DEFAULT_HOSTS, DEFAULT_LABEL, "torrentio", fetcher); }
    TorrentioSource(String[] hosts, String label, String sourceId, Fetcher fetcher) {
        this.hosts = hosts; this.label = label; this.sourceId = sourceId; this.fetcher = fetcher;
    }

    @Override public String id() { return sourceId; }
    @Override public String label() { return label; }
    @Override public int timeoutMs() { return 120000; }

    @Override public List<SearchCore.Result> search(String query, int page) throws IOException {
        SearchCore.requirePage(page);
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        if (page > MAX_CANDIDATES) return new ArrayList<>();
        String keyword = query.trim();
        String initial = keyword.substring(0, 1).toLowerCase(Locale.ROOT);
        String suggestUrl = String.format(Locale.ROOT, SUGGEST,
            initial.matches("[a-z0-9]") ? initial : "a", SearchCore.enc(keyword));
        String suggestBody = new String(fetcher.get(suggestUrl), StandardCharsets.UTF_8);
        List<Candidate> candidates = parseCandidates(suggestBody, keyword);
        if (page > candidates.size()) return new ArrayList<>();
        Candidate candidate = candidates.get(page - 1);
        String host = hosts[(page - 1) % hosts.length];
        String streamUrl = String.format(Locale.ROOT, host + "/stream/%s/%s.json", candidate.kind, candidate.imdb);
        try {
            String streamBody = new String(fetcher.get(streamUrl), StandardCharsets.UTF_8);
            return parseStreams(streamBody, streamUrl, label);
        } catch (IOException firstFailure) {
            if (SearchCore.isCancellation(firstFailure) || !"series".equals(candidate.kind)) throw firstFailure;
            String episodeUrl = String.format(Locale.ROOT, host + "/stream/%s/%s:1:1.json", candidate.kind, candidate.imdb);
            String episodeBody = new String(fetcher.get(episodeUrl), StandardCharsets.UTF_8);
            return parseStreams(episodeBody, episodeUrl, label);
        }
    }

    /** IMDb suggestions include unrelated entries; only a title hit may become a source page. */
    static List<Candidate> parseCandidates(String body, String keyword) throws IOException {
        JSONObject root;
        try { root = new JSONObject(body); }
        catch (org.json.JSONException failure) { throw new IOException("IMDb 联想返回格式无法识别", failure); }
        JSONArray rows = root.optJSONArray("d");
        if (rows == null) throw new IOException("IMDb 联想缺少候选列表");
        List<Candidate> result = new ArrayList<>();
        for (int i = 0; i < rows.length() && result.size() < MAX_CANDIDATES; i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String imdb = row.optString("id", "");
            String title = row.optString("l", "").replace('\u00a0', ' ').trim();
            if (!IMDB.matcher(imdb).matches() || title.isEmpty() || !containsTerm(title, keyword)) continue;
            String qid = row.optString("qid", "");
            String kind = ("tvSeries".equalsIgnoreCase(qid) || "tvMiniSeries".equalsIgnoreCase(qid)) ? "series" : "movie";
            result.add(new Candidate(imdb, title, kind));
        }
        return result;
    }

    static boolean containsTerm(String title, String keyword) {
        String haystack = title.toLowerCase(Locale.ROOT);
        String[] terms = keyword.toLowerCase(Locale.ROOT).split("\\s+");
        for (String term : terms) {
            if (term.length() >= 2 && haystack.contains(term)) return true;
        }
        return false;
    }

    static List<SearchCore.Result> parseStreams(String body, String requestUrl) throws IOException {
        return parseStreams(body, requestUrl, DEFAULT_LABEL);
    }

    static List<SearchCore.Result> parseStreams(String body, String requestUrl, String sourceLabel) throws IOException {
        JSONObject root;
        try { root = new JSONObject(body); }
        catch (org.json.JSONException failure) { throw new IOException("Torrentio 流响应格式无法识别", failure); }
        JSONArray streams = root.optJSONArray("streams");
        if (streams == null) throw new IOException("Torrentio 流响应缺少 streams 列表");
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<>();
        for (int i = 0; i < streams.length(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消");
            JSONObject stream = streams.optJSONObject(i);
            if (stream == null) continue;
            String hash = stream.optString("infoHash", "");
            if (!HASH.matcher(hash).matches()) continue;
            String rawTitle = stream.optString("title", "").replace('\u00a0', ' ').trim();
            String rawDesc = stream.optString("description", "").replace('\u00a0', ' ').trim();
            String rawName = stream.optString("name", "").replace('\u00a0', ' ').trim();
            String label = !rawTitle.isEmpty() ? rawTitle : (!rawDesc.isEmpty() ? rawDesc : rawName);
            String title = label.split("\\n", 2)[0].replace("📄", "").trim();
            if (title.isEmpty()) title = rawName.split("\\n", 2)[0].trim();
            if (title.isEmpty()) continue;
            StringBuilder magnet = new StringBuilder("magnet:?xt=urn:btih:")
                .append(hash.toLowerCase(Locale.ROOT)).append("&dn=").append(SearchCore.enc(title));
            int trackers = 0;
            JSONArray sources = stream.optJSONArray("sources");
            if (sources != null) {
                for (int j = 0; j < sources.length() && trackers < 4; j++) {
                    String source = sources.optString(j, "");
                    if (!source.startsWith("tracker:")) continue;
                    magnet.append("&tr=").append(SearchCore.enc(source.substring("tracker:".length())));
                    trackers++;
                }
            }
            SearchCore.Result result = new SearchCore.Result(title, magnet.toString(), requestUrl, sourceLabel,
                "公开 Stremio 流 · 标题由 IMDb 联想确认 · 未测做种状态");
            Matcher seeds = SEEDS.matcher(label);
            if (seeds.find()) result.seeders = SearchCore.parseInt(seeds.group(1));
            Matcher size = SIZE.matcher(label);
            if (size.find()) result.sizeBytes = SearchCore.parseSize(size.group(1));
            SearchCore.Result previous = rows.putIfAbsent(result.key, result);
            if (previous != null) previous.merge(result);
        }
        return new ArrayList<>(rows.values());
    }

    static final class Candidate {
        final String imdb, title, kind;
        Candidate(String imdb, String title, String kind) {
            this.imdb = imdb; this.title = title; this.kind = kind;
        }
    }
}





