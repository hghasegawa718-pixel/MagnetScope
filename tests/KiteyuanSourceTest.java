package org.magnetscope.app;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
public final class KiteyuanSourceTest {
    private static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);System.out.println("PASS "+msg);}
    private static byte[] read(Path d,String n) throws java.io.IOException {return Files.readAllBytes(d.resolve(n));}
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]).resolve("kiteyuan");
        final String[] q={"ubuntu"};
        KiteyuanSource s=new KiteyuanSource((url,json,headers)->{
            if(url.endsWith("/captcha/init")) return read(dir,"captcha.json");
            check(headers.containsKey("X-Captcha-Token"),"captcha token is sent as a header");
            if(json.contains("debian")) return "<html>504</html>".getBytes("UTF-8");
            if(json.contains("linux")) {q[0]="linux";return read(dir,"search-linux.json");}
            q[0]="ubuntu";return read(dir,"search-ubuntu.json");
        });
        List<SearchCore.Result> a=s.search("ubuntu",1);
        check(a.size()==2,"ubuntu yields both published BTIH");
        check(a.get(0).key.matches("urn:btih:[a-f0-9]{40}"),"kiteyuan keeps a real BTIH");
        List<SearchCore.Result> b=s.search("linux",1);
        check(b.size()==1,"linux yields its own BTIH");
        Set<String> keys=new HashSet<String>();for(SearchCore.Result r:a)keys.add(r.key);
        check(!keys.contains(b.get(0).key),"keyword change returns a disjoint BTIH");
    }
}
