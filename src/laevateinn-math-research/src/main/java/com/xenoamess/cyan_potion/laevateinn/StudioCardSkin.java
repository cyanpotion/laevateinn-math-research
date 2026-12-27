package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Built-in card styles in picker order. Only the player's local preference is stored. */
enum StudioCardSkin {
    CAMPUS("晨昏学院"), ORBIT("星轨秘仪"), PAPER("植物手札"), PRINT("构形书系"), INK("山水尺素"),
    GLASS("流光花窗"), FOLDED("纸间来客"), PLAN("几何蓝图"), CRYSTAL("棱光标本"), CHALK("午后黑板");

    private static final String FILE = "card-skin.txt";
    private final String label;
    private final String key = name().toLowerCase(Locale.ROOT);

    StudioCardSkin(String label) { this.label = label; }

    String label() { return label; }

    String key() { return key; }

    static StudioCardSkin load(Path profile) throws IOException {
        var stored = ProfileFiles.read(profile, "studio", FILE, 32);
        if (stored.isEmpty()) return CAMPUS;
        String key = new String(stored.get(), UTF_8);
        for (var skin : values()) if (skin.key.equals(key)) return skin;
        throw new IOException("无法识别已保存的选题卡样式。");
    }

    void save(Path profile) throws IOException {
        ProfileFiles.write(profile, "studio", FILE, key.getBytes(UTF_8));
    }
}
