package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class FilePiratesApiSourceTest {
    private static void check(boolean c, String d) { if(!c) throw new AssertionError(d); System.out.println("PASS "+d); }
    private static byte[] read(Path dir,String name) throws java.io.IOException { return Files.readAllBytes(dir.resolve(name)); }
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]); final List<String> urls=new ArrayList<String>();
        FilePiratesApiSource source=new FilePiratesApiSource(url->{urls.add(url);if(url.contains("q=centos"))return read(dir,"s1211-centos.json");return read(dir,"s1211-linux.json");});
        List<SearchCore.Result> linux=source.search("linux",1);
        check(linux.size()==25,"FilePirates SSE yields twenty-five torrent results");
        check(linux.get(0).key.equals("urn:btih:7d67fda84cf144cfb643395dcc1768fdcf6b7046"),"FilePirates keeps the published first linux BTIH");
        check(linux.get(0).magnet.startsWith("magnet:?xt=urn:btih:7d67fda84cf144cfb643395dcc1768fdcf6b7046"),"FilePirates uses the published magnet");
        check(linux.get(0).sizeBytes>0 && linux.get(0).seeders>=0 && linux.get(0).dateMs>0,"FilePirates preserves size, seeders and date");
        check(urls.get(0).equals("https://filepirates.com/api/stream?q=linux"),"FilePirates uses the real SSE route");
        List<SearchCore.Result> centos=source.search("centos",1);
        check(centos.size()==25,"FilePirates centos yields twenty-five torrent results");
        check(centos.get(0).key.equals("urn:btih:1354ac45bfb3e644a04d69cc519e83283bd3ac6a"),"FilePirates keyword binding changes the first BTIH");
        check(Collections.disjoint(keys(linux),keys(centos)),"FilePirates linux and centos sets do not overlap");
        check(!source.supportsPagination(),"FilePirates stream is not paginated by the app");
        try { new FilePiratesApiSource(url->"data: {\"foo\":1}\n".getBytes("UTF-8")).search("linux",1); throw new AssertionError("empty stream accepted"); }
        catch(java.io.IOException expected){check(true,"FilePirates rejects a stream without BTIH");}
    }
}
