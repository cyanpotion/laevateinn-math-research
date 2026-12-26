package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;

import java.util.function.IntSupplier;

/** In-memory transport that accepts only the read-only connection probe. */
public final class ZenodoCredentialFixture {
    private ZenodoCredentialFixture() { }

    public static ZenodoClient create(Site site, char[] token, IntSupplier status) {
        return new ZenodoClient(site, token, (request, limit) -> {
            if (!request.method().equals("GET")
                    || !request.uri().toString().equals(site.origin + ZenodoApi.DEPOSITS + "?status=draft&size=1")
                    || request.headers().firstValue("Authorization").isEmpty()) {
                throw new AssertionError("Unexpected connection probe");
            }
            return new ZenodoApi.Reply(status.getAsInt(), new byte[]{'[', ']'});
        });
    }
}
