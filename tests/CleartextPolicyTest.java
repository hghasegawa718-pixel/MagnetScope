package org.magnetscope.app;

import java.io.IOException;

/** The HTTP exception is host-exact: it cannot be inherited by other hosts or subdomains. */
public final class CleartextPolicyTest {
    private static void check(boolean value,String label){
        if(!value)throw new AssertionError(label);
        System.out.println("PASS "+label);
    }
    public static void main(String[] args)throws Exception {
        check(SearchCore.cleartextAllowed("eclso.fun"),"published HTTP-only host is allowed");
        check(SearchCore.cleartextAllowed("ECLSO.FUN"),"host comparison is case-insensitive");
        check(!SearchCore.cleartextAllowed("www.eclso.fun"),"subdomains are not allowed");
        check(!SearchCore.cleartextAllowed("eclso.fun.example.com"),"suffix lookalikes are not allowed");
        check(!SearchCore.cleartextAllowed("example.com"),"ordinary hosts stay HTTPS only");
        try{
            SearchCore.get("http://example.com/cleartext-policy-probe");
            throw new AssertionError("non-allowlisted HTTP request succeeded");
        }catch(IOException expected){
            check(expected.getMessage().contains("HTTPS"),"non-allowlisted HTTP is rejected before any connection");
        }
    }
}
