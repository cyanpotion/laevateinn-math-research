package com.xenoamess.cyan_potion.laevateinn.leandesk;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Per-edition Lean scratch source. Never writes to a working proof module or invokes Lean. */
public final class LeanDesk {
    private static final String START = "-- Write or paste your Lean proof for this edition here.\n";
    private static final String HEADER = "-- LeanDesk draft | Lean ";
    private static final String RULES = " | Step4 ";
    private static final String DISCLAIMER = "\n仅做文本检查。未重放 Lean，未执行本机 Comparator 或官方核验。";

    private LeanDesk() {}

    /** Read only the selected paper. The report omits source text, identifiers and machine paths. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        return open(notebook, paperId, edition).summary(rules(gameHome, profile));
    }

    /**
     * Local candidate for player review. Only validated stamps, change warnings and bounded
     * lexical diagnostics from this edition may leave the desk. Never quote source or compare other drafts.
     */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1 || paperId == null || paperId.isBlank()) return "";
        try {
            var store = notebook.store();
            var paper = store.open(paperId);
            if (edition > paper.versions().size() || notebook.kind(paperId) == Notebook.Kind.IMPORTED) {
                return "";
            }
            var draft = read(store, paperId, edition);
            if (draft.isEmpty()) return "";
            store.readVersion(paperId, edition);
            var saved = draft.get();
            return "第 " + edition + " 版 Lean 草稿 · 仅列文本扫描结果，未附源码。\n"
                    + saved.provenance(lock(paper.directory()), rules(gameHome, profile), false)
                    + "\n" + LeanScan.describe(saved.source) + reportText(DISCLAIMER);
        } catch (IOException | IllegalArgumentException invalid) {
            throw new IOException("无法核对本版 Lean 草稿，请检查本地存档。");
        }
    }

    /** Local editor only. The stored source is returned verbatim, without the generated lock comment. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        var view = open(notebook, paperId, edition);
        return view.draft.map(Draft::source).orElse(START);
    }

    /** Save one versioned evidence file through the desk's local Git, leaving workflow credit unchanged. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        validate(form);
        synchronized (notebook) {
            var view = open(notebook, paperId, edition);
            if (!view.editable) throw new IOException("仅能保存最新可编辑稿的 Lean 草稿。请重新选择稿件。");
            String rules = rules(gameHome, profile);
            // An editor may normalize CRLF on open. Formatting line endings is not a new review.
            Difference change = view.draft.map(previous -> difference(previous.source, form))
                    .orElse(new Difference("首次保存", false));
            var draft = view.draft.filter(previous -> change.sameLines)
                    .map(previous -> new Draft(previous.lock, previous.rules, previous.separator, form))
                    .orElseGet(() -> new Draft(view.lock, rules, "\n", form));
            try {
                notebook.store().saveEvidence(paperId, path(edition), view.draft.map(Draft::bytes), draft.bytes());
            } catch (IOException failure) {
                throw new IOException("未能确认草稿已记入本地 Git。请先检查本篇文件和未提交的修改。");
            }
            return "Lean 草稿已保存  ·  " + change.message + "\n"
                    + new View(edition, true, view.lock, Optional.of(draft), view.comparison).summary(rules);
        }
    }

    private static void validate(String form) throws IOException {
        if (form == null || form.isBlank() || form.strip().equals(START.strip())) {
            throw new IOException("请写入或粘贴本版的 Lean 源码。");
        }
        if (form.codePoints().anyMatch(c -> Character.getType(c) == Character.SURROGATE
                || Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t')) {
            throw new IOException("请移除无效字符或控制符。");
        }
    }

    private static View open(Notebook notebook, String paperId, int edition) throws IOException {
        if (edition < 1) throw new IOException("请先保存并选择一个稿件版本。");
        try {
            var store = notebook.store();
            var paper = store.open(paperId);
            store.readVersion(paperId, edition);
            boolean editable = notebook.kind(paperId) == Notebook.Kind.NOTES && paper.versions().size() == edition;
            var draft = read(store, paperId, edition);
            Optional<Draft> previous = Optional.empty();
            if (edition > 1) {
                try {
                    previous = read(store, paperId, edition - 1);
                } catch (IOException ignored) {
                    // A damaged earlier draft cannot block the selected edition.
                }
            }
            return new View(edition, editable, lock(paper.directory()), draft, previous);
        } catch (IOException invalid) {
            throw new IOException("请核对所选稿件存档、草稿文件及本篇目录的读取权限。");
        }
    }

    private static String path(int edition) {
        return String.format(Locale.ROOT, "lean/DraftV%03d.lean", edition);
    }

    // Local scratch work remains editable if the package is offline or under repair.
    private static String rules(Path home, Path profile) {
        if (home == null || profile == null || home.toString().startsWith("\\\\")
                || home.toString().startsWith("//")) return "";
        try {
            return RuleLoader.selected(home, profile).snapshot(4, RuleLoader.Role.COORDINATOR).digest();
        } catch (IOException | SecurityException unavailable) {
            return "";
        }
    }

    private static String lock(Path paper) {
        try {
            return LeanToolchains.readLock(paper).map(tag -> LeanToolchains.choose(tag).version()).orElse("pending");
        } catch (IOException invalid) {
            return "unresolved";
        }
    }

    private static String label(String lock) {
        return switch (lock) {
            case "pending" -> reportText("未锁定，请在重放前固定具体版本");
            case "unresolved" -> reportText("无法核实，请核对 lean-toolchain");
            default -> lock + (LeanToolchains.choose(lock).prerelease() ? reportText("（预发布版）") : "");
        };
    }

    private static Optional<Draft> read(PaperStore store, String id, int edition) throws IOException {
        var bytes = store.readEvidence(id, path(edition), Formalization.readBudget());
        if (bytes.isEmpty()) return Optional.empty();
        String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.get())).toString();
        int end = text.indexOf('\n');
        if (!text.startsWith(HEADER) || end < HEADER.length()) throw new IOException();
        // Preserve a Windows checkout's header verbatim for unchanged saves and compare-and-set writes.
        String separator = text.charAt(end - 1) == '\r' ? "\r\n" : "\n";
        String lock = text.substring(HEADER.length(), end + 1 - separator.length());
        int split = lock.indexOf(RULES);
        String rules = split < 0 ? "" : lock.substring(split + RULES.length());
        if (split >= 0) {
            if (!rules.matches("[0-9a-f]{64}")) throw new IOException();
            lock = lock.substring(0, split);
        }
        if (!lock.equals("pending") && !lock.equals("unresolved")) {
            try {
                var tag = LeanToolchains.choose(lock);
                if (tag.version().equals("stable") || !tag.version().equals(lock)) throw new IOException();
            } catch (IllegalArgumentException invalid) {
                throw new IOException();
            }
        }
        String source = text.substring(end + 1);
        validate(source);
        return Optional.of(new Draft(lock, rules, separator, source));
    }

    private record Draft(String lock, String rules, String separator, String source) {
        byte[] bytes() {
            return (HEADER + lock + (rules.isEmpty() ? "" : RULES + rules) + separator + source).getBytes(UTF_8);
        }

        String provenance(String currentLock, String currentRules, boolean showDigest) {
            var text = new StringBuilder(reportText("保存时版本锁  ·  ")).append(label(lock));
            if (!currentLock.equals(lock)) text.append(reportText("\n版本锁有变化，请在当前环境重新核对依赖和证明。"));
            if (rules.isEmpty()) text.append(reportText("\n草稿未记录第 4 步规范版本，请重新核对。"));
            else if (currentRules.isEmpty()) text.append(reportText("\n当前无法比对第 4 步规范。"));
            else if (!rules.equals(currentRules)) {
                text.append(reportText("\n第 4 步规范已变化。"));
                if (showDigest) text.append(reportText("草稿保存于 ")).append(rules, 0, 12).append(reportText("。"));
                text.append(reportText("请按新规范重查结论清单与目标映射。"));
            }
            return text.toString();
        }
    }

    private record View(int edition, boolean editable, String lock, Optional<Draft> draft, Optional<Draft> comparison) {
        String summary(String rules) {
            var text = new StringBuilder(reportText("Lean 源码  ·  第 ")).append(edition).append(reportText(" 版"))
                    .append(editable ? reportText("  ·  本机草稿") : reportText("  ·  只读"))
                    .append(reportText("\n本篇当前版本锁  ·  ")).append(label(lock));
            if (draft.isEmpty()) {
                text.append(reportText("\n本版尚无 Lean 草稿。"))
                        .append(editable ? reportText("请在本机编辑框中手写或粘贴源码后保存。") : reportText("请切换到最新可编辑稿。"));
            } else {
                Draft saved = draft.get();
                text.append('\n').append(saved.provenance(lock, rules, true));
                text.append('\n').append(LeanScan.describe(saved.source, comparison.map(Draft::source).orElse(null)));
                if (edition > 1) {
                    text.append(reportText("\n与上一版草稿比较  ·  "))
                            .append(comparison.map(old -> difference(old.source, saved.source).message)
                                    .orElse(reportText("无可读的上一版草稿")));
                }
            }
            if (rules.isEmpty()) text.append(reportText("\n第 4 步规范未就绪，请检查所选规范及摘录的核准状态。"));
            else text.append(reportText("\n第 4 步规范  ·  ")).append(rules, 0, 12)
                    .append(reportText("\n待核对  ·  ")).append(StepReport.required(4).stream().sorted()
                            .map(check -> reportText(check.description())).collect(Collectors.joining(reportText("、"))));
            return text.append(reportText(DISCLAIMER)).toString();
        }
    }

    private record Difference(String message, boolean sameLines) {}

    private static Difference difference(String previous, String current) {
        if (previous.equals(current)) return new Difference(reportText("源码相同"), true);
        var before = previous.lines().iterator();
        var after = current.lines().iterator();
        int line = 1;
        while (before.hasNext() && after.hasNext()) {
            if (!before.next().equals(after.next())) return new Difference(reportText("首处差异在第 ") + line + reportText(" 行"), false);
            line++;
        }
        return before.hasNext() || after.hasNext() ? new Difference(reportText("首处差异在第 ") + line + reportText(" 行"), false)
                : new Difference(reportText("仅行尾换行有变化"), true);
    }
}
