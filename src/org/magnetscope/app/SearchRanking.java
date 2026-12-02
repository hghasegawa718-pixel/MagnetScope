package org.magnetscope.app;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

final class SearchRanking {
    enum Order { RELEVANCE, SIZE, SEEDERS, DATE }

    private static final Pattern CJK = Pattern.compile("[\\p{sc=Han}\\p{sc=Hiragana}\\p{sc=Katakana}\\p{sc=Hangul}]");
    private final String phrase;
    private final boolean phraseCjk;
    private final String[] terms;
    private final boolean[] termCjk;

    SearchRanking(String query) {
        phrase = normalized(query == null ? "" : query);
        phraseCjk = !phrase.isEmpty() && CJK.matcher(phrase).find();
        Set<String> unique = new LinkedHashSet<>();
        if (!phrase.isEmpty()) {
            for (String part : phrase.split(" ")) if (!part.isEmpty()) unique.add(part);
        }
        terms = unique.toArray(new String[0]);
        termCjk = new boolean[terms.length];
        for (int i = 0; i < terms.length; i++) termCjk[i] = CJK.matcher(terms[i]).find();
    }

    /** Normalization and query scoring are computed once per row, using cached title normalization. */
    private static final class SortRow {
        final SearchCore.Result result;
        final String title;
        final int relevance;
        final boolean direct;
        SortRow(SearchCore.Result result, String title, int relevance) {
            this.result = result; this.title = title; this.relevance = relevance;
            this.direct = SearchCore.hasDirectTorrent(result);
        }
    }

    List<SearchCore.Result> sort(Collection<SearchCore.Result> results, Order order) {
        return sort(results, order, true, false);
    }

    List<SearchCore.Result> sort(Collection<SearchCore.Result> results, Order order, boolean directFirst) {
        return sort(results, order, directFirst, false);
    }

    List<SearchCore.Result> sort(Collection<SearchCore.Result> results, Order order, boolean directFirst, boolean ascending) {
        List<SortRow> rows = new ArrayList<>(results.size());
        for (SearchCore.Result result : results) {
            String title = cachedNormalized(result);
            rows.add(new SortRow(result, title, score(title)));
        }
        final boolean hasQuery = !phrase.isEmpty();
        rows.sort((left, right) -> {
            if (order == Order.RELEVANCE && hasQuery) {
                int tier = Integer.compare(relevanceTier(right.relevance), relevanceTier(left.relevance));
                if (tier != 0) return tier;
            }
            if (directFirst) {
                int direct = Boolean.compare(right.direct, left.direct);
                if (direct != 0) return direct;
            }
            int field = compareField(left.result, right.result, order, ascending);
            if (field != 0) return field;
            int relevance = Integer.compare(right.relevance, left.relevance);
            if (relevance != 0) return relevance;
            if (order == Order.RELEVANCE) {
                int seeds = Integer.compare(right.result.seeders, left.result.seeders);
                if (seeds != 0) return seeds;
                int date = Long.compare(right.result.dateMs, left.result.dateMs);
                if (date != 0) return date;
            }
            int title = left.title.compareTo(right.title);
            return title != 0 ? title : left.result.key.compareTo(right.result.key);
        });
        List<SearchCore.Result> sorted = new ArrayList<>(rows.size());
        for (SortRow row : rows) sorted.add(row.result);
        return sorted;
    }

    private int relevanceTier(int rel) {
        if (rel <= 0) return 0;
        if (terms.length > 0 && rel > terms.length) return 3; // whole phrase match
        if (terms.length > 0 && rel == terms.length) return 2; // all terms match
        return 1; // partial match
    }

    int compareTitles(String left, String right) {
        String lSafe = left == null ? "" : left;
        String rSafe = right == null ? "" : right;
        String a = normalized(lSafe);
        String b = normalized(rSafe);
        int score = Integer.compare(score(b), score(a));
        if (score != 0) return score;
        int normalizedTitle = a.compareTo(b);
        return normalizedTitle != 0 ? normalizedTitle : lSafe.compareTo(rSafe);
    }

    /** Preferred row when two sources report the same magnet: better title, then earlier page. */
    int compareResults(SearchCore.Result left, SearchCore.Result right) {
        String a = cachedNormalized(left);
        String b = cachedNormalized(right);
        int score = Integer.compare(score(b), score(a));
        if (score != 0) return score;
        int normalizedTitle = a.compareTo(b);
        if (normalizedTitle != 0) return normalizedTitle;
        String lt = left.title == null ? "" : left.title;
        String rt = right.title == null ? "" : right.title;
        int rawTitle = lt.compareTo(rt);
        if (rawTitle != 0) return rawTitle;
        String lp = left.page == null ? "" : left.page;
        String rp = right.page == null ? "" : right.page;
        return lp.compareTo(rp);
    }

    static String cachedNormalized(SearchCore.Result result) {
        String raw = result.title == null ? "" : result.title;
        if (raw.equals(result.rankTitleSource) && result.rankTitle != null) return result.rankTitle;
        String norm = normalizedWithCachedFold(raw, result);
        result.rankTitleSource = raw;
        result.rankTitle = norm;
        return norm;
    }

    private static int compareField(SearchCore.Result a, SearchCore.Result b, Order order, boolean ascending) {
        switch (order) {
            case SIZE: return compareKnownLong(a.sizeBytes, b.sizeBytes, ascending);
            case SEEDERS: return compareKnownInt(a.seeders, b.seeders, ascending);
            case DATE: return compareKnownLong(a.dateMs, b.dateMs, ascending);
            default: return 0;
        }
    }

    private static int compareKnownLong(long a, long b, boolean ascending) {
        boolean aKnown = a >= 0L, bKnown = b >= 0L;
        if (aKnown != bKnown) return aKnown ? -1 : 1;
        if (!aKnown) return 0;
        return ascending ? Long.compare(a, b) : Long.compare(b, a);
    }

    private static int compareKnownInt(int a, int b, boolean ascending) {
        boolean aKnown = a >= 0, bKnown = b >= 0;
        if (aKnown != bKnown) return aKnown ? -1 : 1;
        if (!aKnown) return 0;
        return ascending ? Integer.compare(a, b) : Integer.compare(b, a);
    }

    private int score(String title) {
        if (phrase.isEmpty()) return 0;
        if (title.equals(phrase)) return terms.length + 3;
        boolean wholePhrase = phraseCjk && phrase.indexOf(' ') < 0
            ? title.contains(phrase)
            : containsPhrase(title, phrase, phraseCjk);
        if (wholePhrase) return terms.length + (title.startsWith(phrase) ? 2 : 1);
        int count = 0;
        for (int i = 0; i < terms.length; i++) {
            String term = terms[i];
            if (termCjk[i] ? title.contains(term) : containsWord(title, term)) count++;
        }
        return count;
    }

    private static boolean containsPhrase(String title, String phrase, boolean hasCjk) {
        if (!hasCjk) return containsWord(title, phrase);
        int pLen = phrase.length(), tLen = title.length();
        if (pLen == 0 || pLen > tLen) return false;
        boolean checkLeft = phrase.charAt(0) <= 127;
        boolean checkRight = phrase.charAt(pLen - 1) <= 127;
        int idx = 0;
        while ((idx = title.indexOf(phrase, idx)) >= 0) {
            boolean leftOk = !checkLeft || idx == 0 || title.charAt(idx - 1) == ' ';
            int end = idx + pLen;
            // Ensure trailing ASCII digits (e.g. "流浪地球 2") don't prefix-match "流浪地球 2023"
            boolean rightOk = !checkRight || end == tLen || title.charAt(end) == ' ';
            if (leftOk && rightOk) return true;
            idx++;
        }
        return false;
    }

    /** Zero-allocation word-boundary substring match on space-normalized strings. */
    private static boolean containsWord(String title, String word) {
        int tLen = title.length(), wLen = word.length();
        if (wLen == 0 || wLen > tLen) return false;
        int idx = 0;
        while ((idx = title.indexOf(word, idx)) >= 0) {
            boolean leftOk = idx == 0 || title.charAt(idx - 1) == ' ';
            int end = idx + wLen;
            boolean rightOk = end == tLen || title.charAt(end) == ' ';
            if (leftOk && rightOk) return true;
            idx++;
        }
        return false;
    }

    private static boolean isCjkCodePoint(int cp) {
        return SearchCore.isCjkCodePoint(cp);
    }

    private static final Set<String> NON_SPLIT_CODEC_2 = new java.util.HashSet<>(java.util.Arrays.asList(
        "mp3", "mp4", "av1", "vp8", "vp9", "ac3", "cr2", "fb2", "bz2", "lz4", "cb7", "m4a", "m4b", "m4v", "r00", "r01", "x86", "x64"
    ));

    /** Split glued ASCII words + trailing digits (e.g. gta5 -> gta 5, cs2 -> cs 2) while keeping x264/1080p/mp4/s01e01 intact. */
    private static String splitGluedAsciiWordDigits(String spaceNormalized) {
        int len = spaceNormalized.length();
        if (len < 3) return spaceNormalized;
        StringBuilder out = null;
        int copied = 0;
        int i = 0;
        while (i < len) {
            if (spaceNormalized.charAt(i) == ' ') { i++; continue; }
            int ws = i;
            while (i < len && spaceNormalized.charAt(i) != ' ') i++;
            int we = i;
            if (we - ws >= 3) {
                int p = ws;
                while (p < we && spaceNormalized.charAt(p) >= 'a' && spaceNormalized.charAt(p) <= 'z') p++;
                int alphaLen = p - ws;
                int digitLen = we - p;
                if ((alphaLen >= 3 || (alphaLen == 2 && digitLen >= 1 && digitLen <= 2 && !NON_SPLIT_CODEC_2.contains(spaceNormalized.substring(ws, we)))) && p < we) {
                    boolean allDigits = true;
                    for (int k = p; k < we; k++) {
                        char d = spaceNormalized.charAt(k);
                        if (d < '0' || d > '9') { allDigits = false; break; }
                    }
                    if (allDigits) {
                        if (out == null) out = new StringBuilder(len + 4);
                        out.append(spaceNormalized, copied, p).append(' ').append(spaceNormalized, p, we);
                        copied = we;
                    }
                }
            }
        }
        if (out == null) return spaceNormalized;
        if (copied < len) out.append(spaceNormalized, copied, len);
        return out.toString();
    }

    /** Single-pass ASCII fast-path normalizer + CJK/digit boundary splitter so "流浪地球2" matches "流浪地球.2.2023" and "GTA5" matches "GTA 5". */
    static String normalized(String text) {
        return normalizedWithCachedFold(text, null);
    }

    private static String normalizedWithCachedFold(String text, SearchCore.Result cachedOwner) {
        if (text == null || text.isEmpty()) return "";
        int len = text.length();
        boolean ascii = true;
        for (int i = 0; i < len; i++) {
            if (text.charAt(i) > 127) { ascii = false; break; }
        }
        if (ascii) {
            StringBuilder sb = new StringBuilder(len + 4);
            boolean needSpace = false;
            for (int i = 0; i < len; i++) {
                char c = text.charAt(i);
                if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                    if (needSpace && sb.length() > 0) sb.append(' ');
                    sb.append(c);
                    needSpace = false;
                } else if (c >= 'A' && c <= 'Z') {
                    if (needSpace && sb.length() > 0) sb.append(' ');
                    sb.append((char) (c + 32));
                    needSpace = false;
                } else {
                    needSpace = true;
                }
            }
            return splitGluedAsciiWordDigits(sb.toString());
        }
        String folded = cachedOwner != null ? cachedOwner.cachedFoldedTitle() : SearchCore.foldedText(text);
        int flen = folded.length();
        StringBuilder sb = new StringBuilder(flen + 4);
        boolean needSpace = false;
        int prevKind = 0; // 1 = CJK, 2 = non-CJK letter/digit
        for (int i = 0; i < flen; ) {
            int cp = folded.codePointAt(i);
            int charCount = Character.charCount(cp);
            int type = Character.getType(cp);
            boolean keep = Character.isLetterOrDigit(cp)
                || type == Character.NON_SPACING_MARK
                || type == Character.COMBINING_SPACING_MARK
                || type == Character.ENCLOSING_MARK;
            if (keep) {
                int curKind = isCjkCodePoint(cp) ? 1 : 2;
                if ((needSpace || (prevKind != 0 && curKind != prevKind && (type != Character.NON_SPACING_MARK && type != Character.COMBINING_SPACING_MARK && type != Character.ENCLOSING_MARK)))
                        && sb.length() > 0) {
                    sb.append(' ');
                }
                sb.appendCodePoint(cp);
                needSpace = false;
                prevKind = curKind;
            } else {
                needSpace = true;
                prevKind = 0;
            }
            i += charCount;
        }
        return splitGluedAsciiWordDigits(sb.toString());
    }
}
