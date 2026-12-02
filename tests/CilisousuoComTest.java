package org.magnetscope.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public final class CilisousuoComTest {
    static Path fixtures;
    private static void check(boolean b,String d){if(!b)throw new AssertionError(d);System.out.println("PASS "+d);}
    private static byte[] read(String name)throws Exception{return Files.readAllBytes(fixtures.resolve(name));}
    public static void main(String[]args)throws Exception{
        fixtures=Path.of(args[0]);
        byte[] search=read("search-ubuntu.html"), first=read("detail-cFVm.html"), second=read("detail-dOso.html");
        List<String> urls=java.util.Collections.synchronizedList(new ArrayList<>());
        CilisousuoComSource source=new CilisousuoComSource(url->{
            urls.add(url);
            if(url.contains("/search?q="))return search;
            if(url.endsWith("/magnet/cFVm"))return first;
            if(url.endsWith("/magnet/dOso"))return second;
            throw new java.io.IOException("unexpected detail "+url);
        });
        List<SearchCore.Result> rows=source.search("ubuntu",1);
        check(rows.size()==2,"real search page plus two real detail pages yield two public results");
        check(rows.get(0).key.equals("urn:btih:e4be9e4db876e3e3179778b03e906297be5c8dbe"),"detail magnet supplies the published BTIH");
        check(rows.get(0).magnet.contains("dn=ubuntu-18.04-desktop-amd64.iso")&&rows.get(0).magnet.contains("tr="),"magnet title and trackers survive double decoding");
        check(rows.get(0).sizeBytes>0&&rows.get(1).sizeBytes>0,"search page size feeds sorting");
        check(urls.get(0).equals("https://www.cilisousuo.com/search?q=ubuntu")&&urls.size()==7,"one search plus at most six bounded details use the observed contract");
        CilisousuoComSource challenge=new CilisousuoComSource(url->"<html><head><title>Just a moment...</title></head></html>".getBytes(StandardCharsets.UTF_8));
        try{challenge.search("ubuntu",1);throw new AssertionError("challenge accepted");}catch(java.io.IOException expected){check(true,"challenge remains a source failure");}
    }
}
