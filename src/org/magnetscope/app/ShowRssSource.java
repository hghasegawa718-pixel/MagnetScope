package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** ShowRSS: keyword -> show id from the public browse dropdown -> per-show magnet timeline. */
public final class ShowRssSource implements SearchCore.Source {
    private static final String BROWSE = "https://showrss.info/browse";
    private static final Pattern HASH = Pattern.compile("(?i)magnet:\\?xt=urn:btih:([a-f0-9]{40})");
    interface Fetcher { byte[] get(String url) throws IOException; }
    private final Fetcher fetcher;

    public ShowRssSource() { this(SearchCore::get); }
    ShowRssSource(Fetcher fetcher) { this.fetcher = fetcher; }

    @Override public String id() { return "showrss"; }
    @Override public String label() { return "ShowRSS（剧集）"; }
    @Override public boolean supportsPagination() { return false; }

    static class Show { final String id, name; Show(String id, String name) { this.id = id; this.name = name; } }

    static List<Show> shows(String body) {
        Document doc = Jsoup.parse(body, BROWSE);
        List<Show> out = new ArrayList<Show>();
        for (Element o : doc.select("select[name=show] option")) {
            String id = o.attr("value").trim();
            String name = o.text().trim();
            if (id.matches("\\d+") && !name.isEmpty()) out.add(new Show(id, name));
        }
        return out;
    }

    @Override public List<SearchCore.Result> search(String query, int page) throws Exception {
        SearchCore.requirePage(page);
        if (page > 1) return new ArrayList<SearchCore.Result>();
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("搜索词不能为空");
        String keyword = query.trim().toLowerCase(Locale.ROOT);
        List<Show> shows = shows(new String(fetcher.get(BROWSE), StandardCharsets.UTF_8));
        if (shows.isEmpty()) throw new IOException("ShowRSS 公开剧集目录不可用");
        List<Show> hits = new ArrayList<Show>();
        for (Show s : shows) if (s.name.toLowerCase(Locale.ROOT).contains(keyword)) hits.add(s);
        if (hits.isEmpty()) return new ArrayList<SearchCore.Result>();
        LinkedHashMap<String, SearchCore.Result> rows = new LinkedHashMap<String, SearchCore.Result>();
        for (Show show : hits.subList(0, Math.min(3, hits.size()))) {
            String url = BROWSE + "/" + show.id;
            String body = new String(fetcher.get(url), StandardCharsets.UTF_8);
            Document showDoc = Jsoup.parse(body, url);
            for (Element anchor : showDoc.select("a[href]")) {
                if (rows.size() >= 100) break;
                String href = anchor.attr("href");
                Matcher m = HASH.matcher(href);
                if (!m.find()) continue;
                String anchorText = anchor.text().trim();
                String display = "";
                int dnIdx = href.indexOf("&dn=");
                if (dnIdx < 0) dnIdx = href.indexOf("?dn=");
                if (dnIdx >= 0) {
                    int end = href.indexOf('&', dnIdx + 4);
                    String rawDn = end >= 0 ? href.substring(dnIdx + 4, end) : href.substring(dnIdx + 4);
                    try { display = SearchCore.decode(rawDn).replace('+', ' ').trim(); }
                    catch (RuntimeException ignored) { }
                }
                if (display.isEmpty() && !anchorText.isEmpty() && !anchorText.equalsIgnoreCase("magnet")) {
                    display = anchorText;
                }
                if (display.isEmpty()) {
                    display = show.name + " · " + m.group(1).substring(0, 8);
                }
                SearchCore.Result r;
                try {
                    r = new SearchCore.Result(display, href, url, label(), "ShowRSS 公开剧集时间线 · 未测做种状态");
                } catch (IllegalArgumentException bad) {
                    r = new SearchCore.Result(display, m.group(), url, label(), "ShowRSS 公开剧集时间线 · 未测做种状态");
                }
                rows.putIfAbsent(r.key, r);
            }
            if (rows.isEmpty()) {
                Matcher m = HASH.matcher(body);
                while (m.find() && rows.size() < 100) {
                    String display = show.name + " · " + m.group(1).substring(0, 8);
                    SearchCore.Result r = new SearchCore.Result(display, m.group(), url, label(),
                        "ShowRSS 公开剧集时间线 · 未测做种状态");
                    rows.putIfAbsent(r.key, r);
                }
            }
        }
        if (rows.isEmpty()) throw new IOException("剧集时间线未取得 BTIH");
        return new ArrayList<SearchCore.Result>(rows.values());
    }
}
