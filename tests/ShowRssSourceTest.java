package org.magnetscope.app;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
public final class ShowRssSourceTest {
  private static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);System.out.println("PASS "+msg);}
  private static byte[] read(Path d,String n) throws java.io.IOException{return Files.readAllBytes(d.resolve(n));}
  public static void main(String[] a) throws Exception{
    Path d=Path.of(a[0]).resolve("showrss");
    final String[] q={"simpsons"};
    ShowRssSource s=new ShowRssSource(url->{
      if(url.equals("https://showrss.info/browse")) return read(d,"browse.html");
      if(url.contains("/1151")) {q[0]="chernobyl";return read(d,"chernobyl.html");}
      return read(d,"simpsons.html");
    });
    List<SearchCore.Result> x=s.search("simpsons",1);
    check(x.size()>=50&&x.get(0).key.matches("urn:btih:[a-f0-9]{40}"),"simpsons timeline yields real BTIH");
    List<SearchCore.Result> y=s.search("chernobyl",1);
    check(y.size()>=5,"chernobyl timeline yields real BTIH");
    Set<String> keys=new HashSet<String>();for(SearchCore.Result r:x)keys.add(r.key);
    check(!keys.contains(y.get(0).key),"keyword change returns disjoint BTIH");
  }
}
