package com.xenoamess.cyan_potion.laevateinn.venues;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

final class VenueAutomationLabelTest {
    @Test void everyJournalInThePublicPoolKeepsItsExactTitle() throws Exception {
        var table = Files.readString(Path.of("math_research_public/docs/research/JOURNAL_POOL.md"));
        var names = Pattern.compile("(?m)^\\| [^|]+ \\| ([^|]+) \\| [1-4] 区 \\| [0-9]{4}-[0-9]{3}[0-9X] \\|$")
                .matcher(table).results().map(row -> row.group(1)).toList();
        assertTrue(names.size() >= 136);
        assertEquals(table.lines().filter(row -> row.matches(".*\\| [0-9]{4}-[0-9]{3}[0-9X] \\|")).count(),
                names.size());
        assertAll(names.stream().map(name -> () -> assertEquals(name, VenueAutomation.publicLabel(name), name)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Modern Stochastics: Theory and Applications",
            "Journal of the Royal Statistical Society Series B: Statistical Methodology",
            "Numerical Mathematics: Theory, Methods and Applications",
            "《数学学报》英文版：第 42 卷（2026 年）", "Journal of Spectral Theory / Volume 16",
            "S2O / Subscribe to Open（2026 卷）", "S2O（2026 年卷）／普通订阅",
            "订阅/非 OA", "普通订阅 / 非开放获取", "订阅制：非OA/传统路线", "Hybrid/Subscription",
            "非 OA／S2O", "Series A/B", "2025/2026 卷", "中科院数学大类 3 区 / JCR Q2", "S2O/Volume 16",
            "《几何与拓扑》：S2O\u00a0/\u00a0常规", "Publications mathématiques de l’IHÉS"})
    void typographyIsPreservedForExactMatching(String label) throws Exception {
        assertEquals(label, VenueAutomation.publicLabel(label));
    }

    @ParameterizedTest @NullAndEmptySource
    @ValueSource(strings = {" ", " / ", "::: ", "https://example.org", "https：／／example．org",
            "http:example", "file:/private", "ftp://server/path", "mailto:private", "doi:10.12/34",
            "www.example.org", "example.org/path", "例子.测试", "localhost:8080", "127.0.0.1:9000",
            "C:/private", "C：／private", "C:\\private", "//server/share", "/etc/private", "./private",
            "../private", "private/notes", "dir/file", "a/../b", "relative/path/file", "S2O // 2026",
            "S2O / / 2026", "订阅/../材料", "《/home/private》", "D:private", "本地/材料", "DOCS/NOTES",
            "位置 D:private", "account:private", "token\u034F:private",
            "作者：private", "账户：private", "作者姓名:private", "private＠example.org",
            "Authorization：private", "token：private", "API Key:private", "Bearer private", "sk-private1234",
            "姓名／private", "ORCID:0000", "第一行\n第二行", "S2O\u200b/2026", "S2O | 其他", "journal=private"})
    void aLabelCannotCarryALocationIdentityOrCredential(String label) {
        var error = assertThrows(IOException.class, () -> VenueAutomation.publicLabel(label));
        assertFalse(error.getMessage().contains("private"));
        assertNull(error.getCause());
    }

    @Test void largeLabelsKeepTheirSpellingAndValidateEverySeparatorAndDigitRun() throws IOException {
        String digits = "7".repeat(50_000);
        String alternatives = "订阅/".repeat(10_000) + "Hybrid / ".repeat(10_000) + "Journal";
        for (String text : List.of("a".repeat(129), "《数学》".repeat(3_000), digits, alternatives)) {
            assertEquals(text, VenueAutomation.publicLabel(text));
        }
        aLabelCannotCarryALocationIdentityOrCredential(digits + ".0.0.1");
        for (String tail : List.of("/private", " https://example.org", " token:private",
                " private＠example.org", " 路线\u2028说明", " S2O\t/\t2026", " / / 其他")) {
            aLabelCannotCarryALocationIdentityOrCredential(alternatives + tail);
        }
    }
}
