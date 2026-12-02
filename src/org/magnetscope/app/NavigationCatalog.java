package org.magnetscope.app;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.*;
import android.view.Gravity;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** A provenance-bearing directory, separate from enabled aggregate-search adapters. */
public final class NavigationCatalog {
    private static volatile CachedCatalog cachedCatalog;

    private static final class CatalogRow {
        final String name, url, status, detail, directories, checkedAt, displayText, searchHaystack;
        final boolean openable, integrated;
        CatalogRow(String name, String url, String status, String detail, String directories, String checkedAt,
                   boolean openable, boolean forceIntegrated) {
            this.name = name; this.url = url; this.status = status; this.detail = detail;
            this.directories = directories; this.checkedAt = checkedAt; this.openable = openable;
            boolean excluded = status.startsWith("排除") || status.contains("未接入") || status.contains("非搜索站")
                || status.startsWith("发布页") || status.startsWith("跳转") || status.startsWith("确认重复镜像");
            this.integrated = forceIntegrated || (!excluded && (status.contains("已接入") || detail.contains("已接入")));
            this.displayText = name + "\n" + url + "\n" + status;
            this.searchHaystack = SearchCore.foldedText(this.displayText + " " + this.detail);
        }
    }

    private static final class CachedCatalog {
        final String asOf;
        final List<CatalogRow> rows;
        CachedCatalog(String asOf, List<CatalogRow> rows) { this.asOf = asOf; this.rows = rows; }
    }

    static String assetText(Activity activity, String name) {
        try (InputStream in = activity.getAssets().open(name); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) != -1) {
                if (out.size() + n > 2 * 1024 * 1024) throw new IOException("目录过大");
                out.write(b, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }

    private static CachedCatalog loadCatalog(Activity activity) throws Exception {
        CachedCatalog snap = cachedCatalog;
        if (snap != null) return snap;
        JSONObject catalog = new JSONObject(assetText(activity, "navigation.json"));
        String asOf = catalog.optString("as_of");
        JSONArray entries = catalog.getJSONArray("entries");
        List<CatalogRow> rows = new ArrayList<>(entries.length() + 450);
        // O(1) domain deduplication instead of calling entries.toString().contains() inside a 453-item loop.
        Set<String> seenDomains = new HashSet<>(entries.length() * 2);
        for (int i = 0; i < entries.length(); i++) {
            JSONObject row = entries.optJSONObject(i);
            if (row == null) continue;
            String url = row.optString("url");
            String host = canonicalDomain(extractHost(url));
            if (!host.isEmpty() && !seenDomains.add(host)) continue;
            rows.add(new CatalogRow(
                row.optString("name"), url, row.optString("status"), row.optString("detail"),
                row.optString("directories"), row.optString("checked_at", asOf), row.optBoolean("openable", true), false
            ));
        }
        String csvText = assetText(activity, "csv-sites.json");
        if (!csvText.isEmpty()) {
            for (CsvSiteRegistry.Entry entry : CsvSiteRegistry.load(csvText)) {
                String domain = canonicalDomain(entry.domain);
                if (!domain.isEmpty() && !seenDomains.add(domain)) continue;
                rows.add(new CatalogRow(
                    entry.label(), entry.url, entry.status, entry.detail,
                    "其他磁链搜索引擎.csv", "2026-11-25", true, entry.runnable()
                ));
            }
        }
        // Stable sort placing genuinely integrated runnable sources at the top of "全部" and filtered searches.
        rows.sort((a, b) -> Boolean.compare(b.integrated, a.integrated));
        CachedCatalog built = new CachedCatalog(asOf, Collections.unmodifiableList(rows));
        cachedCatalog = built;
        return built;
    }

    static String locateQuery(String rawName) {
        return locateQuery(rawName, null);
    }

    static String locateQuery(String rawName, String status) {
        if (status != null) {
            int marker = status.indexOf("已接入 App：");
            if (marker < 0) marker = status.indexOf("已接入 App:");
            if (marker >= 0) {
                int colon = status.indexOf('：', marker);
                if (colon < 0) colon = status.indexOf(':', marker);
                String target = status.substring(colon + 1).trim();
                int slash = target.indexOf('/');
                if (slash > 0) target = target.substring(0, slash).trim();
                int plus = target.indexOf(" + ");
                if (plus > 0) target = target.substring(0, plus).trim();
                String cleaned = stripLocateDecorations(target);
                if (!cleaned.isEmpty()) return mapLocateAlias(cleaned);
            }
        }
        if (rawName == null) return "";
        return mapLocateAlias(stripLocateDecorations(rawName));
    }

    private static String stripLocateDecorations(String raw) {
        String q = raw == null ? "" : raw.trim();
        int pipe = q.indexOf('|');
        if (pipe > 0) q = q.substring(0, pipe).trim();
        int seoDash = q.indexOf(" - ");
        if (seoDash > 0) q = q.substring(0, seoDash).trim();
        int cjkParen = q.indexOf('（');
        if (cjkParen > 0) q = q.substring(0, cjkParen).trim();
        int asciiParen = q.indexOf('(');
        if (asciiParen > 0) q = q.substring(0, asciiParen).trim();
        return q;
    }

    private static String mapLocateAlias(String q) {
        if ("BTDigg".equalsIgnoreCase(q)) return "BTDig";
        if ("TorrentGalaxyClone".equalsIgnoreCase(q)) return "TorrentGalaxy";
        if ("Magnet Cat".equalsIgnoreCase(q)) return "MagnetCat";
        if ("anilibria.top".equalsIgnoreCase(q)) return "AniLiberty";
        if ("3D48".equalsIgnoreCase(q)) return "838888";
        if (q.contains("最好的BT搜索") || q.equalsIgnoreCase("sobt.me")) return "Sobt";
        if ("中文索引组".equals(q)) return "zSky";
        return q;
    }

    private static String canonicalDomain(String raw) {
        if (raw == null) return "";
        String d = raw.trim().toLowerCase(Locale.ROOT);
        if (d.startsWith("www.") && d.length() > 4) d = d.substring(4);
        return d;
    }

    private static String extractHost(String url) {
        if (url == null || url.isEmpty()) return "";
        try {
            String host = Uri.parse(url).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (Exception ignored) { return ""; }
    }

    private static int dp(Activity a, float n) {
        return (int) (a.getResources().getDisplayMetrics().density * n + 0.5f);
    }

    private static GradientDrawable pill(Activity a, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(a, 8));
        return d;
    }

    public static void show(Activity activity) {
        show(activity, null, false);
    }

    public static void show(Activity activity, java.util.function.Consumer<String> onSearchSiteName) {
        show(activity, onSearchSiteName, false);
    }

    public static void show(Activity activity, java.util.function.Consumer<String> onSearchSiteName, boolean darkTheme) {
        show(activity, onSearchSiteName, darkTheme, null);
    }

    public static void show(Activity activity, java.util.function.Consumer<String> onSearchSiteName,
                            boolean darkTheme, java.util.function.Consumer<AlertDialog> dialogRegistrar) {
        if (cachedCatalog == null) {
            Thread loader = new Thread(() -> {
                try {
                    loadCatalog(activity);
                } catch (Exception ignored) { }
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        showLoaded(activity, onSearchSiteName, darkTheme, dialogRegistrar);
                    }
                });
            }, "ms-catalog-load");
            loader.setDaemon(true);
            loader.start();
            return;
        }
        showLoaded(activity, onSearchSiteName, darkTheme, dialogRegistrar);
    }

    private static void showLoaded(Activity activity, java.util.function.Consumer<String> onSearchSiteName,
                            boolean darkTheme, java.util.function.Consumer<AlertDialog> dialogRegistrar) {
        try {
            AppTheme theme = AppTheme.of(darkTheme);
            int dlgTheme = darkTheme
                ? android.R.style.Theme_Material_Dialog_Alert
                : android.R.style.Theme_Material_Light_Dialog_Alert;
            CachedCatalog data = loadCatalog(activity);
            List<CatalogRow> allRows = data.rows;
            int integratedCount = 0;
            for (CatalogRow r : allRows) if (r.integrated) integratedCount++;
            LinearLayout layout = new LinearLayout(activity);
            layout.setOrientation(LinearLayout.VERTICAL);
            layout.setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 8));
            TextView note = new TextView(activity);
            note.setTextSize(12);
            note.setTextColor(theme.muted);
            note.setText(allRows.size() + " 个目录目标（已接入 " + integratedCount + " 个） · 初次普查 " + data.asOf);
            layout.addView(note);

            final int[] filterMode = {0}; // 0=全部, 1=已接入, 2=其他
            LinearLayout tabs = new LinearLayout(activity);
            tabs.setOrientation(LinearLayout.HORIZONTAL);
            tabs.setPadding(0, dp(activity, 6), 0, dp(activity, 4));
            final String[] tabLabels = {"全部 (" + allRows.size() + ")", "已接入 (" + integratedCount + ")", "其他 (" + (allRows.size() - integratedCount) + ")"};
            final Button[] tabButtons = new Button[3];

            EditText filter = new EditText(activity);
            filter.setSingleLine();
            filter.setTextSize(14);
            filter.setTextColor(theme.ink);
            filter.setHintTextColor(theme.muted);
            filter.setHint("筛选站名、域名、状态");

            ListView list = new ListView(activity);
            ArrayList<CatalogRow> visible = new ArrayList<>();
            ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, new ArrayList<>());
            list.setAdapter(adapter);

            Runnable update = () -> {
                visible.clear();
                adapter.setNotifyOnChange(false);
                adapter.clear();
                String q = SearchCore.foldedText(filter.getText().toString().trim());
                for (CatalogRow row : allRows) {
                    if (filterMode[0] == 1 && !row.integrated) continue;
                    if (filterMode[0] == 2 && row.integrated) continue;
                    if (!q.isEmpty() && !row.searchHaystack.contains(q)) continue;
                    visible.add(row);
                    adapter.add(row.displayText);
                }
                adapter.notifyDataSetChanged();
                for (int i = 0; i < tabButtons.length; i++) {
                    boolean active = i == filterMode[0];
                    tabButtons[i].setTextColor(active ? Color.WHITE : theme.teal);
                    tabButtons[i].setBackground(pill(activity, active ? theme.teal : theme.tealSoft));
                }
            };

            for (int i = 0; i < 3; i++) {
                final int idx = i;
                Button b = new Button(activity);
                b.setAllCaps(false);
                b.setText(tabLabels[i]);
                b.setTextSize(11);
                b.setMinHeight(0);
                b.setMinimumHeight(0);
                b.setPadding(dp(activity, 6), dp(activity, 4), dp(activity, 6), dp(activity, 4));
                b.setGravity(Gravity.CENTER);
                b.setOnClickListener(v -> { filterMode[0] = idx; update.run(); });
                tabButtons[i] = b;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(activity, 30), 1);
                if (i > 0) lp.leftMargin = dp(activity, 4);
                tabs.addView(b, lp);
            }
            layout.addView(tabs);
            layout.addView(filter);
            layout.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

            filter.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                public void onTextChanged(CharSequence s, int start, int before, int count) { update.run(); }
                public void afterTextChanged(Editable e) {}
            });
            final AlertDialog[] catalogHolder = new AlertDialog[1];
            list.setOnItemClickListener((parent, view, position, id) -> {
                if (position < 0 || position >= visible.size()) return;
                CatalogRow row = visible.get(position);
                AlertDialog.Builder detail = new AlertDialog.Builder(activity, dlgTheme)
                    .setTitle(row.name)
                    .setMessage(row.status + "\n" + row.detail + "\n记录日期：" + row.checkedAt
                        + "\n收录导航：" + row.directories + "\n\n" + row.url)
                    .setNegativeButton("关闭", null);
                if (row.openable && SearchCore.isHttpUrl(row.url)) {
                    detail.setPositiveButton("浏览器打开", (dialog, which) -> {
                        try {
                            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(row.url.trim().replace(" ", "%20"))));
                        } catch (ActivityNotFoundException e) {
                            Toast.makeText(activity, "未安装浏览器", Toast.LENGTH_SHORT).show();
                        }
                    });
                }
                if (row.integrated && onSearchSiteName != null) {
                    detail.setNeutralButton("定位搜索源", (dialog, which) -> {
                        if (catalogHolder[0] != null && catalogHolder[0].isShowing()) {
                            try { catalogHolder[0].dismiss(); } catch (Exception ignored) { }
                        }
                        onSearchSiteName.accept(locateQuery(row.name, row.status));
                    });
                }
                AlertDialog detailDlg = detail.show();
                if (dialogRegistrar != null && detailDlg != null) dialogRegistrar.accept(detailDlg);
            });
            update.run();
            AlertDialog dialog = new AlertDialog.Builder(activity, dlgTheme)
                .setTitle("磁力 / BT 站点目录")
                .setView(layout)
                .setPositiveButton("关闭", null)
                .create();
            catalogHolder[0] = dialog;
            if (dialogRegistrar != null) dialogRegistrar.accept(dialog);
            dialog.show();
            if (dialog.getWindow() != null) {
                dialog.getWindow().setLayout(-1, (int) (activity.getResources().getDisplayMetrics().heightPixels * .87));
            }
        } catch (Exception e) {
            Toast.makeText(activity, "目录读取失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
}
