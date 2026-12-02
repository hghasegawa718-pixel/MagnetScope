package org.magnetscope.app;

public final class SourcePolicyTest {
    private static void check(boolean b, String d){ if(!b) throw new AssertionError(d); System.out.println("PASS "+d); }
    public static void main(String[] args) {
        check(SourcePolicy.isMagnetEngine(new RutorSource()), "RUTOR stays as a public search engine");
        check(SourcePolicy.isMagnetEngine(new CiLiGeGeSource()), "CiLiGeGe stays as a public search engine");
        check(SourcePolicy.isMagnetEngine(new AniSourceSource()), "AniSource stays as a public search engine");
        check(SourcePolicy.isMagnetEngine(new AniRenaSource(SearchCore::get)), "AniRena stays as a public search engine");
        check(SourcePolicy.isMagnetEngine(new EztvxSource()), "EZTVx stays as a public search engine");
        check(SourcePolicy.isMagnetEngine(new YtsSource()), "YTS stays as a public search engine");
        check(SourcePolicy.isMagnetEngine(new ProjectJavSource()), "ProjectJav stays as a public search engine");
        check(SourcePolicy.isMagnetEngine(new IJavTorrentSource(url -> new byte[0], url -> new byte[0])), "iJavTorrent stays as a public search engine");
        check(SourcePolicy.isMagnetEngine(new U3C3Source()), "U3C3 stays as a public search engine");
        check(SourcePolicy.isMagnetEngine(new BitsearchApiSource()), "Bitsearch stays as a public search engine");
        check(SourcePolicy.isMagnetEngine(new NnmclubSource()), "NoNameClub remains switchable in the all-on preset");
        check(SourcePolicy.isMagnetEngine(new ByrutorSource()), "Byrutor remains switchable in the all-on preset");
        check(SourcePolicy.isMagnetEngine(new DmhySource()), "DMHY keyword magnet RSS stays as a public search source");
        check(SourcePolicy.isMagnetEngine(new FanhaolouSource()), "Fanhaolou remains switchable in the all-on preset");
        check(SourcePolicy.isMagnetEngine(new YihuagongSource()), "Yihuagong remains switchable in the all-on preset");
        check(SourcePolicy.isEnabled(new RutorSource(), null), "all-on preset enables sources without a stored preference");
        check(SourcePolicy.communityOnlyIds().size() == 4, "community-only ids are retained for legacy preference migration");
    }
}
