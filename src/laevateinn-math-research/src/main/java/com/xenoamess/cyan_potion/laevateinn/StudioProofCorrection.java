package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofCorrection;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;

import java.io.IOException;
import java.nio.file.Path;

/** Keep unverified declarations in the local editor, outside reports and assistant excerpts. */
final class StudioProofCorrection {
    static final String BUTTON = "edit_proof_correction";
    private static final String REOPEN = "无法核对当前暂存，请重新打开「校对暂存」。";
    private final ResearchSession room;
    private final Notebook source;
    private final Paper paper;
    private final int edition;

    private StudioProofCorrection(ResearchSession room) {
        this.room = room;
        source = room.notebook;
        paper = room.paper;
        edition = room.edition;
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

    static void open(ResearchSession room, Path home) {
        var desk = new StudioProofCorrection(room);
        if (!desk.selected() || !available(room)) throw new IllegalStateException();
        room.async("正在读取本机暂存证明…", () -> {
            try {
                var draft = ProofCorrection.open(desk.source, desk.paper.id(), desk.edition, home, room.profile);
                return () -> desk.choose(draft, Integer.toString(draft.size()), "");
            } catch (ProofCorrection.Unavailable unavailable) {
                return () -> desk.notice(unavailable.getMessage());
            } catch (IOException | RuntimeException failure) {
                return () -> desk.notice(REOPEN);
            }
        });
    }

    private void notice(String message) {
        if (selected()) room.message = message;
    }

    private void choose(ProofCorrection draft, String initial, String warning) {
        if (!selected() || !available(room)) return;
        room.edit("校对暂存  ·  " + warning + "请输入声明序号（1 至 " + draft.size() + "），确认后查看证明。",
                initial, input -> {
                    int number;
                    try {
                        number = Integer.parseInt(input.strip());
                    } catch (NumberFormatException invalid) {
                        number = 0;
                    }
                    if (number < 1 || number > draft.size()) {
                        choose(draft, input, "序号无效。");
                        return;
                    }
                    load(draft, number);
                });
    }

    private void load(ProofCorrection draft, int number) {
        if (!selected() || !available(room)) {
            notice(REOPEN);
            return;
        }
        room.async("正在读取第 " + number + " 项证明…", () -> {
            try {
                String text = draft.template(number);
                return () -> edit(draft, number, text, "");
            } catch (IOException | RuntimeException failure) {
                return () -> notice(REOPEN);
            }
        });
    }

    private void edit(ProofCorrection draft, int number, String text, String warning) {
        if (!selected()) return;
        if (!available(room)) {
            copyOnly(text);
            return;
        }
        room.edit("校对第 " + number + " 项  ·  " + warning
                + "从第三行起修改证明。确认后仅在本机暂存，不验证、不外发。", text, input -> {
            if (!selected() || !available(room)) {
                copyOnly(input);
                return;
            }
            room.saveCorrection(() -> {
                try {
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
