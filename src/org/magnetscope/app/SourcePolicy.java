package org.magnetscope.app;

import android.content.SharedPreferences;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** Source enablement policy: all registered sources are on by default. */
public final class SourcePolicy {
    private SourcePolicy() {}

    private static final Set<String> COMMUNITY_ONLY_IDS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
        "nnmclub", "byrutor", "fanhaolou", "yihuagong"
    )));

    public static boolean isMagnetEngine(SearchCore.Source source) { return source != null; }
    public static Set<String> communityOnlyIds() { return COMMUNITY_ONLY_IDS; }

    /** The all-on preset enables all runnable sources; catalog-only/unverified entries never participate. */
    public static boolean isEnabled(SearchCore.Source source, SharedPreferences prefs) {
        if (source == null || !isMagnetEngine(source) || !source.isRunnable()) return false;
        if (prefs == null || prefs.getBoolean("allSourcesOn", true)) return true;
        return prefs.getBoolean("source." + source.id(), source.enabledByDefault());
    }
}
