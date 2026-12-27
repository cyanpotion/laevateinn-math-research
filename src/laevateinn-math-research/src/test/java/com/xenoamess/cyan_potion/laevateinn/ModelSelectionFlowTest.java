package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.ResearchSession.ModelChoice;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.StudioModelPicker.efforts;
import static com.xenoamess.cyan_potion.laevateinn.StudioModelPicker.model;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class ModelSelectionFlowTest {
    private static final Model NEW = new Model("gpt-7-astra", "New", List.of("high", "medium"));
    private static final Model OLD = new Model("gpt-6.9-astra", "Old", List.of("low", "xhigh"));

    @Test void latestWithoutXhighStillAllowsThePlayerToChooseFromAnImmutableCatalog() {
        var models = List.of(NEW, OLD);
        assertEquals("xhigh_unavailable", assertThrows(ResponsesClient.Failure.class,
                () -> ResponsesClient.latestAstra(models)).code());
        assertEquals(new ModelChoice(NEW.slug(), "high"), model(NEW, "xhigh"));
        assertEquals(new ModelChoice(OLD.slug(), "xhigh"), model(OLD, "high"));
    }

    @Test void modelSelectionKeepsSupportedEffortAndListsLevelsInCatalogOrder() {
        assertEquals(List.of("high", "medium"), efforts(NEW));
        assertEquals(List.of("low", "xhigh"), efforts(OLD));
        assertEquals(new ModelChoice(NEW.slug(), "medium"), model(NEW, "medium"));
        assertEquals(new ModelChoice(OLD.slug(), "low"), model(OLD, "low"));
    }

    @Test void noAstraAndMissingEffortMetadataStillAllowAnExplicitChoice() {
        var models = List.of(new Model("other", "Alternate", List.of()));
        assertEquals("astra_unavailable", assertThrows(ResponsesClient.Failure.class,
                () -> ResponsesClient.latestAstra(models)).code());
        assertEquals(List.of("xhigh", "high", "medium", "low"), efforts(models.getFirst()));
        assertEquals(new ModelChoice("other", "high"), model(models.getFirst(), "high"));
    }

    @Test void emptySettingsShowPreferencesButRejectBothActions(@TempDir Path home) throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            session.execute("press", JSON.createObjectNode().put("id", "settings"));
            assertEquals("SETTINGS", session.state().path("screen").asText());
            assertTrue(session.advisor.listModels().isEmpty());
            for (String id : List.of("model", "effort")) {
                for (var control : session.state().path("controls")) assertNotEquals(id, control.path("id").asText());
                assertThrows(IllegalArgumentException.class, () -> session.execute("press", JSON.createObjectNode().put("id", id)));
                assertFalse(session.picker.showing());
            }
            assertEquals("最新 Astra", session.advisor.model());
            assertEquals("xhigh", session.advisor.effort());
            assertFalse(session.state().path("busy").asBoolean());
        }
    }
}
