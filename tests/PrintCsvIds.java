package org.magnetscope.app;
import java.nio.file.*;
public final class PrintCsvIds {
  public static void main(String[] a) throws Exception {
    String json=new String(Files.readAllBytes(Path.of(a[0])),"UTF-8");
    int n=0;
    for(CsvSiteRegistry.Entry e:CsvSiteRegistry.load(json)) if(e.ready()){
      CsvSiteRegistry.RegisteredSource s=new CsvSiteRegistry.RegisteredSource(e);System.out.println(e.id+" -> "+s.id()+" | label="+s.label()+" | default="+s.enabledByDefault());n++;
    }
    System.out.println("READY="+n);
  }
}
