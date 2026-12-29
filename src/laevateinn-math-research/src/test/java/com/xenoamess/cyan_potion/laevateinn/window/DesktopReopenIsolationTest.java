package com.xenoamess.cyan_potion.laevateinn.window;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Two installations share the desktop and profile, but each JVM must receive only its own wake. */
final class DesktopReopenIsolationTest {
    @TempDir Path root;

    private Path installation(String copy) throws IOException {
        Path home = root.resolve(copy).resolve("数学 研究室");
        Path paper = Files.createDirectories(home.resolve("researches/初稿"));
        Files.writeString(paper.resolve("paper.json"), """
                {"schema":1,"paper_id":"09c60462-d7c7-4b0b-923f-5016e902ac23","title":"初稿","versions":[]}
                """);
        return home;
    }

    private static List<Path> pending(Path profile) throws IOException {
        try (var files = Files.list(profile)) {
            return files.filter(file -> file.toString().endsWith(".wake")).toList();
        }
    }

    @Test @Timeout(45)
    void twoOwnersCanWakeEachOtherWithIdenticalPaperIds() throws Exception {
        Path first = installation("安装 甲");
        Path second = installation("安装 乙");
        Path profile = root.resolve("共用 档案");
        try (var owner = DesktopReopen.open(first, profile, "17")) {
            assertFalse(owner.secondary());
            Process peer = startPeer(first, second, profile);
            try {
                // The peer holds the second installation's lock before requesting a wake for the first.
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                while (peer.isAlive() && pending(profile).isEmpty() && System.nanoTime() < deadline) Thread.sleep(20);
                assertTrue(peer.isAlive(), "The second installation could not become an owner");
                var initial = pending(profile);
                assertEquals(1, initial.size());
                try (var request = DesktopReopen.open(second, profile, "17")) {
                    assertTrue(request.secondary());
                    assertEquals(2, pending(profile).size());
                }
                assertTrue(owner.poll());
                assertFalse(Files.exists(initial.getFirst()));
                assertEquals(1, pending(profile).size());
                peer.getOutputStream().close();
                assertTrue(peer.waitFor(15, TimeUnit.SECONDS));
                assertEquals(0, peer.exitValue(), () -> "The second installation missed its wake");
                assertTrue(pending(profile).isEmpty());
            } finally {
                if (peer.isAlive()) peer.destroyForcibly().waitFor();
            }
        }
    }

    private Process startPeer(Path first, Path second, Path profile) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        String classes = location(Peer.class) + File.pathSeparator + location(DesktopReopen.class);
        var builder = new ProcessBuilder(java.toString(), "-Djava.awt.headless=true", "-Duser.home=" + root,
                "-Djava.io.tmpdir=" + root, "-Dlaevateinn.desktop.session=17", "-cp", classes,
                Peer.class.getName(), encoded(first), encoded(second), encoded(profile));
        builder.directory(root.toFile());
        for (String name : List.of("TEMP", "TMP", "TMPDIR")) builder.environment().put(name, root.toString());
        return builder.redirectError(ProcessBuilder.Redirect.INHERIT).start();
    }

    private static String location(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }

    private static String encoded(Path path) {
        return Base64.getEncoder().encodeToString(path.toString().getBytes(UTF_8));
    }

    public static final class Peer {
        private static DesktopReopen open(String home, String profile) throws Exception {
            var options = MathematicalDays.Options.parse("--home-base64", home, "--profile-base64", profile, "--reopen");
            return DesktopReopen.open(options.home(), options.profile(), options.desktopSession());
        }

        public static void main(String[] args) throws Exception {
            try (var owner = open(args[1], args[2]); var request = open(args[0], args[2])) {
                if (owner.secondary() || !request.secondary()) throw new AssertionError("Incorrect owner");
                if (System.in.read() != -1 || !owner.poll()) throw new AssertionError("Wake not routed to peer");
            }
        }
    }
}
