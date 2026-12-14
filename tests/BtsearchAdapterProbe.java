package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Feeds a captured btsearch SSE body through the new adapter and prints what comes out. */
public final class BtsearchAdapterProbe {
    public static void main(String[] args) throws Exception {
        Path body = Path.of(args[0]);
        String text = new String(Files.readAllBytes(body), StandardCharsets.UTF_8);
        System.out.println("body bytes: " + text.length());
        List<SearchCore.Result> rows = CsvConfiguredParsers.btsearch(
            text, "https://btsearch.top/api/search/piratebay/dune", "btsearch.top");
        System.out.println("parsed rows: " + rows.size());
        int withSize = 0, withDate = 0, withSeeds = 0;
        for (SearchCore.Result r : rows) {
            if (r.sizeBytes > 0) withSize++;
            if (r.dateMs > 0) withDate++;
            if (r.seeders >= 0) withSeeds++;
        }
        System.out.println("with size=" + withSize + " date=" + withDate + " seeds=" + withSeeds);
        for (int i = 0; i < Math.min(3, rows.size()); i++) {
            SearchCore.Result r = rows.get(i);
            System.out.println("  [" + i + "] " + r.key
                + " | " + r.title.substring(0, Math.min(48, r.title.length()))
                + " | size=" + r.sizeBytes + " seeds=" + r.seeders + " date=" + r.dateMs);
        }
    }
}
