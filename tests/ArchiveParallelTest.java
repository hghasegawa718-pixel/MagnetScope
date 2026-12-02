package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public final class ArchiveParallelTest {
    private static void check(boolean b,String d){if(!b)throw new AssertionError(d);System.out.println("PASS "+d);}
    public static void main(String[]args)throws Exception {
        Path fixture=Path.of(args[0],"extra-archive-metadata.html");
        byte[] metadata=Files.readAllBytes(fixture);
        StringBuilder docs=new StringBuilder("[");
        for(int i=0;i<8;i++){if(i>0)docs.append(',');docs.append("{\"identifier\":\"item").append(i)
            .append("\",\"title\":\"Ubuntu item ").append(i).append("\"}");}
        docs.append(']');
        String search="{\"response\":{\"docs\":"+docs+"}}";
        AtomicInteger active=new AtomicInteger(),max=new AtomicInteger(),calls=new AtomicInteger();
        long started=System.currentTimeMillis();
        ArchiveSource source=new ArchiveSource(url->{
            if(url.contains("/advancedsearch.php"))return search.getBytes(StandardCharsets.UTF_8);
            calls.incrementAndGet();
            int now=active.incrementAndGet();
            max.accumulateAndGet(now,Math::max);
            try{Thread.sleep(300);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new java.io.InterruptedIOException("cancelled");}
            finally{active.decrementAndGet();}
            return metadata;
        });
        List<SearchCore.Result> rows=source.search("ubuntu",1);
        long elapsed=System.currentTimeMillis()-started;
        check(calls.get()==8,"one metadata request per archived item");
        check(!rows.isEmpty(),"parallel metadata still yields a real archive result");
        check(max.get()==8,"eight metadata requests run concurrently ("+max.get()+")");
        check(elapsed<1000,"archive latency is one metadata round, not two ("+elapsed+" ms)");
        check(rows.get(0).torrentUrl!=null&&rows.get(0).torrentUrl.startsWith("https://archive.org/download/"),
            "direct torrent link survives parallel parsing");
    }
}
