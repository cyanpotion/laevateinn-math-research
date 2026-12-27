package com.xenoamess.cyan_potion.laevateinn.inference;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.latestAstra;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AstraVersionTest {
    private static Model astra(String version, String effort) {
        return new Model("gpt-" + version + "-astra", "Astra " + version, List.of(effort));
    }

    @Test
    void aWideNumericComponentCannotSilentlyDowngradeTheModel() throws Exception {
        Model older = astra("6.999999999", "xhigh");
        Model newer = astra("6.1000000000", "xhigh");
        assertEquals(newer, latestAstra(List.of(older, newer)));
        Model restricted = astra("6.10000000000000000000", "high");
        assertEquals("xhigh_unavailable", assertThrows(Failure.class,
                () -> latestAstra(List.of(restricted, older))).code());
    }

    @Test
    void leadingZeroesDoNotOutrankLargerComponentsOrBreakCatalogOrder() throws Exception {
        Model first = astra("7.0010", "xhigh");
        assertEquals(first, latestAstra(List.of(astra("7.000000000009", "xhigh"), first, astra("7.10", "high"))));
        Model extended = astra("7.000", "xhigh");
        assertEquals(extended, latestAstra(List.of(astra("7", "high"), extended, astra("7.0", "high"))));
    }

    @Test
    void aLongPreviewSlugCannotAbortCatalogSelection() throws Exception {
        Model stable = astra("7", "xhigh");
        Model preview = astra("8" + ".1".repeat(8192) + "-preview", "xhigh");
        assertEquals(stable, latestAstra(List.of(preview, stable)));
    }
}
