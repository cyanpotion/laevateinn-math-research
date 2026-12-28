package com.xenoamess.cyan_potion.laevateinn.inference;

import java.net.URI;

/** Test seam for other packages. Keep the production endpoint fixed. */
public final class LoopbackResponses {
    private LoopbackResponses() { }

    public static ResponsesClient constrained(int port) {
        return new ResponsesClient(URI.create("http://127.0.0.1:" + port + "/v1/"), null,
                new ResponseBounds.Capacity(1024, 1024, 1024, 8192));
    }

    public static ResponsesClient open(int port) {
        return new ResponsesClient(URI.create("http://127.0.0.1:" + port + "/v1/"));
    }
}
