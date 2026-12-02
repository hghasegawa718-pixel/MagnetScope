package org.magnetscope.app;
import java.nio.file.*; import java.util.regex.*; import org.jsoup.*; import org.jsoup.nodes.*;
public final class PjDebug4 { public static void main(String[] a) throws Exception {
  String s=new String(Files.readAllBytes(Path.of(a[0])),"UTF-8"); Document d=Jsoup.parse(s,a[1]);
  Pattern B=Pattern.compile("(?i)xt=urn:btih:([a-f0-9]{40})");
  int noMagnet=0,noHash=0,noName=0,ok=0; java.util.Set<String> keys=new java.util.HashSet<>();
  for(Element item:d.select("div.video-item")){
    Element m=item.selectFirst("a.magnet-click-track");
    if(m==null||!m.attr("href").startsWith("magnet:")){noMagnet++;continue;}
    String h=ProjectJavSource.unescape(m.attr("href")); Matcher mm=B.matcher(h);
    if(!mm.find()){noHash++;continue;}
    Element n=item.selectFirst("div.name a[href^=/movie/]");
    String t=n==null?"":n.text().trim();
    if(t.isEmpty()){noName++; System.out.println("NONAME hash="+mm.group(1)); continue;}
    ok++; keys.add(mm.group(1));
  }
  System.out.println("noMagnet="+noMagnet+" noHash="+noHash+" noName="+noName+" ok="+ok+" unique="+keys.size());
}}
