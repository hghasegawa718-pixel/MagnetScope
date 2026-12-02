package org.magnetscope.app;
import java.nio.file.*; import org.jsoup.*; import org.jsoup.nodes.*;
public final class PjDebug3 { public static void main(String[] a) throws Exception {
  String s=new String(Files.readAllBytes(Path.of(a[0])),"UTF-8"); Document d=Jsoup.parse(s);
  int in=0,out=0;
  for(Element e:d.select("a.magnet-click-track")){ if(e.closest("div.video-item")!=null)in++; else {out++; System.out.println("OUTSIDE parent="+e.parent().className()+" href="+e.attr("href").substring(0,60));} }
  System.out.println("in="+in+" out="+out);
}}
