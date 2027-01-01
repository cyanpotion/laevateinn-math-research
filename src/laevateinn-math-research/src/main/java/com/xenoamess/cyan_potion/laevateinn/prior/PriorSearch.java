package com.xenoamess.cyan_potion.laevateinn.prior;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.prior.PriorComparison.summary;

/** Search scope and unsearched channels are useful even before a direct predecessor is identified. */
record PriorSearch(String date, String channels, String terms, String gaps, List<PriorEvidence.Entry> entries) {
    private static final String[] FIELDS = {"检索日期=", "已查渠道=", "检索词与别名=", "遗漏与风险="};
    private static final Pattern INVALID = Pattern.compile("[\\p{C}\\p{Zl}\\p{Zp}]");

    static PriorSearch parse(String body) {
        String[] rows = body.split("\n", FIELDS.length + 1);
        if (rows.length != FIELDS.length + 1) throw new IllegalArgumentException("请保留检索记录和前作表。");
        for (int i = 0; i < FIELDS.length; i++) {
            if (!rows[i].startsWith(FIELDS[i])) throw new IllegalArgumentException("请按顺序保留检索记录各栏。");
            rows[i] = rows[i].substring(FIELDS[i].length()).strip();
            if (INVALID.matcher(rows[i]).find()) {
                throw new IllegalArgumentException("检索记录每项请用单行文字填写，避免不可见字符。");
            }
        }
        if (!rows[0].isEmpty()) {
            try {
                LocalDate date = LocalDate.parse(rows[0]);
                if (date.getYear() < 1 || date.getYear() > 9999) throw new IllegalArgumentException("请核对检索年份。");
            } catch (DateTimeParseException invalid) {
                throw new IllegalArgumentException("请按 YYYY-MM-DD 填写已进行检索的日期，未知留空。");
            }
        }
        return new PriorSearch(rows[0], rows[1], rows[2], rows[3], PriorEvidence.parse(rows[4]));
    }

    boolean futureDate() {
        return !date.isEmpty() && LocalDate.parse(date).isAfter(LocalDate.now());
    }

    String body() {
        return FIELDS[0] + date + "\n" + FIELDS[1] + channels + "\n" + FIELDS[2] + terms + "\n" + FIELDS[3] + gaps
                + "\n" + PriorEvidence.template(entries);
    }

    String report() {
        return reportText("检索记录  ·  玩家填写\n日期  ") + summary(date) + reportText("  ·  已查渠道  ") + summary(channels)
                + reportText("\n检索词与别名  ") + summary(terms) + reportText("\n遗漏与风险  ") + summary(gaps)
                + "\n\n" + PriorComparison.report(entries);
    }
}
