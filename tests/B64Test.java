package org.magnetscope.app;

import java.nio.charset.StandardCharsets;

public final class B64Test {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    public static void main(String[] args) {
        byte[] ubuntu = "ubuntu".getBytes(StandardCharsets.UTF_8);
        check(B64.urlEncodeNoPad(ubuntu).equals("dWJ1bnR1"), "B64 url encoder matches the published Sobt token");
        check(B64.standardEncode("f".getBytes(StandardCharsets.UTF_8)).equals("Zg=="), "B64 standard encoder pads correctly");
        check(new String(B64.decode("dWJ1bnR1"), StandardCharsets.UTF_8).equals("ubuntu"), "B64 decodes url-safe payload");
        check(new String(B64.decode("eyJleHAiOjF9"), StandardCharsets.UTF_8).equals("{\"exp\":1}"), "B64 decodes a JWT-shaped payload");
        boolean rejected = false;
        try { B64.decode("not*base64"); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "B64 rejects invalid characters");
    }
}
