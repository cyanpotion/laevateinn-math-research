package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.formalization.ProofEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioProofSettingsTest extends ProofLaunchSettings {
    private static final String BLANK = "WSL发行版=\n工具链根目录=";
    private static final String INPUT = "WSL发行版=ProofOnly_21\n工具链根目录=/opt/isolated/lean-test";
    private static final ProofEnvironment SAVED = new ProofEnvironment("ProofOnly_21", "/opt/isolated/lean-test");

    @TempDir Path root;

    private Path profile() {
        return root.resolve("player");
    }

    private ResearchSession room() throws IOException {
        return new ResearchSession(root.resolve("game"), profile(), true);
    }

    private void submit(ResearchSession room, String value) {
        room.editor = (title, initial, accept) -> accept.accept(value);
        StudioProofSettings.editWindows(room, profile());
    }

    @Test void englishFieldsRoundTripThroughTheSameProfileAndKeepValuesLiteral() throws IOException {
        try (var room = room()) {
            room.language.texts().setLanguage("en");
            assertFalse(room.language.reportLabel(StudioProofSettings.LINUX).matches("(?s).*\\p{IsHan}.*"));
            room.editor = (title, form, accept) -> {
                assertFalse((title + form).matches("(?s).*\\p{IsHan}.*"));
                assertTrue(form.contains("Distribution=\nToolchainRoot="));
                accept.accept(form.replace("Distribution=", "Distribution=ProofOnly_21")
                        .replace("ToolchainRoot=", "ToolchainRoot=/opt/isolated/lean-test"));
            };
            StudioProofSettings.editWindows(room, profile());
            assertFalse(room.message.matches("(?s).*\\p{IsHan}.*"));
            assertEquals(SAVED, ProofEnvironment.load(profile()).orElseThrow());
            submit(room, "Distribution=ProofOnly_21\nToolchainRoot=relative");
            assertTrue(room.message.contains("/opt/"), room.message);
            assertEquals(SAVED, ProofEnvironment.load(profile()).orElseThrow());
            room.language.texts().setLanguage("zh-CN");
            room.editor = (title, form, accept) -> assertTrue(form.contains(INPUT), form);
            StudioProofSettings.editWindows(room, profile());
        }
    }

    @Test void cancellationAndConfirmationKeepTheLeanChoiceAndOnlyPersistTheExplicitPair() throws IOException {
        try (var room = room()) {
            var selection = room.lean;
            room.editor = (title, form, accept) -> {
                assertTrue(title.contains("仅保存在本机"));
                assertTrue(title.contains("可选 WSL"));
                assertTrue(form.contains(BLANK));
                assertTrue(form.contains("默认用 Elan") && form.contains("你信任的工具链"));
                assertTrue(form.contains("原生运行没有沙箱") && form.contains("受限证明草案"));
                assertTrue(form.contains("不会自动切回原生"));
                assertTrue(form.contains("不代表 Palomar 官方核验"));
                assertTrue(form.contains("不启动 WSL"));
            };
            StudioProofSettings.editWindows(room, profile());
            assertTrue(ProofEnvironment.load(profile()).isEmpty());

            room.editor = (title, form, accept) -> accept.accept(form.replace(BLANK, INPUT).replace("\n", "\r\n"));
            StudioProofSettings.editWindows(room, profile());
            assertEquals(Optional.of(SAVED), ProofEnvironment.load(profile()));
            assertTrue(room.message.contains("未运行核验"));
            assertFalse(room.message.contains(SAVED.distribution()));
            assertFalse(room.message.contains(SAVED.toolchainRoot()));
            assertSame(selection, room.lean);

            room.editor = (title, form, accept) -> {
                assertTrue(form.contains(INPUT));
                accept.accept(form.replace(INPUT, BLANK));
            };
            StudioProofSettings.editWindows(room, profile());
            assertTrue(ProofEnvironment.load(profile()).isEmpty());
            assertTrue(room.message.contains("清除"));
            assertSame(selection, room.lean);
            assertFalse(Files.exists(root.resolve("game/researches")));
        }
    }

    @Test void linuxGuideAllowsNativeReviewWithoutAnIsolationHelper() {
        String guide = StudioProofSettings.LINUX;
        assertTrue(guide.contains("没有 bubblewrap") && guide.contains("原生检查本版受限证明草案"));
        assertTrue(guide.contains("laevateinn.proof.nativeRoot"));
        assertTrue(guide.contains("盘点不出具回执"));
    }

    @Test void nativePropertyOverridesSavedWslButConflictsWithExplicitWsl() throws IOException {
        String nativeRoot = root.resolve("PRIVATE-tools").toString();
        System.setProperty(StudioProofSettings.NATIVE_ROOT, nativeRoot);
        try (var room = room()) {
            ProofEnvironment.save(profile(), Optional.empty(), Optional.of(SAVED));
            room.editor = (title, form, accept) -> {
                assertTrue(form.contains("忽略档案中的 WSL 设置") && form.contains(INPUT));
                assertFalse(form.contains("PRIVATE-tools"));
                accept.accept(form);
            };
            StudioProofSettings.editWindows(room, profile());
            assertTrue(room.message.contains("优先使用启动参数"));
            room.editor = (title, form, accept) -> {
                assertTrue(form.contains("启动参数冲突"));
                assertFalse(form.contains("PRIVATE"));
                accept.accept(form);
            };
            for (String key : List.of(WSL, TOOLCHAIN)) {
                String override = key.equals(WSL) ? "PRIVATE-Launch" : "/opt/PRIVATE-tools";
                System.setProperty(key, override);
                StudioProofSettings.editWindows(room, profile());
                assertTrue(room.message.contains("启动参数冲突"));
                assertFalse(room.message.contains("PRIVATE"));
                assertEquals(Optional.of(SAVED), ProofEnvironment.load(profile()));
                assertEquals(nativeRoot, System.getProperty(StudioProofSettings.NATIVE_ROOT));
                assertEquals(override, System.getProperty(key));
                System.clearProperty(key);
            }
        }
    }

    @Test void missingFieldsExtraLinesAndCommandFragmentsLeaveSettingsIntact() throws IOException {
        try (var room = room()) {
            ProofEnvironment.save(profile(), Optional.empty(), Optional.of(SAVED));
            for (String bad : List.of("", "WSL发行版=", "工具链根目录=\nWSL发行版=", INPUT + "\nWSL发行版=ignored",
                    INPUT + "\nrun=private_marker", INPUT + "\r", INPUT + "\t", BLANK + "\t",
                    BLANK + "/opt/lean", INPUT.substring(0, INPUT.indexOf("/opt")),
                    INPUT.replace("ProofOnly_21", "--exec"), INPUT.replace("ProofOnly_21", "Private Marker"),
                    INPUT.replace("ProofOnly_21", "private_marker;sh"), INPUT + "/bin", INPUT + "/lib",
                    INPUT + "/..", INPUT + "\u200b", INPUT + "/$(private_marker)", INPUT + " ".repeat(4096),
                    INPUT.replace("/opt", "C:\\private_marker"), INPUT.replace("/opt", "/mnt/c"))) {
                submit(room, bad);
                assertTrue(room.message.startsWith("未保存"), bad);
                assertFalse(room.message.contains("private_marker"));
                assertEquals(Optional.of(SAVED), ProofEnvironment.load(profile()));
            }
        }
    }

    @Test void staleDialogAndDamagedProfileCannotSilentlyOverwriteAnotherChoice() throws IOException {
        try (var room = room()) {
            var pending = new AtomicReference<Consumer<String>>();
            room.editor = (title, form, accept) -> pending.set(accept);
            StudioProofSettings.editWindows(room, profile());
            ProofEnvironment.save(profile(), Optional.empty(), Optional.of(SAVED));
            pending.get().accept(BLANK);
            assertTrue(room.message.contains("重新打开"));
            assertEquals(Optional.of(SAVED), ProofEnvironment.load(profile()));

            Path file = profile().resolve("proof-machine/wsl.json");
            Files.writeString(file, "private_marker");
            room.editor = (title, form, accept) -> fail("Unexpected edit of damaged settings");
            StudioProofSettings.editWindows(room, profile());
            assertTrue(room.message.contains("未能安全读取"));
            assertFalse(room.message.contains("private_marker"));
            assertEquals("private_marker", Files.readString(file));
        }
    }

    @Test void launchOverrideIsDisclosedButNeverCopiedIntoOrReplacedByTheForm() throws IOException {
        System.setProperty(WSL, "TemporaryOverride_19");
        try (var room = room()) {
            room.editor = (title, form, accept) -> {
                assertTrue(form.contains("启动参数优先"));
                assertTrue(form.contains("缺项或无效时不会改用下方设置"));
                assertFalse(form.contains("TemporaryOverride_19"));
                assertTrue(form.contains(BLANK));
                accept.accept(INPUT);
            };
            StudioProofSettings.editWindows(room, profile());
            assertEquals(Optional.of(SAVED), ProofEnvironment.load(profile()));
            assertEquals("TemporaryOverride_19", System.getProperty(WSL));
            assertNull(System.getProperty(TOOLCHAIN));
            assertNull(System.getProperty(StudioProofSettings.NATIVE_ROOT));
            assertTrue(room.message.contains("仍以启动参数为准"));
            assertFalse(room.message.contains("TemporaryOverride_19"));
        }
    }

    @Test void aJobStartingDuringEditingBlocksBothTheButtonAndThePendingChange() throws IOException {
        try (var room = room()) {
            room.execute("press", JSON.createObjectNode().put("id", "settings"));
            var pending = new AtomicReference<Consumer<String>>();
            room.editor = (title, form, accept) -> pending.set(accept);
            StudioProofSettings.editWindows(room, profile());
            // Completion is queued until the next update. No process or external tool is needed.
            room.async("核对中", () -> () -> {});
            assertTrue(room.researchInProgress());
            assertTrue(room.state().path("controls").valueStream()
                    .noneMatch(c -> c.path("id").asText().equals("proof_settings")));
            pending.get().accept(INPUT);
            assertTrue(room.message.startsWith("未保存"));
            assertTrue(ProofEnvironment.load(profile()).isEmpty());
        }
    }

    @Test void settingsButtonIsLocalOnlyAndDoesNotLeakValuesThroughAutomation() throws IOException {
        try (var room = room()) {
            ProofEnvironment.save(profile(), Optional.empty(), Optional.of(SAVED));
            room.execute("press", JSON.createObjectNode().put("id", "settings"));
            var button = room.state().path("controls").valueStream()
                    .filter(c -> c.path("id").asText().equals("proof_settings")).findFirst().orElseThrow();
            assertTrue(button.path("nativeOnly").asBoolean());
            var click = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
            var initial = new AtomicReference<String>();
            room.editor = (title, form, accept) -> initial.set(form);
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("press", JSON.createObjectNode().put("id", "proof_settings")));
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", click));
            assertNull(initial.get());
            assertTrue(room.input("ui_click", click).path("ok").asBoolean());
            if (File.separatorChar == '\\') {
                assertNotNull(initial.get());
                assertTrue(initial.get().contains(INPUT));
            } else if ("Linux".equals(System.getProperty("os.name"))) {
                assertNull(initial.get());
                assertTrue(room.report.contains("Elan"));
                assertTrue(room.report.contains("不代表 Palomar 官方核验"));
            }
            assertFalse(room.state().toString().contains(SAVED.distribution()));
            assertFalse(room.state().toString().contains(SAVED.toolchainRoot()));
            assertEquals(Optional.of(SAVED), ProofEnvironment.load(profile()));
        }
    }
}
