package org.magnetscope.app;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class RotationTest {
 static int checks=0;
 static void ok(boolean value,String label){checks++;if(!value)throw new AssertionError(label);System.out.println("PASS "+label);}
 public static void main(String[] args)throws Exception {
  Path root=Path.of(args[0]);
  String release=Files.readString(root.resolve("A007-31.html"));
  RotationSource.Config config=RotationSource.parseConfig(release);
  ok(config.origin(1793692109000L).equals("https://lg713kti.3030117.xyz"),"original release data reproduces recorded first dynamic URL exactly");
  ok(!config.origin(1793692109000L).equals(config.origin(1793692109000L+1800000L)),"rotation changes on the next recorded half-hour slot");
  List<SearchCore.Result> blender=RotationSource.parse(Files.readString(root.resolve("A010-0.html")),"https://lg713kti.3030117.xyz/search?q=Blender");
  ok(blender.size()==20,"actual Blender result page yields 20 hash rows");
  ok(blender.get(0).key.endsWith("31302d16b2ece927f47e3eba2847d5d9d502e864")&&!blender.get(0).title.contains("【影视】"),"hash/title pairing preserved while category decoration is removed");
  ok(blender.get(0).note.contains("站点报告大小：2.7 GB")&&blender.get(0).note.contains("未测做种状态"),"reported size never becomes a claimed download test");
  ok(blender.get(0).dateMs==SearchCore.parseDateIso("2021-11-04"),"published added date instead of latest download");
  List<SearchCore.Result> wiki=RotationSource.parse(Files.readString(root.resolve("A010-8.html")),"https://example.test/");
  ok(wiki.size()==5,"actual Chinese Wikipedia query fixture yields 5 results");
  ok(RotationSource.parse(Files.readString(root.resolve("A011-2.html")),"https://example.test/").size()==20,"actual second-page fixture yields 20 results");
  ok(RotationSource.parse(Files.readString(root.resolve("A011-3.html")),"https://example.test/").isEmpty(),"actual zero-count source response is recognized as empty");
  String detail=Files.readString(root.resolve("A011-0.html"));
  org.jsoup.nodes.Element magnet=org.jsoup.Jsoup.parse(detail).selectFirst("a[href^=magnet:]");
  ok(magnet!=null&&SearchCore.identity(SearchCore.normalizeMagnet(magnet.attr("href"))).equals(blender.get(0).key),"actual detail magnet confirms result URL hash is the BTIH");
  try{RotationSource.parse(Files.readString(root.resolve("F004-0.html")),"https://example.test/");throw new AssertionError("challenge accepted");}catch(IOException e){ok(true,"challenge response is not treated as an empty page");}
  try{RotationSource.parseConfig("<script>const CONFIG={domains:[\"abc.xyz\"],intervalMinutes:0,codeLength:8,salt:\"x\"};</script>");throw new AssertionError("bad config accepted");}catch(IOException e){ok(true,"invalid published interval is rejected instead of silently inventing a value");}
  List<String> calls=new ArrayList<>();List<Long> times=new ArrayList<>();
  RotationSource limited=new RotationSource(url->{calls.add(url);times.add(System.nanoTime());if(calls.size()==1)return release.getBytes(StandardCharsets.UTF_8);throw new IOException("HTTP 429");},()->1793692109000L);
  try{limited.search("维基百科",1);throw new AssertionError("429 hidden");}catch(IOException e){ok(e.getMessage().equals("HTTP 429")&&calls.size()==2,"429 terminates source without attempting another mirror");}
  ok(times.get(1)-times.get(0)>=1990000000L,"public-source requests are spaced by at least two seconds");
  ok(calls.get(1).equals("https://lg713kti.3030117.xyz/search?q=%E7%BB%B4%E5%9F%BA%E7%99%BE%E7%A7%91"),"actual public config and encoded Chinese query compose the source contract");
  int[] retries={0};
  RotationSource flaky=new RotationSource(url->{
    if(url.contains("xn--tfr402b76o.com"))return release.getBytes(StandardCharsets.UTF_8);
    if(++retries[0]==1)throw new IOException("HTTP 503");
    return Files.readAllBytes(root.resolve("A010-0.html"));
  },()->1793692109000L);
  ok(flaky.search("Blender",1).size()==20&&retries[0]==2,"one transient HTTP 503 search response is retried once");
  Thread.currentThread().interrupt();
  try{limited.search("x",2);throw new AssertionError("cancellation ignored");}catch(InterruptedIOException e){ok(calls.size()==2,"cancelled request does not perform another network call");}finally{Thread.interrupted();}
  System.out.println("ALL "+checks+" ROTATION CHECKS PASSED");
 }
}
