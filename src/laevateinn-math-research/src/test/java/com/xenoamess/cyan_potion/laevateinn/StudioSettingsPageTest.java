package com.xenoamess.cyan_potion.laevateinn;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class StudioSettingsPageTest {
    private static final Rectangle PANEL = new Rectangle(58, 115, 807, 598);
    private static final Set<String> ALWAYS = Set.of("accounts", "network", "usage");
    private static final Set<String> OFFLINE = Set.of("identity", "collection", "copy_collection",
            "zenodo_settings", "proof_settings", "lean", "schedule", "verify_codex");

    @Test void inProgressSettingsKeepNavigationAndDimLockedActionsInPlace(@TempDir Path home) throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.collection = home.resolve("草稿-𝛼-Lævateinn".repeat(12)).resolve("研究论文");
            s.lean = LeanToolchains.choose("v4.12345678.12345678-rc12345678");
            var actions = new HashSet<>(OFFLINE);
            actions.addAll(ALWAYS);
            var open = paint(s, actions);
            centeredVersion(open);
            assertNull(open.find("releases"));
            assertNull(open.find("legacy_preview"));
            assertNull(open.find("literature_watch"));
            aligned(open, "zenodo_settings", "copy_collection");
            aligned(open, "identity", "lean");
            aligned(open, "collection", "schedule");
            aligned(open, "copy_collection", "proof_settings");
            aligned(open, "proof_settings", "verify_codex");
            aligned(open, "proof_settings", "usage");
            neighbors(open, "collection", "copy_collection");
            // An update remains queued until tick(), so the research lock is deterministic.
            s.async("", () -> () -> { });
            var locked = Set.of("proof_settings", "copy_collection");
            actions.removeAll(locked);
            var background = paint(s, actions);
            for (String id : locked) disabled(background, open.find(id));
            s.progress = "正在核对资料";
            var foreground = paint(s, ALWAYS);
            for (String id : OFFLINE) disabled(foreground, open.find(id));
            for (var id : ALWAYS) {
                assertEquals(open.find(id), background.find(id));
                assertEquals(open.find(id), foreground.find(id));
            }
        }
    }

    @Test void debugSettingsKeepTheirLocalButtonUntilResearchStarts(@TempDir Path home) throws IOException {
        var profile = home.resolve("profile");
        new StudioExecution(profile).saveAll(StudioExecution.Mode.CODEX);
        try (var s = new ResearchSession(home, profile, false)) {
            var actions = new HashSet<>(OFFLINE);
            actions.addAll(ALWAYS);
            actions.add("execution_settings");
            actions.add("literature_watch");
            var open = paint(s, actions);
            centeredVersion(open);
            aligned(open, "network", "execution_settings");
            s.async("", () -> () -> { });
            actions.removeAll(Set.of("proof_settings", "copy_collection", "execution_settings"));
            disabled(paint(s, actions), open.find("execution_settings"));
        }
    }

    @Test @Timeout(30)
    void modelAvailabilityNeverSeparatesTheAccountAndProxyButtons(@TempDir Path home) throws Exception {
        var catalog = new AtomicReference<>("{\"models\":[]}");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                byte[] response = catalog.get().getBytes(UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        var profile = home.resolve("profile");
        try (var s = new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, server.getAddress().getPort()))) {
            var id = s.advisor.addAccount("研究室 Lævateinn 𝛼");
            s.advisor.login(id);
            s.advisor.selectAccount(id);
            var actions = new HashSet<>(OFFLINE);
            actions.addAll(ALWAYS);
            actions.add("models");
            var empty = paint(s, actions);

            String slug = "synthetic-研究-𝛼".repeat(20);
            String effort = "level-推理".repeat(20);
            catalog.set("""
                    {"models":[{"slug":"%s","display_name":"Test","visibility":"list",
                                "supported_reasoning_levels":["%s"]}]}
                    """.formatted(slug, effort));
            s.advisor.refreshModels();
            s.advisor.select(slug, effort);
            actions.addAll(Set.of("step_models", "model", "effort", "account_test"));
            var available = paint(s, actions);
            neighbors(available, "network", "step_models");
            neighbors(available, "step_models", "usage");
            neighbors(available, "model", "effort");
            neighbors(available, "effort", "models");
            aligned(available, "lean", "model");
            aligned(available, "step_models", "effort");
            aligned(available, "effort", "account_test");
            aligned(available, "usage", "models");
            aligned(available, "models", "verify_codex");
            neighbors(available, "account_test", "verify_codex");
            assertEquals(empty.find("models"), available.find("models"));
            for (String action : Set.of("step_models", "model", "effort", "account_test")) {
                disabled(empty, available.find(action));
            }
            truncated(available, "model", "模型", slug);
            truncated(available, "effort", "推理", effort);
            s.progress = "测试中";
            var busy = paint(s, ALWAYS);
            for (String action : actions) if (!ALWAYS.contains(action)) disabled(busy, available.find(action));
            for (String button : ALWAYS) {
                assertEquals(empty.find(button), available.find(button));
                assertEquals(empty.find(button), busy.find(button));
            }
            s.progress = "";
            SyntheticAccounts.open(profile).markUsageLimited(id);
            assertTrue(s.advisor.refreshUsagePause());
            assertTrue(s.advisor.usageLimited());
            actions.removeAll(Set.of("model", "effort", "models", "step_models", "account_test"));
            var limited = paint(s, actions);
            assertEquals(available.find("usage"), limited.find("usage"));
            disabled(limited, available.find("models"));
        } finally {
            server.stop(0);
        }
    }

    private static void truncated(StudioCanvas c, String id, String label, String value) {
        c.g = c.frame.createGraphics();
        try {
            var metrics = c.metrics(17);
            int width = c.find(id).w();
            var caption = StudioSettingsPage.preference(metrics, label, value, width);
            assertTrue(caption.endsWith("…  ▾"), caption);
            assertTrue(metrics.stringWidth(caption) <= width - 18, caption);
            assertTrue(caption.codePoints().noneMatch(cp -> cp >= 0xd800 && cp <= 0xdfff));
        } finally {
            c.g.dispose();
        }
    }

    private static void centeredVersion(StudioCanvas c) {
        var row = c.find("verify_codex");
        var column = c.find("accounts");
        var ink = new Rectangle(-1, -1);
        for (int y = row.y(); y < row.y() + row.h(); y++) {
            for (int x = column.x(); x < c.find("network").x(); x++) {
                if (c.frame.getRGB(x, y) >>> 24 != 0) ink.add(x, y);
            }
        }
        assertTrue(ink.width > 0 && ink.x + ink.width <= column.x() + column.w());
        assertTrue(ink.height < row.h() * 2 / 3, "Only the version line belongs here");
        assertEquals(row.y() + row.h() / 2.0, ink.getCenterY(), 4);
    }

    private static void disabled(StudioCanvas busy, StudioCanvas.Control original) {
        String id = original.id();
        assertNull(busy.find(id), id);
        int x = original.x(), y = original.y(), w = original.w(), h = original.h();
        assertEquals("", busy.hit(x + w / 2, y + h / 2), id);
        // Offscreen painting starts transparent. A text-only replacement leaves these edges blank.
        for (int dx : new int[]{8, w - 8}) {
            for (int dy : new int[]{4, h - 4}) {
                assertEquals(255, busy.frame.getRGB(x + dx, y + dy) >>> 24, id);
            }
        }
        assertNotEquals(255, busy.frame.getRGB(x + w + 2, y + h / 2) >>> 24, id);
    }

    private static void aligned(StudioCanvas c, String upper, String lower) {
        var a = c.find(upper);
        var b = c.find(lower);
        assertEquals(a.x(), b.x());
        assertEquals(a.w(), b.w());
        assertEquals(a.h(), b.h());
        assertTrue(a.y() + a.h() < b.y());
    }

    private static void neighbors(StudioCanvas c, String left, String right) {
        var a = c.find(left);
        var b = c.find(right);
        assertEquals(a.y(), b.y());
        if (!left.equals("model")) assertEquals(a.w(), b.w());
        assertEquals(a.h(), b.h());
        int gap = b.x() - a.x() - a.w();
        assertTrue(gap > 0 && gap <= 16, () -> left + " / " + right + " gap " + gap);
    }

    private static StudioCanvas paint(ResearchSession s, Set<String> expected) throws IOException {
        var c = new StudioCanvas();
        c.g = c.frame.createGraphics();
        try {
            StudioSettingsPage.draw(c, s);
        } finally {
            c.g.dispose();
        }
        var controls = new HashSet<String>();
        var areas = new ArrayList<Rectangle>();
        for (var button : c.controls) {
            String id = button.id();
            assertTrue(controls.add(id), id);
            assertEquals(!Set.of("accounts", "network", "literature_watch").contains(id), button.nativeOnly(), id);
            var rect = new Rectangle(button.x(), button.y(), button.w(), button.h());
            assertTrue(PANEL.contains(rect), id);
            assertFalse(areas.stream().anyMatch(rect::intersects), id);
            areas.add(rect);
            assertEquals(id, c.hit((int) rect.getCenterX(), (int) rect.getCenterY()));
        }
        assertEquals(expected, controls);
        assertNull(c.find("rule_library"));
        assertEquals("", c.hit(363, 141), "The former rules button must not trigger another action");
        if (!s.execution.debugEnabled()) assertEquals("", c.hit(363, 687), "Former channel selector");
        neighbors(c, "accounts", "network");
        for (int y = 0; y < c.frame.getHeight(); y++) {
            for (int x = 0; x < c.frame.getWidth(); x++) {
                if (!PANEL.contains(x, y) && c.frame.getRGB(x, y) >>> 24 != 0) fail("Outside panel at " + x + ", " + y);
            }
        }
        return c;
    }
}
