package org.magnetscope.app;
import java.util.*;
public class UindexBridgeProbe {
 public static void main(String[] a) throws Exception {
  String b="http://127.0.0.1:8194";
  UindexSource s=new UindexSource(url -> new SolverBridge(b).get(url), true);
  long t=System.currentTimeMillis();
  List<SearchCore.Result> rows=s.search("ubuntu",1);
  System.out.println("rows="+rows.size()+" ms="+(System.currentTimeMillis()-t));
  if(!rows.isEmpty())System.out.println("first="+rows.get(0).title);
 }
}
