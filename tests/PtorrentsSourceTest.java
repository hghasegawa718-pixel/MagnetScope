package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class PtorrentsSourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args)throws Exception {
        Path dir=Path.of(args[0]).resolve("ptorrents");
        List<String> requests=Collections.synchronizedList(new ArrayList<String>());
        PornXLabSource source=PornXLabSource.ptorrents(url->{
            requests.add(url);
            if(url.contains("/s.php?")){
                if(url.contains("search=teen"))return Files.readAllBytes(dir.resolve("search-teen.html"));
                if(url.contains("search=milf"))return Files.readAllBytes(dir.resolve("search-milf.html"));
                return Files.readAllBytes(dir.resolve("empty.html"));
            }
            int at=url.lastIndexOf('.');
            String id=url.substring(url.lastIndexOf('.',at-1)+1,at);
            Path torrent=dir.resolve("ptorrents-"+id+".torrent");
            if(!Files.isRegularFile(torrent))throw new IOException("unexpected URL "+url);
            return Files.readAllBytes(torrent);
        });
        check(source.id().equals("ptorrents"),"ptorrents has its own source id");
        List<SearchCore.Result> teen=source.search("teen",1);
        check(requests.get(0).equals("https://www.ptorrents.com/s.php?search=teen"),"search uses the legacy mirror domain");
        check(teen.size()>=8,"ptorrents yields real BTIH from published .torrent files");
        check(teen.stream().map(r->r.key).distinct().count()==teen.size(),"ptorrents BTIH are unique");
        check(teen.get(0).torrentUrl.startsWith("https://dl.pornxlab.com/bt/[pornxlab.com]."),"publisher .torrent direct link is retained");
        check(teen.stream().allMatch(r->r.sources.contains("PornXLab（ptorrents）")),"rows carry the mirror label");
        requests.clear();
        List<SearchCore.Result> milf=source.search("milf",1);
        check(milf.size()>=8,"second keyword also yields real BTIH");
        check(Collections.disjoint(keys(teen),keys(milf)),"keyword change returns disjoint BTIH");
        requests.clear();
        check(source.search("zzqqxxvv",1).isEmpty(),"unknown word returns no candidates");
        check(requests.equals(Collections.singletonList("https://www.ptorrents.com/s.php?search=zzqqxxvv")),"empty result fetches no torrent bytes");
    }
}
