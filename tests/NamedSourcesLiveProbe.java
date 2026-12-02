package org.magnetscope.app;

import java.io.IOException;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** Explicit bounded desktop probe; not part of offline tests or Android proof. */
public final class NamedSourcesLiveProbe {
    static Path output;
    static int requests;
    static final JSONArray network = new JSONArray();
    static byte[] fetch(String url) throws IOException {
        if (requests >= 8) throw new IOException("Probe request bound reached");
        int ordinal=++requests;
        JSONObject record=new JSONObject().put("ordinal",ordinal).put("url",url).put("started_epoch_ms",System.currentTimeMillis());
        network.put(record);
        try {
            byte[] bytes=SearchCore.get(url);
            Path file=output.resolve("response-"+ordinal+".private.html");
            Files.write(file,bytes,StandardOpenOption.CREATE_NEW);
            MessageDigest sha=MessageDigest.getInstance("SHA-256");
            StringBuilder hex=new StringBuilder();for(byte b:sha.digest(bytes))hex.append(String.format(Locale.ROOT,"%02x",b&255));
            record.put("completed",true).put("bytes",bytes.length).put("sha256",hex.toString());
            return bytes;
        } catch(Exception error) {
            record.put("completed",false).put("error_type",error.getClass().getSimpleName());
            if(error instanceof IOException)throw (IOException)error;
            throw new IOException(error);
        }
    }
    public static void main(String[] args) throws Exception {
        output=Paths.get(args[0]);Files.createDirectory(output);
        Files.write(output.resolve("issued.json"),new JSONObject().put("epoch_ms",System.currentTimeMillis()).put("max_requests",8).put("no_retry",true).toString().getBytes(StandardCharsets.UTF_8),StandardOpenOption.CREATE_NEW);
        JSONArray cases=new JSONArray();boolean passed=true;
        for(SearchCore.Source source:Arrays.asList(new FanhaolouSource(NamedSourcesLiveProbe::fetch),new YihuagongSource(NamedSourcesLiveProbe::fetch,System::currentTimeMillis))) {
            JSONObject item=new JSONObject().put("source",source.id());cases.put(item);
            try {
                List<SearchCore.Result> rows=source.search("Big Buck Bunny",1);
                item.put("positive_count",rows.size());
                if(rows.isEmpty())throw new IOException("Expected known query returned no results");
                List<SearchCore.Result> empty=source.search("qzvnmwplkjhgfdsa",1);
                item.put("empty_count",empty.size()).put("passed",empty.isEmpty());
                if(!empty.isEmpty())passed=false;
            } catch(Exception error) {
                item.put("passed",false).put("error_type",error.getClass().getSimpleName()).put("message",String.valueOf(error.getMessage()));passed=false;
            }
        }
        JSONObject result=new JSONObject().put("all_passed",passed).put("cases",cases).put("requests",requests).put("network",network)
            .put("scope","Desktop JVM production adapters over normal HTTPS; not Android TLS/UI or content-download evidence.");
        Files.write(output.resolve("result.private.json"),result.toString(2).getBytes(StandardCharsets.UTF_8),StandardOpenOption.CREATE_NEW);
        System.out.println(new JSONObject().put("all_passed",passed).put("cases",cases).put("requests",requests).toString());
        if(!passed)System.exit(2);
    }
}
