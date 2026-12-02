package org.magnetscope.app;
import java.nio.file.*; import org.jsoup.*; import org.jsoup.nodes.*;
public final class PjDebug2 { public static void main(String[] a) throws Exception {
  String s=new String(Files.readAllBytes(Path.of(a[0])),"UTF-8"); Document d=Jsoup.parse(s);
  int n=0;
  for(Element e:d.select("a.magnet-click-track")){ n++; String h=e.attr("href"); if(!h.startsWith("magnet:")) System.out.println("HREF["+n+"]="+h.substring(0,Math.min(120,h.length()))); }
  System.out.println("total="+n);
}}
