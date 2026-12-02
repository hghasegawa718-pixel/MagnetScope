package org.magnetscope.app;

public final class BridgeDetectorTest {
    static void check(boolean b, String d){ if(!b) throw new AssertionError(d); System.out.println("PASS "+d); }
    public static void main(String[] args) {
        check(BridgeDetector.isSolverOk(200, "{\"status\":\"ok\",\"sessions\":[]}"), "live FlareSolverr response accepted");
        check(!BridgeDetector.isSolverOk(500, "{\"status\":\"ok\"}"), "server error rejected");
        check(!BridgeDetector.isSolverOk(200, "{\"status\":\"error\"}"), "error status rejected");
        check(!BridgeDetector.isSolverOk(200, "not json"), "malformed response rejected");
        check(BridgeDetector.SOLVER.equals("http://10.0.2.2:8194"), "standard solver endpoint");
        check(BridgeDetector.RELAY.equals("http://10.0.2.2:8192/?url="), "standard relay endpoint");
    }
}

