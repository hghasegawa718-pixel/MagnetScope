package org.magnetscope.app;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
public final class CometStremioTest {
    private static void check(boolean ok, String msg) { if(!ok) throw new AssertionError(msg); System.out.println("PASS "+msg); }
    private static byte[] read(Path d,String n) throws java.io.IOException { return Files.readAllBytes(d.resolve(n)); }
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]).resolve("comet-stremio");
        String[][] cases={{"comet_feels","Comet（影视）","https://comet.feels.legal","streams-comet.json"},
                          {"comet_weebs","Comet for Weebs","https://cometfortheweebs.midnightignite.me","streams-weebs.json"}};
        for(String[] c:cases){
            TorrentioSource s=new TorrentioSource(new String[]{c[2]},c[1],c[0],url->{
                if(url.contains("suggestion")) return read(dir,"suggest-sintel.json");
                return read(dir,c[3]);
            });
            List<SearchCore.Result> rows=s.search("sintel",1);
            check(s.id().equals(c[0]) && s.label().equals(c[1]),c[0]+" keeps independent id and label");
            check(rows.size()>=50,c[0]+" yields the published stream set");
            check(rows.get(0).key.matches("urn:btih:[a-f0-9]{40}"),c[0]+" keeps a real BTIH");
            check(rows.get(0).magnet.contains("magnet:?xt=urn:btih:"),c[0]+" exposes a magnet");
        }
    }
}
