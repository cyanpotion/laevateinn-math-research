package com.xenoamess.cyan_potion.laevateinn.formalization;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ProofEnvironmentTest {
    @TempDir Path home;
    private static final ProofEnvironment LOCAL = new ProofEnvironment("Proof-24.04", "/opt/lean/4.22.0");
    private static final ProofEnvironment OTHER = new ProofEnvironment("Other_Paper", "/usr/local/toolchains/lean+4");

    @Test void savesOnlyTheSelectedProfileRejectsStaleEditsAndClearsThePair() throws Exception {
        var profile = home.resolve("profile");
        var paper = Files.createDirectories(profile.resolve("papers/test"));
        var another = home.resolve("second");
        assertEquals(Optional.empty(), ProofEnvironment.load(another));
        assertFalse(Files.exists(another));
        ProofEnvironment.save(profile, Optional.empty(), Optional.of(LOCAL));
        assertEquals(Optional.of(LOCAL), ProofEnvironment.load(profile));
        assertEquals(LOCAL, ProofEnvironment.select(profile, paper, null, null));
        assertThrows(IOException.class, () -> ProofEnvironment.select(another, paper, null, null));
        assertThrows(IOException.class, () -> ProofEnvironment.save(profile, Optional.empty(), Optional.of(OTHER)));
        ProofEnvironment.save(profile, Optional.of(LOCAL), Optional.of(OTHER));
        assertThrows(IOException.class, () -> ProofEnvironment.save(profile, Optional.of(LOCAL), Optional.empty()));
        assertEquals(OTHER, ProofEnvironment.select(profile, paper, null, null));
        ProofEnvironment.save(profile, Optional.of(OTHER), Optional.empty());
        assertEquals(Optional.empty(), ProofEnvironment.load(profile));
        assertThrows(IOException.class, () -> ProofEnvironment.select(profile, paper, null, null));
    }

    @Test void startupPropertiesHavePrecedenceAndAreNeverMixedWithLocalSettings() throws IOException {
        Path paper = Files.createDirectory(home.resolve("paper"));
        ProofEnvironment.save(home, Optional.empty(), Optional.of(LOCAL));
        assertEquals(OTHER, ProofEnvironment.select(home, paper, OTHER.distribution(), OTHER.toolchainRoot()));
        assertEquals(OTHER, ProofEnvironment.select(null, paper, OTHER.distribution(), OTHER.toolchainRoot()));
        var partial = assertThrows(IOException.class, () -> ProofEnvironment.select(home, paper, OTHER.distribution(), null));
        assertTrue(partial.getMessage().contains("选用 WSL 隔离时须同时指定"));
        assertThrows(IOException.class, () -> ProofEnvironment.select(home, paper, null, OTHER.toolchainRoot()));
        assertThrows(IOException.class, () -> ProofEnvironment.select(home, paper, "", ""));
        assertThrows(IOException.class, () -> ProofEnvironment.select(home, paper, "--help", OTHER.toolchainRoot()));
        assertEquals(Optional.of(LOCAL), ProofEnvironment.load(home));
    }

    @Test void settingsCannotComeFromAPaperOrHardLinkToItsContents() throws IOException {
        Path profile = home.resolve("trusted");
        Path paper = Files.createDirectories(home.resolve("import"));
        ProofEnvironment.save(paper, Optional.empty(), Optional.of(OTHER));
        assertThrows(IOException.class, () -> ProofEnvironment.select(profile, paper, null, null));
        assertThrows(IOException.class, () -> ProofEnvironment.select(paper, paper, null, null));
        var nested = paper.resolve("profile");
        ProofEnvironment.save(nested, Optional.empty(), Optional.of(OTHER));
        assertThrows(IOException.class, () -> ProofEnvironment.select(nested, paper, null, null));
        Path shared = Files.createDirectories(profile.resolve("proof-machine")).resolve("wsl.json");
        Files.createLink(shared, paper.resolve("proof-machine/wsl.json"));
        assertThrows(IOException.class, () -> ProofEnvironment.select(profile, paper, null, null));
        assertThrows(IOException.class, () -> ProofEnvironment.save(profile, Optional.of(OTHER), Optional.of(LOCAL)));
    }

    @Test void tamperingCannotSupplyArgumentsOrPrivateErrorText() throws IOException {
        Path paper = Files.createDirectories(home.resolve("paper"));
        Path settings = Files.createDirectories(home.resolve("proof-machine")).resolve("wsl.json");
        String text = "{\"schema\":1,\"distribution\":\"SecretHost\",\"toolchainRoot\":\"/opt/private-lean\"}";
        for (String bad : List.of(text.replace("SecretHost", "--exec"), text.replace("/opt/", "/mnt/c/"),
                text.replace("1,", "2,"), text + "{}", text.replace("{", "{\"command\":\"private\","),
                text.replace("{", "{\"distribution\":\"Hidden\","),
                text.replace("\"SecretHost\"", "123"), "private".repeat(1000))) {
            Files.writeString(settings, bad);
            var failure = assertThrows(IOException.class, () -> ProofEnvironment.select(home, paper, null, null));
            assertFalse(failure.getMessage().contains("private"));
            assertFalse(failure.getMessage().contains("SecretHost"));
            assertNull(failure.getCause());
            assertThrows(IOException.class, () -> ProofEnvironment.load(home));
        }
    }

    @Test void anImportedNeighbourCannotImpersonateTheLocalConfigurationDirectory() throws IOException {
        Path paper = Files.createDirectories(home.resolve("another-paper"));
        Path imported = home.resolve("proof-machine");
        ProofEnvironment.save(home, Optional.empty(), Optional.of(OTHER));
        Files.writeString(imported.resolve("paper.json"), "{}");
        assertThrows(IOException.class, () -> ProofEnvironment.select(home, paper, null, null));
        assertThrows(IOException.class, () -> ProofEnvironment.load(imported.resolve("subfolder")));
        assertThrows(IOException.class, () -> ProofEnvironment.save(home, Optional.of(OTHER), Optional.of(LOCAL)));
    }

    @Test void grammarRejectsUnsafeOrAmbiguousArguments() {
        assertEquals(LOCAL, new ProofEnvironment(" Proof-24.04 ", " /opt/lean/4.22.0 "));
        assertFalse(LOCAL.toString().contains(LOCAL.distribution()));
        assertFalse(LOCAL.toString().contains(LOCAL.toolchainRoot()));
        for (String name : List.of("", "--exec", "a/b", "a:b", "x && go", "value\r", "a\n", "\tA", "机器",
                "X".repeat(65))) assertThrows(IllegalArgumentException.class, () -> new ProofEnvironment(name, "/opt/app"));
        for (String tools : List.of("", "/opt", "/usr/local/", "relative", "/home/me", "/mnt/c/lean", "C:\\app",
                "/opt/../paper", "/opt/./app", "/opt/lean//bin", "/opt/lib", "/opt/a/bin", "/opt/.hidden",
                "/opt/lean;go", "/opt/$(go)", "/opt/lean\n", "/opt/-flag", "/opt/lean/", "/usr/local/lean test",
                "/opt/" + "x".repeat(256), "/opt/" + "a/".repeat(600) + "b"))
            assertThrows(IllegalArgumentException.class, () -> new ProofEnvironment("WSL", tools));
    }

    @Test void selectedValuesOnlyAffectTheDistributionAndReadOnlyToolMounts() {
        var args = ProofSandbox.wslArguments(LOCAL);
        assertEquals(List.of("--distribution", LOCAL.distribution(), "--cd", "/", "--exec", "/usr/bin/bwrap"),
                args.subList(0, 6));
        assertTrue(args.containsAll(List.of("--unshare-all", "--clearenv", "--die-with-parent", "--new-session",
                "--tmpfs", "/usr/bin/prlimit", "--fsize=268435456", "--nproc=256", "--nofile=1024")));
        assertFalse(args.stream().anyMatch(a -> a.startsWith("--cpu=") || a.endsWith("/timeout")
                || a.startsWith("--kill-after=")));
        for (String part : List.of("bin", "lib")) {
            int i = args.indexOf(LOCAL.toolchainRoot() + "/" + part);
            assertEquals("--ro-bind", args.get(i - 1));
            assertEquals("/tools/" + part, args.get(i + 1));
        }
        var other = ProofSandbox.wslArguments(OTHER);
        assertEquals(args.size(), other.size());
        for (int i = 0; i < args.size(); i++) {
            if (i == 1 || args.get(i).startsWith(LOCAL.toolchainRoot())) continue;
            assertEquals(args.get(i), other.get(i));
        }
    }
}
