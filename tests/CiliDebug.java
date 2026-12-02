package org.magnetscope.app;
import java.nio.file.*;
public final class CiliDebug { public static void main(String[] a)throws Exception{ String s=new String(Files.readAllBytes(Path.of(a[0],"csv-sites-20261125","ciligege1-p1.html")),"UTF-8"); for(SearchCore.Result r:CiligegeMirrorSource.parse(s,"https://www.ciligege1.com/search/ubuntu/1")){System.out.println(r.key+" size="+r.sizeBytes+" date="+r.dateMs+" note="+r.note);break;} } }
