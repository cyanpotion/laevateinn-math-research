package com.xenoamess.cyan_potion.laevateinn.tracking;

import java.util.Map;
import java.util.Set;

/** Publication subscriptions and explicit, per-paper active research permissions are independent. */
public record WatchSettings(Scope scope, Set<String> selected, Set<String> paused, Map<String, String> activeTerms,
                            Cadence cadence, int days, Set<String> sources, int budget, int quietStart, int quietEnd) {
    public enum Scope { OFF, ALL, PAPERS, SUBJECTS }
    public enum Cadence { WEEKLY, MONTHLY, CUSTOM }

    public WatchSettings {
        if (scope == null || selected == null || paused == null || activeTerms == null
                || paused.stream().anyMatch(id -> !WatchTarget.validId(id))) {
            throw new IllegalArgumentException("请核对订阅范围和暂停追踪的论文编号。");
        }
        boolean valid = switch (scope) {
            case OFF, ALL -> selected.isEmpty();
            case PAPERS -> selected.stream().allMatch(WatchTarget::validId);
            case SUBJECTS -> selected.stream().allMatch(WatchTarget::validText);
        };
        if (!valid) throw new IllegalArgumentException("请按订阅范围填写论文编号或学科。");
        if (cadence == null || days < 1 || days > 365 || budget < 1 || budget > 100
                || quietStart < 0 || quietStart > 23 || quietEnd < 0 || quietEnd > 23) {
            throw new IllegalArgumentException("请核对追踪周期、每轮预算和安静时段。");
        }
        if (sources == null || sources.isEmpty() || sources.stream().anyMatch(source ->
                !"crossref".equals(source) && !"opencitations".equals(source))) {
            throw new IllegalArgumentException("请选择支持的文献索引。");
        }
        activeTerms.forEach(WatchTarget::active);
        selected = Set.copyOf(selected);
        paused = Set.copyOf(paused);
        activeTerms = Map.copyOf(activeTerms);
        sources = Set.copyOf(sources);
    }

    public static WatchSettings disabled() {
        return new WatchSettings(Scope.OFF, Set.of(), Set.of(), Map.of(), Cadence.WEEKLY, 7,
                Set.of("crossref"), 10, 0, 0);
    }

    public boolean includes(WatchTarget target) {
        if (paused.contains(target.paperId())) return false;
        if (target.kind() == LiteratureWatch.Kind.ACTIVE) {
            return target.term().equals(activeTerms.get(target.paperId()));
        }
        return switch (scope) {
            case OFF -> false;
            case ALL -> true;
            case PAPERS -> selected.contains(target.paperId());
            case SUBJECTS -> selected.contains(target.subject());
        };
    }

    @Override public String toString() { return "Private literature watch settings"; }
}
