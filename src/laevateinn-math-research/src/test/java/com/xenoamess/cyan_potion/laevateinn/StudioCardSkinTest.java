package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StudioCardSkinTest {
    @TempDir Path home;

    @Test void pickerOrderAndLabelsMatchTheTenBuiltInDesigns() {
        var skins = Arrays.asList(StudioCardSkin.values());
        assertEquals(List.of("campus", "orbit", "paper", "print", "ink", "glass", "folded", "plan", "crystal", "chalk"),
                skins.stream().map(StudioCardSkin::key).toList());
        assertEquals(List.of("晨昏学院", "星轨秘仪", "植物手札", "构形书系", "山水尺素",
                "流光花窗", "纸间来客", "几何蓝图", "棱光标本", "午后黑板"),
                skins.stream().map(StudioCardSkin::label).toList());
    }

    @Test void changingSkinsOnlyReplacesTheActivePlayersPreference() throws IOException {
        var profile = home.resolve("alice");
        var other = home.resolve("bob");
        assertEquals(StudioCardSkin.CAMPUS, StudioCardSkin.load(profile));
        assertTrue(Files.notExists(profile));
        StudioCardSkin.GLASS.save(other);
        for (var skin : StudioCardSkin.values()) {
            skin.save(profile);
            assertEquals(skin, StudioCardSkin.load(profile));
            assertEquals(skin.key(), Files.readString(profile.resolve("studio/card-skin.txt")));
            assertEquals(StudioCardSkin.GLASS, StudioCardSkin.load(other));
        }
    }

    @Test void invalidSelectionsStayUntouchedUntilThePlayerChoosesAgain() throws IOException {
        var file = Files.createDirectory(home.resolve("studio")).resolve("card-skin.txt");
        for (var text : List.of("", "../ink", "orbit\nplan", "unknown", "x".repeat(33))) {
            Files.writeString(file, text);
            assertThrows(IOException.class, () -> StudioCardSkin.load(home));
            assertEquals(text, Files.readString(file));
        }
        StudioCardSkin.INK.save(home);
        assertEquals(StudioCardSkin.INK, StudioCardSkin.load(home));
    }

    @Test void unsafePreferenceTargetCannotBeReplaced() throws IOException {
        var folder = Files.createDirectories(home.resolve("studio/card-skin.txt"));
        assertThrows(IOException.class, () -> StudioCardSkin.load(home));
        assertThrows(IOException.class, () -> StudioCardSkin.CHALK.save(home));
        assertTrue(Files.isDirectory(folder));
    }
}
