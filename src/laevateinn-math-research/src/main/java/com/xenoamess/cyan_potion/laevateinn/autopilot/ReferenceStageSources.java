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
    private static final String NUMBER = ReferenceStageInventory.NUMBER;
    private static final Pattern IDS = Pattern.compile("R" + NUMBER + "(?:、R" + NUMBER + ")*+");

    private static final Pattern PDF_PAGE = Pattern.compile("(?i)PDF\\h+p\\.\\h*([1-9][0-9]{0,2})");
    private static final String OUTSIDE = " 页不在登记范围内，请核对版本和实际页序，按原件补登记。";
    private static final Pattern PAGE_GAP = Pattern.compile("[RC]" + NUMBER + " 指定的 PDF 第 [1-9][0-9]{0,2}"
            + Pattern.quote(OUTSIDE));

    private ReferenceStageSources() { }

    // Printed page numbers, ranges and prose are not evidence of a physical PDF page.
    static int physicalPage(String locator) {
        if (locator == null) return 0;
        var match = PDF_PAGE.matcher(locator.strip());
        return match.matches() ? Integer.parseInt(match.group(1)) : 0;
    }

    static final class OutsideRegistration extends IOException {
        private static final long serialVersionUID = 1L;
        private final String guidance;

        OutsideRegistration(String id, int page) {
            super(id + " 缺原文");
            guidance = id + " 指定的 PDF 第 " + page + OUTSIDE;
        }
    }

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
        if (text == null) return false;
        if (PAGE_GAP.matcher(text).matches()) return true;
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
        return gaps(c, index, null);
    }

    static List<String> gaps(Context c, ReferenceStageInventory index, IOException failure) throws IOException {
        var byCause = new EnumMap<Availability, StringJoiner>(Availability.class);
        var gaps = new ArrayList<String>();
        if (failure instanceof OutsideRegistration outside) {
            gaps.add(outside.getMessage());
            gaps.add(outside.guidance);
        }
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
