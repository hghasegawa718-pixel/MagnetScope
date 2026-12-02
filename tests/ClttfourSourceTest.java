package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class ClttfourSourceTest {
    private static void check(boolean c,String d){if(!c)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static byte[] read(Path dir,String name)throws java.io.IOException{return Files.readAllBytes(dir.resolve(name));}
    private static Set<String> keys(List<SearchCore.Result> rows){Set<String> s=new HashSet<String>();for(SearchCore.Result r:rows)s.add(r.key);return s;}
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]); final List<String> urls=new ArrayList<String>();
        ClttfourSource source=new ClttfourSource(url->{urls.add(url);if(url.contains("_ctime_2"))return read(dir,"s1370-linux-p2.html");if(url.contains("centos"))return read(dir,"s1370-centos.html");return read(dir,"s1370-linux.html");});
        List<SearchCore.Result> linux=source.search("linux",1);
        check(linux.size()==10,"Clttfour search page yields ten real BTIH");
        check(linux.get(0).key.equals("urn:btih:33edf5ba26341d2b0ce22aa660544218fb338517"),"Clttfour keeps the published first linux BTIH");
        check(linux.get(0).page.contains("33edf5ba26341d2b0ce22aa660544218fb338517.html"),"Clttfour keeps the indexed detail URL");
        check(linux.get(0).sizeBytes>0 && linux.get(0).dateMs>0,"Clttfour preserves size and indexed date");
        check(urls.get(0).endsWith("/search/linux_ctime_1.html"),"Clttfour uses the real search route");
        List<SearchCore.Result> centos=source.search("centos",1);
        check(centos.size()==10,"Clttfour centos yields ten real BTIH");
        check(centos.get(0).key.equals("urn:btih:7ef88cd659a5f50f9b5a555b63ebd17bbef1085c"),"Clttfour keyword binding changes the first BTIH");
        check(Collections.disjoint(keys(linux),keys(centos)),"Clttfour linux and centos sets do not overlap");
        int before=urls.size();
        List<SearchCore.Result> p2=source.search("linux",2);
        check(p2.size()==10 && Collections.disjoint(keys(linux),keys(p2)),"Clttfour page two has new BTIH");
        check(urls.get(before).endsWith("/search/linux_ctime_2.html"),"Clttfour page two uses the indexed page route");
        check(source.supportsPagination(),"Clttfour declares pagination");
        try { new ClttfourSource(url->"<html>Just a moment...</html>".getBytes("UTF-8")).search("linux",1); throw new AssertionError("challenge accepted"); }
        catch(java.io.IOException expected){check(true,"Clttfour rejects a challenge page");}
    }
}
