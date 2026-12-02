package org.magnetscope.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class ShizaProjectSourceTest {
    private static int checks=0;
    private static void check(boolean condition,String description){
        if(!condition)throw new AssertionError(description);
        checks++;System.out.println("PASS "+description);
    }
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]);
        String page=new String(Files.readAllBytes(dir.resolve("page1.json")),"UTF-8");
        String empty=new String(Files.readAllBytes(dir.resolve("empty.json")),"UTF-8");
        List<SearchCore.Result> rows=ShizaProjectSource.parse(page);
        check(rows.size()==11,"live GraphQL fixture yields eleven real torrents");
        check(rows.get(0).title.contains("One Piece"),"release title is preserved");
        check(rows.get(0).sizeBytes==828180649L,"publisher byte size is parsed");
        check(rows.get(0).seeders==0,"publisher seeder count is preserved");
        check(rows.get(0).dateMs>0,"ISO publication time is parsed");
        check(rows.get(0).torrentUrl!=null&&rows.get(0).torrentUrl.startsWith("https://"),"direct .torrent URL is retained");
        check(rows.get(0).key.matches("urn:btih:[a-f0-9]{40}"),"magnet normalizes to 40-hex BTIH");
        check(ShizaProjectSource.parse(empty).isEmpty(),"empty GraphQL response yields no rows");
        String url=ShizaProjectSource.buildUrl("One Piece S01E02");
        check(url.contains("shizaproject.com/graphql")&&url.contains("variables="),"GraphQL URL contains encoded variables");
        check(url.contains("One%20Piece"),"season and episode suffix is removed from query");
        System.out.println("CHECKS "+checks);
    }
}
