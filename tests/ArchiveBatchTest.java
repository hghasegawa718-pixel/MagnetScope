package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public final class ArchiveBatchTest {
    private static void check(boolean b,String d){if(!b)throw new AssertionError(d);System.out.println("PASS "+d);}
    public static void main(String[]args)throws Exception{
        Path fixture=Path.of(args[0],"extra-archive-metadata.html");
        byte[] metadata=Files.readAllBytes(fixture);
        StringBuilder docs=new StringBuilder("[");
        for(int i=0;i<8;i++){if(i>0)docs.append(',');docs.append("{\"identifier\":\"item").append(i)
            .append("\",\"title\":\"Ubuntu item ").append(i).append("\"}");}
        docs.append(']');
        String search="{\"response\":{\"docs\":"+docs+"}}";
        AtomicInteger directCalls=new AtomicInteger(),batchCalls=new AtomicInteger();
        List<String> batchUrls=new ArrayList<>();
        ArchiveSource source=new ArchiveSource(
            url->{directCalls.incrementAndGet();if(url.contains("advancedsearch.php"))return search.getBytes(StandardCharsets.UTF_8);throw new AssertionError("single metadata call in batch mode: "+url);},
            urls->{batchCalls.incrementAndGet();batchUrls.addAll(urls);
                List<byte[]> out=new ArrayList<>();for(int i=0;i<urls.size();i++)out.add(metadata);return out;});
        List<SearchCore.Result> rows=source.search("ubuntu",1);
        check(batchCalls.get()==1,"one batch round trip for all metadata pages");
        check(directCalls.get()==1,"only the search page uses the single fetcher");
        check(batchUrls.size()==8,"batch receives eight metadata URLs");
        check(batchUrls.get(0).startsWith("https://archive.org/metadata/item0"),"batch URLs keep archive metadata contract");
        check(!rows.isEmpty(),"batch metadata yields real archive results");
        check(rows.get(0).torrentUrl!=null&&rows.get(0).torrentUrl.startsWith("https://archive.org/download/"),
            "direct torrent link survives batch parsing");
    }
}
