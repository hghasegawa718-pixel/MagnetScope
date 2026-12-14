package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Feeds the captured, browser-rendered pornotorrent pages through the real parsers. */
public final class PornotorrentProbe {
    public static void main(String[] args) throws Exception {
        String search = new String(Files.readAllBytes(Path.of(args[0])), StandardCharsets.UTF_8);
        String detail = new String(Files.readAllBytes(Path.of(args[1])), StandardCharsets.UTF_8);
        String base = "https://pornotorrent.com.br/?s=anal";

        List<CsvConfiguredParsers.Ref> refs = CsvConfiguredParsers.detailLinks("pornotorrent", search, base);
        System.out.println("refs=" + refs.size());
        for (int i = 0; i < Math.min(3, refs.size()); i++) {
            System.out.println("  ref[" + i + "] " + refs.get(i).url + "  |  " + refs.get(i).title);
        }

        List<SearchCore.Result> rows = CsvConfiguredParsers.detailMagnets(
            detail, refs.isEmpty() ? base : refs.get(0).url,
            refs.isEmpty() ? "fallback" : refs.get(0).title, "pornotorrent");
        System.out.println("magnets=" + rows.size());
        for (int i = 0; i < Math.min(3, rows.size()); i++) {
            SearchCore.Result r = rows.get(i);
            System.out.println("  row[" + i + "] " + r.key + "  size=" + r.sizeBytes + "  " + r.title);
        }
    }
}
