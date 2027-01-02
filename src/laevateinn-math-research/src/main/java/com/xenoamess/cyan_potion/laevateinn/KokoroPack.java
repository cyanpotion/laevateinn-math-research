package com.xenoamess.cyan_potion.laevateinn;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Pinned, optional runtime. Only an explicit install can use the network. */
final class KokoroPack {
    private KokoroPack() {}
    static final String MODEL = "kokoro-multi-lang-v1_1";
    static final String JVM = "sherpa-onnx-jvm-2.0.4.jar";
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    static final String NATIVE = "sherpa-onnx-native-lib-" + (WINDOWS ? "win" : "linux") + "-x64-2.0.4.jar";
    private static final String RELEASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/";
    private static final Map<String, String> JARS = Map.of(
            JVM, "fcafcfc2f038d3b6837f6169fb1a1ff58fa67d75dc1461b0045a9f40669df899",
            NATIVE, WINDOWS ? "016f0c7b3412e7d0e701b96bf5cad6ceb01192759ef0e56ad03e872959a1e804"
                    : "86cf220f4020e0a921066a6cc0b20b35d706d560f1ef1b6071da0f72f7662fbf");
    private static final Map<String, String> FILES = Map.of(
            "model.onnx", "99db0bc8fd0c5033d249fe922db16768b71b4a6b26cfd93d206fbf66c76efb5f",
            "voices.bin", "e64a5a581d8c2a350d848f51c3121657cd83aa07ed6109172177345874a7244c",
            "tokens.txt", "931ab2df2400cd65d580a22402024c2347ced8ae9ea300e545144b1aacc48e14",
            "lexicon-zh.txt", "b8a5355d282c26b2e6b739c79dcf9a899f92abd7af3361f4039684b384da9486",
            "lexicon-us-en.txt", "7daaab53a181be9885b853a8582bf1838186317e5dadacbcef9c426d6fa0da14");

    static Path home(Path profile) {
        return profile.toAbsolutePath().resolve("voice/kokoro-1.1-2.0.4");
    }

    static void verify(Path root) throws IOException {
        for (var jar : JARS.entrySet()) check(root.resolve(jar.getKey()), jar.getValue());
        for (var file : FILES.entrySet()) check(root.resolve(MODEL).resolve(file.getKey()), file.getValue());
    }

    static void check(Path file, String expected) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing voice file");
        try (var input = Files.newInputStream(file)) {
            var sha = MessageDigest.getInstance("SHA-256");
            byte[] bytes = new byte[128 * 1024];
            for (int n; (n = input.read(bytes)) >= 0;) sha.update(bytes, 0, n);
            if (!HexFormat.of().formatHex(sha.digest()).equals(expected)) throw new IOException("Voice file changed");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static void install(Path root) throws IOException, InterruptedException {
        if (Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            verify(root);
            return;
        }
        Files.createDirectories(root.getParent());
        Path work = Files.createTempDirectory(root.getParent(), "install-");
        try (var http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(30)).build()) {
            for (var jar : JARS.entrySet())
                fetch(http, "v2.0.4/", work.resolve(jar.getKey()), jar.getValue());
            Path archive = work.resolve(MODEL + ".tar.bz2");
            fetch(http, "tts-models/", archive, "6875844c082121da6e448dcb1e7f22f579042589e48611907a7d4913e88bed62");
            String tar = WINDOWS ? Path.of(System.getenv("SystemRoot"), "System32", "tar.exe").toString() : "/usr/bin/tar";
            var command = new ProcessBuilder(tar, "-xjf", archive.getFileName().toString())
                    .directory(work.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
            command.environment().remove("LAEVATEINN_REALTIME_API_KEY");
            var extract = command.start();
            try {
                if (!extract.waitFor(5, TimeUnit.MINUTES) || extract.exitValue() != 0)
                    throw new IOException("Could not unpack speech model");
            } finally {
                if (extract.isAlive()) extract.destroyForcibly().waitFor();
            }
            Files.delete(archive);
            verify(work);
            Files.move(work, root);
        } finally {
            if (Files.exists(work)) {
                try (var paths = Files.walk(work)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void fetch(HttpClient http, String release, Path target, String expected)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(RELEASE + release + target.getFileName()))
                .timeout(Duration.ofMinutes(20)).GET().build();
        var result = http.send(request, HttpResponse.BodyHandlers.ofFile(target));
        if (result.statusCode() != 200) throw new IOException("Download failed: " + result.statusCode());
        check(target, expected);
    }
}
