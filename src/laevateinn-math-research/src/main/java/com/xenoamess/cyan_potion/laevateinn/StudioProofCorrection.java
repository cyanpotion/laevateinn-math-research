package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofCorrection;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.formalization.IsolatedLeanTrial;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/** Keep unverified declarations in the local editor, outside reports and assistant excerpts. */
final class StudioProofCorrection {
    static final String BUTTON = "edit_proof_correction";
    static final String TRIAL = "edit_proof_trial";
    static final String RESULT = "暂存试编结果";
    private static final String REOPEN = "无法核对当前暂存，请重新打开「校对暂存」。";
    private static final String RETRY = "未取得完整试编结果。请核对当前版本和暂存，重新打开「试编暂存」。";
    private final ResearchSession room;
    private final Notebook source;
    private final Paper paper;
    private final int edition;
    private final boolean trial;
    private final ResearchRun run;
    private final UUID owner;
    private final StudioForm.DeclarationChoice declaration = new StudioForm.DeclarationChoice();

    private StudioProofCorrection(ResearchSession room, boolean trial) {
        this.room = room;
        this.trial = trial;
        source = room.notebook;
        paper = room.paper;
        edition = room.edition;
        run = room.run;
        owner = trial ? room.advisor.selectedAccount().orElse(null) : null;
    }

    static boolean available(ResearchSession s) {
        return s.editor != null && s.progress.isEmpty() && s.paper != null && s.kind == Notebook.Kind.NOTES
                && s.edition > 0 && s.edition == s.paper.versions().size() && ProofCorrection.editable(s.run)
                && s.run.id().equals(s.paper.id()) && !s.automating();
    }

    private boolean selected() {
        return room.screen == ResearchSession.Screen.ASSISTANTS && room.helperPage == 0
                && room.notebook == source && room.paper == paper && room.edition == edition;
    }

    static void open(ResearchSession room, Path home, boolean trial) {
        var desk = new StudioProofCorrection(room, trial);
        if (!desk.selected() || !available(room)) throw new IllegalStateException();
        room.async("正在读取本机暂存证明…", () -> {
            try {
                if (trial && desk.owner != null) {
                    var files = desk.scratch(home);
                    if (files.isPresent()) return () -> desk.previewFiles(home, files.get());
                }
                var draft = ProofCorrection.open(desk.source, desk.paper.id(), desk.edition, home, room.profile);
                return () -> desk.choose(draft, Integer.toString(draft.size()), "");
            } catch (ProofCorrection.Unavailable unavailable) {
                return () -> desk.notice(unavailable.getMessage());
            } catch (IOException | RuntimeException failure) {
                return () -> desk.notice(trial ? RETRY : REOPEN);
            }
        });
    }

    private record FilesPreview(String revision, Notebook.Harness mode, Optional<String> lock, ProofScratch.Draft files) {
        @Override public String toString() { return "Unverified Lean preview"; }
    }

    // Unlike paperMode(), a local preview must never bind a mode to a legacy paper.
    private Optional<FilesPreview> scratch(Path home) throws IOException {
        var mode = source.harness(paper.id());
        if (mode.isEmpty() || room.advisor.selectedAccount().filter(owner::equals).isEmpty()) return Optional.empty();
        String revision = Stage.revisionOf(source, paper.id());
        var store = new ProofScratch(room.profile, paper.id(), revision, owner.toString(), mode.get().name());
        var files = store.load();
        if (files.isEmpty()) return Optional.empty();
        var context = new Stage.Context(source, home, room.profile, run, edition, 70, revision);
        context.ensureCurrent();
        if (!ProofStage.usesSources(context)) return Optional.empty();
        return Optional.of(new FilesPreview(revision, mode.get(), LeanToolchains.readLock(paper.directory()), files.get()));
    }

    private void previewFiles(Path home, FilesPreview preview) {
        if (!selected() || !available(room) || room.form.showing()) return;
        if (!owner.equals(room.advisor.selectedAccount().orElse(null)) || !run.equals(room.run)) {
            notice("账号或研究记录已变化，未试编。请重新打开「试编暂存」。");
            return;
        }
        String solution = preview.files().solution();
        if (solution.isBlank()) {
            notice("本版源码草稿中还没有 Solution.lean，未试编。");
            return;
        }
        confirmTrial(solution, "将在本机隔离环境中试编本版未核定的 Solution.lean 草稿。",
                "正在隔离副本中试编 Solution.lean…", () -> {
                    if (scratch(home).filter(preview::equals).isEmpty())
                        return "账号、版本或草稿已变化，未试编。请重新预览。";
                    String result = IsolatedLeanTrial.compile(paper.directory(), solution);
                    return scratch(home).filter(preview::equals).isPresent() ? result : RETRY;
                });
    }

    private void notice(String message) {
        if (!selected()) return;
        if (trial) {
            room.reportFromHere(message);
            room.reportTitle = RESULT;
            room.message = "本机试编不核定证明，不改稿，不外发。";
        } else room.message = message;
    }

    private void choose(ProofCorrection draft, String initial, String warning) {
        if (!selected() || !available(room) || room.form.showing()) return;
        String range = "（1 至 " + draft.size() + "）";
        String title = trial ? "试编暂存  ·  " + warning + "从首项开始，试编前几项" + range + "？确认后仅预览。"
                : "校对暂存  ·  " + warning + "请输入声明序号" + range + "。默认只校对证明。"
                        + "需要修改命题时，请勾选「修改声明」。";
        room.edit(title, initial, input -> {
            int number;
            try {
                number = Integer.parseInt(input.strip());
            } catch (NumberFormatException invalid) {
                number = 0;
            }
            if (number < 1 || number > draft.size()) {
                choose(draft, input, trial ? "项数无效。" : "序号无效。");
                return;
            }
            load(draft, number);
        });
        if (!trial) room.form.declarationChoice(declaration);
    }

    private void load(ProofCorrection draft, int number) {
        if (!selected() || !available(room)) {
            notice(trial ? RETRY : REOPEN);
            return;
        }
        room.async(trial ? "正在构建前 " + number + " 项的试编预览…" : "正在读取第 " + number + " 项证明…", () -> {
            try {
                if (trial) {
                    String preview = draft.trialPreview(number);
                    if (preview == null || preview.isBlank() || preview.codePointCount(0, preview.length()) > 5_000_000)
                        return () -> notice("无法完整显示试编预览，未运行。请减少项数后重试。");
                    return () -> confirmTrial(draft, number, preview);
                }
                String text = declaration.enabled() ? draft.declarationTemplate(number) : draft.template(number);
                return () -> edit(draft, number, text, "");
            } catch (IOException | RuntimeException failure) {
                return () -> notice(trial ? RETRY : REOPEN);
            }
        });
    }

    private void confirmTrial(ProofCorrection draft, int number, String preview) {
        if (!selected() || !available(room)) return;
        // Even a tiny solution needs the tall form so a double click on the count cannot start Lean.
        String shown = preview.length() > 90 ? preview : preview + "\n\n—— Solution.lean 预览结束 ——\n";
        confirmTrial(shown, "将用本机非隔离的 Lean 工具运行前 " + number + " 项受限证明。",
                "正在本机试编前 " + number + " 项暂存证明…", () -> {
                    // Revalidate the entire snapshot, including unselected items, before launching a local tool.
                    if (!preview.equals(draft.trialPreview(number)))
                        return "暂存已变化，未试编。请重新打开「试编暂存」。";
                    return draft.trial(number);
                });
    }

    @FunctionalInterface
    private interface Trial {
        String run() throws IOException, InterruptedException;
    }

    private void confirmTrial(String shown, String guidance, String progress, Trial action) {
        long beforePreview = room.revision();
        room.edit("试编暂存  ·  " + guidance
                + "只试编，不核定、不改稿、不外发。\n请核对完整的 Solution.lean，保持原样后确认。"
                + "若不信任本机环境，请取消。", shown, input -> {
            if (!room.renderedAfter(beforePreview) || !selected() || !available(room) || !shown.equals(input)) {
                notice("预览尚未显示或内容已变化，未试编。请重新打开「试编暂存」。");
                return;
            }
            room.async(progress, () -> {
                try {
                    String result = action.run();
                    return () -> notice(result == null || result.isBlank() ? RETRY : result);
                } catch (ProofCorrection.Unavailable unavailable) {
                    return () -> notice(unavailable.getMessage());
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    return () -> notice("本次试编已中止。");
                } catch (IOException | RuntimeException failure) {
                    return () -> notice(RETRY);
                }
            });
        });
    }

    private void edit(ProofCorrection draft, int number, String text, String warning) {
        if (!selected()) return;
        if (!available(room)) {
            copyOnly(text);
            return;
        }
        boolean modify = declaration.enabled();
        String title = modify ? "修正第 " + number + " 项声明  ·  " + warning
                + "可修改第二行的命题和第三行起的证明。请保留声明名和 := by。\n"
                + "请复查命题与原文结论是否等价，核对后续证明的依赖。仅本机暂存，不核定、不外发。"
                : "校对第 " + number + " 项  ·  " + warning
                        + "从第三行起修改证明。确认后仅在本机暂存，不验证、不外发。";
        room.edit(title, text, input -> {
            if (!selected() || !available(room)) {
                copyOnly(input);
                return;
            }
            room.saveCorrection(() -> {
                try {
                    if (modify) {
                        draft.saveDeclaration(number, input);
                        return () -> notice("第 " + number + " 项声明已暂存，未核定、未外发。请复查等价性和后续依赖。");
                    }
                    draft.save(number, input);
                    return () -> notice("第 " + number + " 项暂存证明已保存在本机，尚未验证，未外发。");
                } catch (ProofCorrection.InvalidEdit invalid) {
                    return () -> edit(draft, number, input, invalid.getMessage() + "\n");
                } catch (IOException | RuntimeException failure) {
                    return () -> copyOnly(input);
                }
            });
        });
    }

    private void copyOnly(String input) {
        if (selected()) room.edit("仅供复制  ·  " + REOPEN + "请先复制本次输入，关闭此框不会保存。", input,
                ignored -> room.message = REOPEN);
    }
}
