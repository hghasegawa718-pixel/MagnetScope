package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** The in-app, read-only registry of every candidate from the 283-row CSV. */
public final class CsvSiteRegistry {
    public static final class Entry {
        public final String id, name, domain, category, adapter, status, url, template, detail, postBody;
        public final int detailLimit, detailWorkers;
        public final boolean defaultOn;
        Entry(JSONObject row) {
            id = row.optString("id");
            name = row.optString("name");
            domain = row.optString("domain");
            category = row.optString("category");
            adapter = row.optString("adapter");
            status = row.optString("status");
            url = row.optString("url");
            template = row.optString("template");
            postBody = row.optString("post_body");
            detailLimit = row.optInt("detail_limit", 10);
            detailWorkers = row.optInt("detail_workers", 10);
            defaultOn = row.optBoolean("default_on");
            detail = row.optString("note") + (row.optString("recheck").isEmpty() ? "" : " · 复核 " + row.optString("recheck"));
        }
        public String label() { return name + " | " + domain; }
        public boolean ready() { return !template.isEmpty() && !adapter.isEmpty(); }
        /** True only when template is a valid HTTP(S) URL permitted by SearchCore and adapter is handled by CsvConfiguredParsers. */
        public boolean runnable() {
            if (!ready()) return false;
            String tpl = template.trim();
            if (!tpl.startsWith("https://") && !tpl.startsWith("http://")) return false;
            if (adapter.startsWith("postdetail:") && (postBody == null || postBody.trim().isEmpty())) return false;
            String expanded = expandPlaceholders(tpl, "test", "dGVzdA", 1, true);
            if (!SearchCore.canFetchUrl(expanded)) return false;
            return CsvConfiguredParsers.isSupportedAdapter(adapter);
        }
    }

    static String expandPlaceholders(String tpl, String rawQuery, String b64Val, int page, boolean forUrl) {
        if (tpl == null || tpl.isEmpty()) return "";
        String qClean = rawQuery == null ? "" : rawQuery.trim();
        int qIdx = tpl.indexOf('?');
        int qToken = tpl.indexOf("{q}");
        boolean qInPath = forUrl && qToken >= 0 && (qIdx < 0 || qToken < qIdx);
        String qEnc;
        if (qInPath) {
            qEnc = SearchCore.encPathSegment(qClean);
            if (tpl.contains("{q}-") && qEnc.indexOf('-') >= 0) {
                qEnc = qEnc.replace("-", "%2D");
            }
        } else {
            qEnc = SearchCore.enc(qClean);
        }
        String p1 = Integer.toString(page);
        String p0 = Long.toString(page - 1L);
        String off30 = Long.toString((page - 1L) * 30L);
        String from10 = Long.toString((page - 1L) * 10L + 1L);
        String expanded = tpl.replace("{q}", qEnc)
            .replace("{b64}", b64Val)
            .replace("{page}", p1)
            .replace("{page0}", p0)
            .replace("{offset30}", off30)
            .replace("{start}", p1)
            .replace("{from}", from10);
        if (forUrl && tpl.contains("torkitty.com/search/{q}/{page}") && !expanded.endsWith("/")) {
            expanded = expanded + "/";
        }
        // TorrentKitty canonical page-1 route avoids an extra HTTP redirect on /search/<q>/1/ -> /search/<q>/
        if (forUrl && page == 1 && (tpl.contains("torrentkitty") || tpl.contains("torkitty"))
                && (tpl.endsWith("/search/{q}/{page}/") || tpl.endsWith("/search/{q}/{page}"))) {
            int tail = expanded.lastIndexOf("/1/");
            if (tail > 8 && tail == expanded.length() - 3) {
                expanded = expanded.substring(0, tail + 1);
            }
        }
        return expanded;
    }

    private static boolean isChallengeOrBrokenBody(String body) {
        if (body == null || body.length() < 200) return true;
        String lower = body.toLowerCase(Locale.ROOT);
        if (!lower.contains("<html") && !lower.contains("<!doctype") && !lower.contains("<body")) return true;
        // Verified empty result pages of these two configured parsers are not transport failures.
        if (lower.contains("не дал никаких результатов")) return false;
        if (lower.contains("search results for") && lower.contains("blueroms")) return false;
        return lower.contains("just a moment") || lower.contains("cf-challenge")
            || lower.contains("challenge-platform") || lower.contains("正在验证")
            || lower.contains("网址安全中心") || lower.contains("502 bad gateway")
            || lower.contains("504 gateway") || lower.contains("access denied");
    }

    private CsvSiteRegistry() {}

    public static List<Entry> load(String json) throws org.json.JSONException {
        LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
        {
            if (json == null || json.length() > 2 * 1024 * 1024) throw new org.json.JSONException("CSV 站点目录过大或为空");
            JSONObject root = new JSONObject(json);
            if (!"magnetscope-csv-sites-v1".equals(root.optString("schema"))) throw new org.json.JSONException("CSV 站点目录版本不匹配");
            JSONArray rows = root.getJSONArray("entries");
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                Entry entry = new Entry(row);
                if (entry.id.isEmpty() || entry.domain.isEmpty()) continue;
                entries.putIfAbsent(entry.id, entry);
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(entries.values()));
    }

    /** Present in the sources list without making unverified domains participate in search. */
    public static final class RegisteredSource implements SearchCore.Source {
        private final Entry entry;
        public RegisteredSource(Entry entry) { this.entry = entry; }
        public Entry entry() { return entry; }
        @Override public String id() { return "csv_" + entry.id.toLowerCase(Locale.ROOT); }
        @Override public String label() { return "[CSV] " + entry.label() + (entry.runnable() ? "" : " · 目录项"); }
        @Override public boolean enabledByDefault() { return entry.defaultOn && entry.runnable(); }
        @Override public boolean isRunnable() { return entry.runnable(); }
        @Override public boolean supportsPagination() {
            return entry.template.contains("{page}")
                || entry.template.contains("{page0}")
                || entry.template.contains("{offset30}")
                || entry.postBody.contains("{page}")
                || entry.postBody.contains("{start}")
                || entry.postBody.contains("{from}");
        }
        @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
            SearchCore.requirePage(page);
            if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
            if (!entry.runnable()) return Collections.emptyList();
            if (page > 1 && !supportsPagination()) return Collections.emptyList();
            String qTrim = query.trim();
            String b64Val = SearchCore.enc(B64.standardEncode(qTrim.getBytes(StandardCharsets.UTF_8)));
            String url = expandPlaceholders(entry.template, qTrim, b64Val, page, true);
            String body;
            if (entry.adapter.startsWith("postdetail:")) {
                String form = expandPlaceholders(entry.postBody, qTrim, b64Val, page, false);
                body = SearchCore.decodeHtml(SearchCore.post(url, form));
            } else if (entry.adapter.startsWith("jsonmagnet")) {
                java.util.Map<String, String> headers = new java.util.LinkedHashMap<String, String>();
                headers.put("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0 Safari/537.36");
                int apiPos = entry.template.indexOf("/api/");
                if (apiPos > 0) headers.put("Referer", entry.template.substring(0, apiPos) + "/search?q=" + SearchCore.enc(qTrim));
                body = new String(SearchCore.getWithHeaders(url, headers), StandardCharsets.UTF_8);
            } else if ("json".equals(entry.adapter)) {
                body = new String(SearchCore.get(url), StandardCharsets.UTF_8);
            } else body = SearchCore.decodeHtml(SearchCore.get(url));
            List<SearchCore.Result> rows;
            if (entry.adapter.startsWith("detail:") || entry.adapter.startsWith("postdetail:")) {
                String detailKind = entry.adapter.startsWith("postdetail:") ? entry.adapter.substring(11) : entry.adapter.substring(7);
                List<CsvConfiguredParsers.Ref> refs = CsvConfiguredParsers.detailLinks(detailKind, body, url);
                if (refs.isEmpty()) {
                    if (!isChallengeOrBrokenBody(body)) return Collections.emptyList();
                    throw new IOException("搜索页无详情链接；url=" + url
                        + "；bodyBytes=" + body.length() + "；样例=" + body.substring(0, Math.min(160, body.length())));
                }
                int count = Math.min(refs.size(), entry.detailLimit);
                List<ParallelFetch.Attempt<List<SearchCore.Result>>> got = ParallelFetch.map(count, entry.detailWorkers, i -> {
                    CsvConfiguredParsers.Ref ref = refs.get(i);
                    if (!SearchCore.canFetchUrl(ref.url)) throw new IOException("详情地址无效或受限");
                    String detail = SearchCore.decodeHtml(SearchCore.get(ref.url));
                    List<SearchCore.Result> items = CsvConfiguredParsers.detailMagnets(detail, ref.url, ref.title, entry.label());
                    for (SearchCore.Result item : items) {
                        item.note = entry.status + " · " + item.note;
                    }
                    return items;
                });
                LinkedHashMap<String, SearchCore.Result> unique = new LinkedHashMap<>();
                for (ParallelFetch.Attempt<List<SearchCore.Result>> attempt : got) {
                    if (attempt.value == null) continue;
                    for (SearchCore.Result item : attempt.value) {
                        SearchCore.Result prev = unique.putIfAbsent(item.key, item);
                        if (prev != null) prev.merge(item);
                    }
                }
                if (unique.isEmpty() && !got.isEmpty()) {
                    String first = refs.isEmpty() ? "(no refs)" : refs.get(0).url;
                    String why = got.get(0).failure == null ? "(parsed empty)" : String.valueOf(got.get(0).failure);
                    throw new IOException("详情页均未取得磁链；首个详情=" + first + "；首响应=" + why
                        + "；详情数=" + got.size());
                }
                rows = new ArrayList<>(unique.values());
            } else {
                rows = CsvConfiguredParsers.parse(entry.adapter, body, url, entry.label());
                for (SearchCore.Result row : rows) row.note = entry.status + " · " + row.note;
            }
            return rows;
        }
    }
}

