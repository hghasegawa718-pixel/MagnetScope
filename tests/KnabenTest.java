package org.magnetscope.app;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class KnabenTest {
    static int checks=0;
    static void ok(boolean value,String label){checks++;if(!value)throw new AssertionError(label);System.out.println("PASS "+label);}
    public static void main(String[] args)throws Exception {
        Path fixtures=Path.of(args[0]);
        String positive=Files.readString(fixtures.resolve("F004-2.html"));
        String empty=Files.readString(fixtures.resolve("F004-3.html"));
        String challenge=Files.readString(fixtures.resolve("F004-0.html"));
        List<SearchCore.Result> result=KnabenSource.parse(positive,"https://knaben.org/search/debian/0/1/seeders");
        ok(result.size()==49,"real 50-row page yields 49 distinct hashes");
        ok(result.stream().anyMatch(r->r.title.equals("debian-12.1.0-amd64-DVD-1.iso")&&r.key.endsWith("a06fc991462490c8e941c65c760ffc9f0c9a7ab0")),"actual ISO title matches its info hash");
        ok(result.get(0).note.contains("非本机实测")&&result.get(0).note.contains("做种 11"),"site seeder report is explicitly not a local test");
        ok(result.get(0).dateMs==SearchCore.parseDateIso("2025-02-18"),"published date column feeds time sorting");
        SearchCore.Result duplicate=result.stream().filter(r->r.key.endsWith("9aee1886aa248ac833bad1c67e0c0c24cf15ac42")).findFirst().orElseThrow();
        ok(duplicate.magnet.contains("vito-tracker")&&duplicate.magnet.contains("p4p.arenabg"),"duplicate upstream rows retain both tracker sets");
        ok(KnabenSource.parse(empty,"https://knaben.org/").isEmpty(),"actual zero-result table returns empty");
        try{KnabenSource.parse(challenge,"https://knaben.org/");throw new AssertionError("challenge accepted");}catch(IOException e){ok(true,"actual 403 challenge body cannot be treated as empty");}
        String corrupted=positive.replace("urn:btih:","urn:bad:");
        try{KnabenSource.parse(corrupted,"https://knaben.org/");throw new AssertionError("corrupt accepted");}catch(IOException e){ok(true,"nonempty malformed rows cannot be treated as empty");}
        List<String> urls=new ArrayList<>();
        KnabenSource fake=new KnabenSource(url->{urls.add(url);return empty.getBytes(StandardCharsets.UTF_8);});
        fake.search("维基 百科/ABC?",2);
        ok(urls.get(0).equals("https://knaben.org/search/%E7%BB%B4%E5%9F%BA%20%E7%99%BE%E7%A7%91%2FABC%3F/0/2/seeders"),"Unicode, spaces and path characters encoded; page 2 preserved");
        try{fake.search("x",0);throw new AssertionError("zero page accepted");}catch(IllegalArgumentException e){ok(urls.size()==1,"invalid page rejected before fetch");}
        KnabenSource interrupted=new KnabenSource(url->{throw new InterruptedIOException("cancelled");});
        try{interrupted.search("x",1);throw new AssertionError("cancellation hidden");}catch(InterruptedIOException e){ok(true,"cancellation propagates without fallback");}
        System.out.println("ALL "+checks+" KNABEN CHECKS PASSED");
    }
}
