package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.formalization.ProofEnvironment;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioProofSettingsLockTest {
    @TempDir Path home;

    @ParameterizedTest @ValueSource(strings = {"v4.9.2", "v4.90.1-rc3"})
    void sharedSettingsShowOnlyTheIdentifiedPapersExactLockAndNeverChangeIt(String tag) throws IOException {
        var profile = home.resolve("profile");
        try (var room = new ResearchSession(home, profile, true)) {
            var card = room.notebook.topics().add("PRIVATE Tree counts", "How many leaves?");
            var paper = room.notebook.start(card.id(), tag);
            var pin = paper.directory().resolve("lean/lean-toolchain");
            var original = Files.readAllBytes(pin);
            for (var id : new String[]{"library", "book_0", "room", "settings"}) {
                assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
            }
            assertEquals(LeanToolchains.latest(), room.lean);
            var tools = new ProofEnvironment("ProofOnly", "/opt/other-toolchain");
            room.editor = (title, form, accept) -> {
                assertTrue(form.contains("同一档案") && form.contains("共用"));
                assertTrue(form.contains("已锁定 " + tag));
                assertEquals(LeanToolchains.choose(tag).prerelease(), form.contains("（预发布版）"));
                assertFalse(form.contains("PRIVATE") || form.contains(home.toString()));
                accept.accept(form.replace("WSL发行版=\n工具链根目录=\n",
                        "WSL发行版=ProofOnly\n工具链根目录=/opt/other-toolchain\n"));
            };
            StudioProofSettings.editWindows(room, profile);
            assertEquals(Optional.of(tools), ProofEnvironment.load(profile));
            assertArrayEquals(original, Files.readAllBytes(pin));

            // A second window has changed the manuscript identity at the same location.
            Path manifest = paper.directory().resolve("paper.json");
            Files.writeString(manifest, Files.readString(manifest).replace(paper.id(), "different-paper"));
            room.editor = (title, form, accept) -> {
                assertFalse(form.contains(tag));
                assertTrue(form.contains("同一档案") && form.contains("共用"));
                accept.accept("WSL发行版=\n工具链根目录=");
            };
            StudioProofSettings.editWindows(room, profile);
            assertTrue(ProofEnvironment.load(profile).isEmpty());
            assertEquals(LeanToolchains.latest(), room.lean);
            assertArrayEquals(original, Files.readAllBytes(pin));
        }
    }
}
