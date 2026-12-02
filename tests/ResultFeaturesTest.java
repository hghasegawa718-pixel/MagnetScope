package org.magnetscope.app;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.List;
import java.util.Set;

public final class ResultFeaturesTest {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    public static void main(String[] args) throws Exception {
        check(SearchCore.fileTypesFromName("ubuntu-22.04-desktop.iso").contains("镜像"), "ISO names map to disc image filter");
        check(SearchCore.fileTypesFromName("/data/movie.mkv").contains("视频"), "path prefixes do not hide video extension");
        check(SearchCore.fileTypesFromName("track.flac").contains("音频"), "FLAC maps to audio filter");
        check(SearchCore.fileTypesFromName("paper.PDF").contains("文档"), "uppercase PDF maps to document filter");
        check(SearchCore.fileTypesFromName("cover.png").contains("图片"), "PNG maps to image filter");
        check(SearchCore.fileTypesFromName("bundle.tar.gz").contains("压缩包"), "archive extension maps to compressed filter");
        check(SearchCore.fileTypesFromName("README").isEmpty(), "a name without extension claims no file type");

        String hash = "A1425E0D6630336CDD9FB320F3FFF1030098975A";
        SearchCore.Result first = new SearchCore.Result("Ubuntu", "magnet:?xt=urn:btih:" + hash + "&dn=Ubuntu", "https://a.example", "A", "one");
        SearchCore.Result second = new SearchCore.Result("Ubuntu 10", "magnet:?xt=urn:btih:" + hash.toLowerCase() + "&dn=Ubuntu+10&tr=udp%3A%2F%2Ftracker.example", "https://b.example", "B", "two");
        check(SearchCore.identity(first.magnet).equals(SearchCore.identity(second.magnet)), "magnet identity deduplicates despite case, display name and trackers");
        check(first.key.equals(second.key), "normalized magnet links share the result key");

        first.torrentUrl = "https://archive.org/download/id/ubuntu.torrent";
        first.addFileName("ubuntu.iso");
        first.addFileName("notes.pdf");
        check(first.fileTypes.contains("镜像") && first.fileTypes.contains("文档"), "real file names populate both filter categories");
        second.addFileName("cover.png");
        first.merge(second);
        check(first.torrentUrl.equals("https://archive.org/download/id/ubuntu.torrent"), "merge keeps the direct torrent URL");
        check(first.fileTypes.contains("图片"), "merge retains file types from every source");
        check(first.sources.contains("A") && first.sources.contains("B"), "merged result credits both sources");

        SearchCore.Result magnetOnly = new SearchCore.Result("Magnet row", "magnet:?xt=urn:btih:" + hash, "https://m.example", "MagnetSite", "");
        SearchCore.Result direct = new SearchCore.Result("Direct row", "magnet:?xt=urn:btih:" + hash.toUpperCase(Locale.ROOT) + "&tr=udp%3A%2F%2Ftracker.example", "https://d.example", "DirectSite", "");
        direct.torrentUrl = "https://publisher.example/ubuntu.torrent";
        check(magnetOnly.key.equals(direct.key), "magnet-only and direct-link duplicates share one dedup key");
        Map<String, SearchCore.Result> registry = new java.util.LinkedHashMap<>();
        registry.put(magnetOnly.key, magnetOnly);
        registry.put(direct.key, direct);
        check(registry.size() == 1, "duplicate magnets occupy a single result-map entry");
        java.util.Comparator<SearchCore.Result> preference = new SearchRanking("")::compareResults;
        SearchCore.MergeOutcome upgraded = SearchCore.mergePreferred(magnetOnly, direct, preference);
        check(upgraded.keep == direct && upgraded.visibleChanged,
            "a later duplicate with a .torrent link becomes the displayed row and marks the card dirty");
        check(upgraded.keep.key.equals(magnetOnly.key) && upgraded.keep.sources.contains("MagnetSite"),
            "direct-link upgrade keeps one identity and still credits the magnet-only source");
        long upgradedSignature = SearchCore.visibleSignature(upgraded.keep);
        SearchCore.MergeOutcome kept = SearchCore.mergePreferred(upgraded.keep, magnetOnly, preference);
        check(kept.keep == upgraded.keep && SearchCore.visibleSignature(kept.keep) == upgradedSignature,
            "a later magnet-only duplicate cannot displace the direct-link row");
        SearchCore.Result otherDirect = new SearchCore.Result("Another", "magnet:?xt=urn:btih:" + hash, "https://d2.example", "DirectSite2", "");
        otherDirect.torrentUrl = "https://publisher.example/other.torrent";
        SearchCore.MergeOutcome bothDirect = SearchCore.mergePreferred(upgraded.keep, otherDirect, preference);
        check(SearchCore.hasDirectTorrent(bothDirect.keep), "two direct-link duplicates still leave a direct-link row visible");

        SearchCore.Result pdfWithLink = new SearchCore.Result("manual", "magnet:?xt=urn:btih:3333333333333333333333333333333333333333", "", "B", "");
        pdfWithLink.torrentUrl = "https://publisher.example/manual.torrent";
        pdfWithLink.addFileName("manual.pdf");
        SearchCore.Result isoWithLink = new SearchCore.Result("ubuntu", "magnet:?xt=urn:btih:4444444444444444444444444444444444444444", "", "B", "");
        isoWithLink.torrentUrl = "https://publisher.example/ubuntu.torrent";
        isoWithLink.addFileName("ubuntu.iso");
        List<SearchCore.Result> isoOnly = new java.util.ArrayList<>();
        for (SearchCore.Result r : Arrays.asList(pdfWithLink, isoWithLink)) if (r.fileTypes.contains("镜像")) isoOnly.add(r);
        SearchCore.Result pinned = new SearchRanking("").sort(isoOnly, SearchRanking.Order.RELEVANCE).get(0);
        check(pinned == isoWithLink && pinned.fileTypes.contains("镜像"),
            "the pinned direct-link row follows the active file-type filter");

        SearchCore.Result noLink = new SearchCore.Result("large", "magnet:?xt=urn:btih:1111111111111111111111111111111111111111", "", "A", "");
        noLink.sizeBytes = 9999;
        SearchCore.Result withLink = new SearchCore.Result("small", "magnet:?xt=urn:btih:2222222222222222222222222222222222222222", "", "B", "");
        withLink.sizeBytes = 1;
        withLink.torrentUrl = "https://publisher.example/item.torrent";
        List<SearchCore.Result> sorted = new SearchRanking("").sort(Arrays.asList(noLink, withLink), SearchRanking.Order.SIZE);
        check(sorted.size() == 2 && sorted.get(0) == withLink,
            "a deduplicated row with a publisher torrent link is shown before magnet-only rows");

        JSONObject item = new JSONObject();
        item.put("identifier", "sample").put("title", "Sample Ubuntu");
        JSONObject torrentFile = new JSONObject();
        torrentFile.put("name", "sample_archive.torrent").put("format", "Archive BitTorrent")
            .put("btih", "631f95e2638c7cbb3c602253f7347417d73fa158");
        JSONObject movie = new JSONObject();
        movie.put("name", "ubuntu.iso").put("format", "Original").put("size", "1000");
        JSONObject metadata = new JSONObject();
        metadata.put("files", new JSONArray().put(torrentFile).put(movie));
        metadata.put("publicdate", "2024-03-05T12:00:00Z");
        SearchCore.Result archive = ArchiveSource.parseItem(item, metadata);
        check(archive.torrentUrl.equals("https://archive.org/download/sample/sample_archive.torrent"),
            "archive metadata provides a real direct torrent link");
        check(archive.fileTypes.contains("镜像") && archive.sizeBytes == 1000 && archive.dateMs > 0,
            "archive file list and date feed file-type and time sorting");
    }
}
