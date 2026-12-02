package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public final class CsvRegistryTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    public static void main(String[] args) throws Exception {
        String json = new String(Files.readAllBytes(Path.of(args[0], "csv-sites.json")), "UTF-8");
        JSONObject root = new JSONObject(json);
        JSONArray rows = root.getJSONArray("entries");
        check(rows.length() == 453, "283 original, 164 confirmed and 5 follow-up CSV rows are embedded");
        Set<String> ids = new HashSet<>();
        int ready = 0;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            check(ids.add(row.getString("id")), "unique ID " + row.getString("id"));
            check(!row.getString("domain").isEmpty() && !row.getString("status").isEmpty(), "row has domain and status");
            if (row.optBoolean("default_on")) ready++;
        }
        check(ready == 16, "sixteen verified CSV sources default on");
        JSONObject dht = null, btmulu = null, zsky = null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (row.getString("id").equals("S1209")) dht = row;
            if (row.getString("id").equals("S0522")) btmulu = row;
            if (row.getString("id").equals("S1273")) zsky = row;
        }
        check(dht.getString("template").contains("page={page}"), "DHT.so registry has page template");
        check(btmulu.getString("template").contains("name={q}"), "BTdirectory registry has query template");
        check(zsky.getString("template").contains("search-{q}"), "zsky registry has canonical template");

        Path assetPath = Path.of(args[0]).getParent().getParent().resolve("assets/csv-sites.json");
        JSONObject assetRoot = new JSONObject(new String(Files.readAllBytes(assetPath), "UTF-8"));
        JSONArray assetRows = assetRoot.getJSONArray("entries");
        for (int i = 0; i < assetRows.length(); i++) {
            JSONObject row = assetRows.getJSONObject(i);
            String id = row.getString("id");
            if (!id.equals("S0555") && !id.equals("S1144")) continue;
            check(row.getString("adapter").isEmpty(), "built-in CSV source has no duplicate adapter: " + id);
            check(row.getString("template").isEmpty(), "built-in CSV source has no duplicate template: " + id);
        }
    }
}




