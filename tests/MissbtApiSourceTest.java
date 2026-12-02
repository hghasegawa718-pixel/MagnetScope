package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class MissbtApiSourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static byte[] read(Path dir,String name)throws java.io.IOException{return Files.readAllBytes(dir.resolve(name));}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]); final List<String> urls=new ArrayList<String>();
        MissbtApiSource source=new MissbtApiSource(url->{urls.add(url);if(url.contains("page=2"))return read(dir,"s1238-ubuntu-p2.json");if(url.contains("q=debian"))return read(dir,"s1238-debian.json");return read(dir,"s1238-ubuntu.json");});
        List<SearchCore.Result> ubuntu=source.search("ubuntu",1);
        check(ubuntu.size()==20,"MissBT API yields twenty real results");
        check(ubuntu.get(0).key.equals("urn:btih:8e0c682f23e523e3dc948f0b0266caab9998ae10"),"MissBT keeps the published first ubuntu BTIH");
        check(ubuntu.get(0).magnet.contains("tracker.opentrackr.org"),"MissBT preserves the publisher magnet with trackers");
        check(ubuntu.get(0).sizeBytes>0 && ubuntu.get(0).seeders>=0 && ubuntu.get(0).dateMs>0,"MissBT preserves size, seeders and date");
        check(urls.get(0).contains("limit=20&sort=relevance&lang=en"),"MissBT uses the documented API parameters");
        List<SearchCore.Result> debian=source.search("debian",1);
        check(debian.size()==20,"MissBT debian yields twenty real results");
        check(debian.get(0).key.equals("urn:btih:0195b3c183e42cbb482eed2f56c3a97a1dcb072f"),"MissBT keyword binding changes the first BTIH");
        check(Collections.disjoint(keys(ubuntu),keys(debian)),"MissBT ubuntu and debian sets do not overlap");
        int before=urls.size();
        List<SearchCore.Result> p2=source.search("ubuntu",2);
        check(p2.size()==20 && Collections.disjoint(keys(ubuntu),keys(p2)),"MissBT page two has new BTIH");
        check(urls.get(before).contains("page=2"),"MissBT page two uses the API page parameter");
        check(source.supportsPagination(),"MissBT declares pagination");
        try { new MissbtApiSource(url->"{\"error\":\"blocked\"}".getBytes("UTF-8")).search("ubuntu",1); throw new AssertionError("missing results accepted"); }
        catch(java.io.IOException expected){check(true,"MissBT rejects a response without results");}
    }
}
