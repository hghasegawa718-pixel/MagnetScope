/*
 * Decompiled with CFR 0.152.
 */
package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.magnetscope.app.SearchCore;

public final class LinuxTrackerSource
implements SearchCore.Source {
    private static final String BASE = "https://www.linuxtracker.org";
    private static final Pattern DETAIL = Pattern.compile("/torrents/([a-fA-F0-9]{40})/");
    private static final Pattern PAGES = Pattern.compile("Page ([0-9]+) of ([0-9]+)");
    private static final Pattern SIZE = Pattern.compile("[0-9]+(?:\\.[0-9]+)? [KMGT]?B");
    private final Fetcher fetcher;
    private QueryState active;

    public LinuxTrackerSource() {
        this(SearchCore::get);
    }

    LinuxTrackerSource(Fetcher fetcher) {
        this.fetcher = fetcher;
    }

    @Override
    public String id() {
        return "linuxtracker";
    }

    @Override
    public String label() {
        return "LinuxTracker";
    }

    /*
     * WARNING - Removed try catching itself - possible behaviour change.
     */
    @Override
    public List<SearchCore.Result> search(String string, int n) throws IOException {
        int n2;
        Element element;
        QueryState queryState;
        block21: {
            SearchCore.requirePage(n);
            if (string == null || string.trim().isEmpty()) {
                throw new IllegalArgumentException("\u641c\u7d22\u8bcd\u4e0d\u80fd\u4e3a\u7a7a");
            }
            String string2 = string.trim();
            Object object = this;
            synchronized (object) {
                if (this.active == null || !this.active.query.equals(string2) || n == 1) {
                    this.active = new QueryState(string2);
                }
                queryState = this.active;
                if (n > queryState.lastPage) {
                    return Collections.emptyList();
                }
            }
            object = "https://www.linuxtracker.org/torrents/?q=" + SearchCore.enc(string2) + "&category=&page=" + n;
            Document document = Jsoup.parse((String)new String(this.fetcher.get((String)object), StandardCharsets.UTF_8), (String)object);
            element = document.selectFirst("section.torrent-list-panel table.torrent-table");
            Element element2 = document.selectFirst("nav.pagination .pagination-summary");
            Matcher matcher = PAGES.matcher(element2 == null ? "" : element2.text());
            if (element == null || !element.select("thead th").text().equals("Torrent Category Added Size Seeds Leech Done")) {
                throw new IOException("LinuxTracker \u76ee\u5f55\u4e0d\u53ef\u7528\u6216\u683c\u5f0f\u53d8\u66f4");
            }
            n2 = 1;
            if (element2 != null) {
                if (!matcher.matches()) {
                    throw new IOException("LinuxTracker \u9875\u7801\u65e0\u6cd5\u8bc6\u522b");
                }
                try {
                    n2 = Integer.parseInt(matcher.group(2));
                    if (Integer.parseInt(matcher.group(1)) != n || n2 < n) {
                        throw new IOException("LinuxTracker \u8fd4\u56de\u7684\u9875\u7801\u4e0e\u8bf7\u6c42\u4e0d\u7b26");
                    }
                    break block21;
                }
                catch (NumberFormatException numberFormatException) {
                    throw new IOException("LinuxTracker \u9875\u7801\u65e0\u6cd5\u8bc6\u522b", numberFormatException);
                }
            }
            if (n != 1 || document.selectFirst("nav.pagination") != null) {
                throw new IOException("LinuxTracker \u7f3a\u5c11\u5f53\u524d\u9875\u7801");
            }
        }
        LinkedHashMap<String, SearchCore.Result> linkedHashMap = new LinkedHashMap<String, SearchCore.Result>();
        for (Element element3 : element.select("tbody > tr")) {
            Elements elements = element3.children();
            Element element4 = element3.selectFirst("a.torrent-name[href]");
            Matcher matcher = DETAIL.matcher(element4 == null ? "" : element4.attr("href"));
            if (elements.size() != 7 || element4 == null || element4.text().isEmpty() || !matcher.matches()) {
                throw new IOException("LinuxTracker \u6761\u76ee\u7f3a\u5c11\u6807\u9898\u6216\u516c\u5f00\u4fe1\u606f\u54c8\u5e0c");
            }
            String string3 = ((Element)elements.get(3)).text();
            String string4 = ((Element)elements.get(4)).select("strong").text();
            String string5 = ((Element)elements.get(4)).select("small").text();
            String string6 = "\u7ad9\u70b9\u5927\u5c0f\u7ea6 " + string3 + "\uff08\u4e8c\u8fdb\u5236\u5355\u4f4d\uff09 \u00b7 \u7ad9\u70b9\u505a\u79cd " + string4;
            if (!string5.isEmpty()) {
                string6 = string6 + " \u00b7 \u5916\u90e8\u7edf\u8ba1 " + string5;
            }
            SearchCore.Result result = new SearchCore.Result(element4.text(), "magnet:?xt=urn:btih:" + matcher.group(1) + "&dn=" + SearchCore.enc(element4.text()), BASE + element4.attr("href"), this.label(), string6);
            result.torrentUrl = "https://linuxtracker.org/torrents/" + matcher.group(1) + "/download/";
            if (SIZE.matcher(string3).matches()) {
                result.sizeBytes = SearchCore.parseSize(string3.replaceAll("([KMGT])B", "$1iB"));
            }
            result.seeders = SearchCore.parseInt(string4);
            result.dateMs = LinuxTrackerSource.parseDate(((Element)elements.get(2)).text());
            SearchCore.Result result2 = linkedHashMap.putIfAbsent(result.key, result);
            if (result2 == null) continue;
            result2.merge(result);
        }
        if (linkedHashMap.isEmpty()) {
            throw new IOException("LinuxTracker \u5206\u9875\u5b58\u5728\u4f46\u7f3a\u5c11\u7ed3\u679c\u6761\u76ee");
        }
        LinuxTrackerSource linuxTrackerSource = this;
        synchronized (linuxTrackerSource) {
            queryState.lastPage = n2;
        }
        return new ArrayList<SearchCore.Result>(linkedHashMap.values());
    }

    private static long parseDate(String string) {
        SimpleDateFormat simpleDateFormat = new SimpleDateFormat("MMM d, yyyy", Locale.US);
        simpleDateFormat.setLenient(false);
        simpleDateFormat.setTimeZone(TimeZone.getTimeZone("UTC"));
        ParsePosition parsePosition = new ParsePosition(0);
        Date date = simpleDateFormat.parse(string, parsePosition);
        return date != null && parsePosition.getIndex() == string.length() ? date.getTime() : -1L;
    }

    static interface Fetcher {
        public byte[] get(String var1) throws IOException;
    }

    private static final class QueryState {
        final String query;
        int lastPage = Integer.MAX_VALUE;

        QueryState(String string) {
            this.query = string;
        }
    }
}
