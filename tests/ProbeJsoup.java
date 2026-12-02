import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import java.nio.file.*;
public class ProbeJsoup { public static void main(String[] a)throws Exception{
 String h=new String(Files.readAllBytes(Paths.get(a[0])),"UTF-8");
 Document d=Jsoup.parse(h,a[1]);
 System.out.println("select="+d.select("a[href^=/ep/]").size()+" epinfo="+d.select("a.epinfo").size());
 int n=0;for(Element e:d.select("a[href^=/ep/]")){if(n++<3)System.out.println(e.absUrl("href"));}
}}
