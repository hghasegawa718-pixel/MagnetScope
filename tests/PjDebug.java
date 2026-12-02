package org.magnetscope.app;
import java.nio.file.*; import org.jsoup.*; import org.jsoup.nodes.*;
public final class PjDebug { public static void main(String[] a) throws Exception {
  String s=new String(Files.readAllBytes(Path.of(a[0])),"UTF-8"); Document d=Jsoup.parse(s);
  int withMagnet=0, withName=0, both=0;
  for(Element item:d.select("div.video-item")){
    Element m=item.selectFirst("a.magnet-click-track[href^=magnet:]");
    Element n=item.selectFirst("div.name a[href^=/movie/]");
    if(m!=null)withMagnet++; if(n!=null)withName++; if(m!=null&&n!=null)both++;
    if(m!=null&&n==null)System.out.println("NO_NAME: "+item.text().substring(0,Math.min(120,item.text().length())));
  }
  System.out.println("items="+d.select("div.video-item").size()+" magnet="+withMagnet+" name="+withName+" both="+both);
}}
