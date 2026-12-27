package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk.Availability;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/** Local explanations for failed verification. Never include a registry key, URL, quote or file path. */
final class ReferenceStageSources {
    private static final Pattern IDS = Pattern.compile("R[1-9][0-9]{0,3}(?:、R[1-9][0-9]{0,3})*+");

    private ReferenceStageSources() { }

    private static String reason(Availability state) {
        return switch (state) {
            case MISSING -> "的来源尚未在本版登记，请登记原文 PDF、公开出处、版本和页码。";
            case STALE -> "的来源记录或原件已失效，请核对并重新登记原文 PDF 和页码。";
            case UNAUTHORIZED -> "的来源不可访问，请核对公开 HTTPS 地址或 DOI 和本机文件读取权限。";
            case NO_TEXT -> "的来源在登记页缺少可核对的文字，请登记有文字层的 PDF 和对应页码。";
            case AMBIGUOUS -> "的来源对应多个文件或版本，请核对并保留与本版引用一致的原件。";
            case READY -> "";
        };
    }

    static boolean guidance(String text) {
        if (text == null || text.length() > 3100) return false;
        int split = text.indexOf(' ');
        if (split < 0 || !IDS.matcher(text.substring(0, split)).matches()) return false;
        String detail = text.substring(split + 1);
        for (var state : Availability.values()) {
            if (state != Availability.READY && detail.equals(reason(state))) return true;
        }
        return false;
    }

    /** Only consulted after an unsuccessful audit, so valid searches need no extra PDF read. */
    static List<String> gaps(Context c, ReferenceStageInventory index) throws IOException {
        var byCause = new EnumMap<Availability, StringJoiner>(Availability.class);
        var gaps = new ArrayList<String>();
        for (int i = 0; i < index.works().size(); i++) {
            var state = SourceDesk.probe(c.notebook(), c.id(), c.edition(), c.profile(), index.origins().get(i));
            if (state == Availability.READY) continue;
            String id = index.works().get(i).id();
            if (gaps.isEmpty()) gaps.add(id + " 缺原文");
            byCause.computeIfAbsent(state, unused -> new StringJoiner("、")).add(id);
        }
        if (!gaps.isEmpty()) {
            byCause.forEach((state, ids) -> gaps.add(ids + " " + reason(state)));
            gaps.add("请在「研究记录 → 研究助手 → 资料档案 → 登记资料」核对本版，补齐后再继续研究。");
        }
        return List.copyOf(gaps);
    }
}
