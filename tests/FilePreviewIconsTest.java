package org.magnetscope.app;

public final class FilePreviewIconsTest {
    private static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);System.out.println("PASS "+message);}
    public static void main(String[] args){
        String[] names={"movie.mkv","song.flac","book.pdf","cover.jpg","pack.zip","disc.iso","notes"};
        String[] glyphs={"🎬","🎵","📄","🖼","📦","💿","📎"};
        int[] colors={0xFF1565C0,0xFF8E24AA,0xFF0277BD,0xFF00897B,0xFFE65100,0xFF4338CA,0xFF6E7882};
        for(int i=0;i<names.length;i++){
            check(SearchCore.fileTypeGlyph(names[i]).equals(glyphs[i]),"file icon glyph for "+names[i]);
            check(SearchCore.fileTypeColor(names[i])==colors[i],"file icon color for "+names[i]);
            check((SearchCore.fileTypeColor(names[i])>>>24)==0xFF,"file icon color is opaque for "+names[i]);
        }
        java.util.LinkedHashSet<String> unique=new java.util.LinkedHashSet<String>();
        for(String g:glyphs)unique.add(g);
        check(unique.size()==glyphs.length,"every file category has a distinct icon");
    }
}
