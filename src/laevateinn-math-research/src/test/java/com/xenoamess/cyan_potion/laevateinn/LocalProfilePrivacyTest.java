package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PdfDisclosure;
import com.xenoamess.cyan_potion.laevateinn.preferences.TopicPreferences;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchPrompt;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class LocalProfilePrivacyTest {
    // Distinct synthetic markers keep failures attributable without printing any artifact.
    private static final Map<String, String> CARD = Map.of(
            "别名", "AliasOrchid", "英文署名", "NameOrchid", "机构", "CampusOrchid",
            "Title", "RoleOrchid", "地址", "StreetOrchid", "昵称", "NickOrchid",
            "邮箱", "contactorchid@example.invalid", "ORCID", "0000-0000-0000-001X");

    @Test void registeringACardDoesNotSignDraftsCommitsOrTopicRequests(@TempDir Path home) throws Exception {
        Path game = Files.isDirectory(Path.of("math_research_public"))
                ? Path.of(".") : Path.of("src/laevateinn-math-research");
        Path profile = home.resolve("profile");
        Path shelf = home.resolve("papers");
        var identities = new IdentityBook(profile);
        String form = identities.template();
        for (var field : CARD.entrySet()) {
            String key = "\n" + field.getKey() + "=";
            form = form.replace(key + "\n", key + field.getValue() + "\n");
        }
        identities.save(form);
        String stored = new IdentityBook(profile).template();
        CARD.forEach((field, value) -> assertTrue(stored.contains(value), field));

        var desk = new Notebook(game, profile, shelf);
        var topic = desk.topics().add("Paths", "How many edges does a path have?");
        String id = desk.start(topic.id(), "stable").id();
        String title = "Counting edges";
        String body = "A path on n vertices has n - 1 edges.";
        desk.saveDraft(id, 0, title, body);

        var reopened = new Notebook(game, profile, shelf);
        assertTrue(new IdentityBook(profile).snapshot(id, 1).anonymous());
        assertEquals(new Notebook.Draft(title, body), reopened.draft(id, 1).orElseThrow());
        String tex = reopened.store().readVersion(id, 1);
        assertTrue(tex.contains("\\author{}"));
        checkAnonymous("TeX", tex);

        byte[] pdf = Files.readAllBytes(reopened.store().pdf(id, 1).orElseThrow());
        assertTrue(PdfDisclosure.inspect(pdf, List.of(), title, "", List.of()).isEmpty());
        try (var document = Loader.loadPDF(pdf)) {
            assertNull(document.getDocumentInformation().getAuthor());
            String visible = new PDFTextStripper().getText(document);
            assertTrue(visible.contains(body));
            checkAnonymous("PDF", visible);
        }

        String log = history(reopened.store().open(id).directory(), home.resolve("history.txt"));
        assertTrue(log.contains(body));
        var stamps = log.lines().filter(line -> line.startsWith("identity ")).toList();
        assertFalse(stamps.isEmpty());
        assertTrue(stamps.stream().allMatch(line -> line.equals(
                "identity Research Desk <desk@example.invalid> Research Desk <desk@example.invalid>")));
        checkAnonymous("Git", log);

        // Build the two inputs used by the draw transport without starting a session.
        var titles = reopened.store().list().stream().map(paper -> paper.title()).toList();
        var weights = new TopicPreferences(profile).weights();
        String request = reopened.topics().request(10, "graph theory", titles, weights);
        assertTrue(request.contains(topic.question()));
        assertFalse(request.contains(body));
        checkAnonymous("Draw input", request);
        var prompt = ResearchPrompt.prepare(new RuleLoader(game.resolve("math_research_public")), 0, true);
        checkAnonymous("Draw rules", prompt.instructions());
    }

    private static void checkAnonymous(String artifact, String content) {
        String normalized = content.toLowerCase(Locale.ROOT);
        CARD.forEach((field, value) -> assertFalse(normalized.contains(value.toLowerCase(Locale.ROOT)),
                () -> artifact + " exposed " + field));
    }

    private static String history(Path paper, Path output) throws IOException, InterruptedException {
        var builder = new ProcessBuilder("git", "--no-pager", "log", "--all", "-p", "--no-color",
                "--no-ext-diff", "--no-textconv", "--format=identity %an <%ae> %cn <%ce>%n%B")
                .directory(paper.toFile()).redirectOutput(output.toFile()).redirectErrorStream(true);
        var env = builder.environment();
        env.keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("GIT_"));
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        Process child = builder.start();
        try {
            assertTrue(child.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue());
            return Files.readString(output);
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }
}
