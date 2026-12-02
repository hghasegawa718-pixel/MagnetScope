package org.magnetscope.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class PublicApiCandidatesTest {
    private static void check(boolean b, String d) { if(!b)throw new AssertionError(d);System.out.println("PASS "+d); }
    private static String read(Path dir,String rel) throws Exception {
        return new String(Files.readAllBytes(dir.resolve(rel)),StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path fx = Path.of(args[0]);
        // ---- nekoBT ----
        final List<String> nekoUrls = new ArrayList<>();
        String neko1 = read(fx,"nekobt/page1.json"), neko2 = read(fx,"nekobt/page2.json"), nekoEmpty = read(fx,"nekobt/empty.json");
        NekoBtSource neko = new NekoBtSource(url->{nekoUrls.add(url);return neko1.getBytes(StandardCharsets.UTF_8);});
        check(neko.id().equals("nekobt") && neko.label().equals("nekoBT"), "nekoBT identity");
        List<SearchCore.Result> nr = neko.search("Frieren",1);
        check(nekoUrls.get(0).equals("https://nekobt.to/api/v1/torrents/search?query=Frieren&limit=20&offset=0"),"nekoBT page-one URL uses query and offset");
        check(nr.size()==20,"nekoBT page one yields 20 real rows");
        check(nr.get(0).magnet.contains("xt=urn:btih:") && nr.get(0).sizeBytes>0 && nr.get(0).seeders>=0,"nekoBT parses magnet, size and seeders from string fields");
        check(nr.get(0).dateMs>0,"nekoBT parses uploaded_at");
        check(nr.get(0).page.contains("/torrents/"),"nekoBT detail URL from id");
        NekoBtSource nekoP2 = new NekoBtSource(url->{nekoUrls.add(url);return neko2.getBytes(StandardCharsets.UTF_8);});
        List<SearchCore.Result> nr2 = nekoP2.search("Frieren",2);
        check(nekoUrls.get(1).contains("offset=20"),"nekoBT page two uses offset 20");
        Set<String> nk1=new HashSet<>();for(SearchCore.Result r:nr)nk1.add(r.key);
        int no=0;for(SearchCore.Result r:nr2)if(nk1.contains(r.key))no++;
        check(no==0,"nekoBT page two has no hash overlap");
        NekoBtSource nekoEmptySource = new NekoBtSource(url->nekoEmpty.getBytes(StandardCharsets.UTF_8));
        check(nekoEmptySource.search("ubuntu",1).isEmpty(),"nekoBT empty query returns no rows");

        // ---- Aniraws ----
        final List<String> aniUrls = new ArrayList<>();
        String ani1 = read(fx,"aniraws/page1-l20.json"), ani2 = read(fx,"aniraws/page2-l20.json");
        AnirawsSource ani = new AnirawsSource(url->{aniUrls.add(url);
            return (url.contains("after_id=")?ani2:ani1).getBytes(StandardCharsets.UTF_8);});
        check(ani.id().equals("aniraws") && ani.label().equals("Aniraws"),"Aniraws identity");
        List<SearchCore.Result> ar = ani.search("Frieren",1);
        check(aniUrls.get(0).equals("https://aniraws.org/api/v1/feed?q=Frieren&limit=20"),"Aniraws page-one URL");
        check(ar.size()==20,"Aniraws page one yields 20 rows");
        check(ar.get(0).magnet.contains("xt=urn:btih:") && ar.get(0).sizeBytes>0 && ar.get(0).seeders>=0,"Aniraws top-level fields parsed");
        check(ar.get(0).dateMs>0,"Aniraws timestamp converted to millis");
        List<SearchCore.Result> ar2 = ani.search("Frieren",2);
        check(aniUrls.get(1).contains("&after_id="),"Aniraws page two uses after_id cursor");
        Set<String> ak=new HashSet<>();for(SearchCore.Result r:ar)ak.add(r.key);
        int ao=0;for(SearchCore.Result r:ar2)if(ak.contains(r.key))ao++;
        check(ao==0,"Aniraws after_id page has no hash overlap");
        try { ani.search("",1); throw new AssertionError("empty accepted"); }
        catch(IllegalArgumentException expected){ check(true,"Aniraws rejects empty query"); }

        // ---- Zamunda ----
        final List<String> zamUrls = new ArrayList<>();
        String zam1 = read(fx,"zamunda/page1-l20.json"), zam2 = read(fx,"zamunda/page2-l20.json");
        ZamundaSource zam = new ZamundaSource(url->{zamUrls.add(url);
            return (url.contains("offset=20")?zam2:zam1).getBytes(StandardCharsets.UTF_8);});
        check(zam.id().equals("zamunda") && zam.label().equals("Zamunda LIFE"),"Zamunda identity");
        List<SearchCore.Result> zr = zam.search("ubuntu",1);
        check(zamUrls.get(0).equals("https://zamunda.life/api/torrents?q=ubuntu&limit=20&offset=0"),"Zamunda page-one URL uses q not search");
        check(!zr.isEmpty(),"Zamunda keyword guard keeps matching rows");
        for(SearchCore.Result r:zr) check(r.title.toLowerCase().contains("ubuntu"),"Zamunda title carries every keyword");
        List<SearchCore.Result> zr2 = zam.search("ubuntu",2);
        check(zamUrls.get(1).contains("offset=20"),"Zamunda page two uses offset 20");
        Set<String> zk=new HashSet<>();for(SearchCore.Result r:zr)zk.add(r.key);
        int zo=0;for(SearchCore.Result r:zr2)if(zk.contains(r.key))zo++;
        check(zo==0,"Zamunda page two has no hash overlap");
        check(zr.get(0).note.contains("Zamunda LIFE"),"Zamunda note states source");
    }
}
