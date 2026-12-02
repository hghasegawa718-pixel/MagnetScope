package org.magnetscope.app;
import java.nio.file.*;
import java.util.List;
public final class EpubLibreSourceTest {
  private static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);System.out.println("PASS "+msg);}
  public static void main(String[] a) throws Exception{
    final Path d=Path.of(a[0]).resolve("epublibre");
    final String token="fixture-token";
    final String[] urls={""};
    EpubLibreSource s=new EpubLibreSource(new EpubLibreSource.Fetcher(){
      public byte[] get(String url) throws java.io.IOException{
        urls[0]=url;
        if(url.startsWith("https://epublibre.org/libro/detalle/")) return Files.readAllBytes(d.resolve("detail.html"));
        return ("<form><input type=\"hidden\" name=\"csrf_test_name\" value=\""+token+"\"></form>").getBytes("UTF-8");
      }
      public byte[] post(String url,String form) throws java.io.IOException{
        if(!form.contains("csrf_test_name=fixture-token")) throw new java.io.IOException("CSRF token not forwarded");
        if(!form.contains("bus=Tolkien")) throw new java.io.IOException("keyword not in form");
        return Files.readAllBytes(d.resolve("search.html"));
      }
    });
    List<SearchCore.Result> rows=s.search("Tolkien",1);
    check(rows.size()>=1 && rows.get(0).key.matches("urn:btih:[a-f0-9]{40}"),"epublibre CSRF search yields real BTIH");
    check(urls[0].contains("/libro/detalle/"),"epublibre detail pages were fetched");
  }
}
