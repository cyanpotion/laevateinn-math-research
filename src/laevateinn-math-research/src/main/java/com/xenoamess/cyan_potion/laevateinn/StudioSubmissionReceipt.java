package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;

import java.io.IOException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** The native registration remains authoritative. The paper workspace receives only a receipt. */
final class StudioSubmissionReceipt implements StudioDecisions.Dialog {
    private static final Set<String> WITH_EDITION = Set.of("计划", "投稿", "修回", "准备投稿包");
    private static final Pattern UNSAFE = Pattern.compile("[/\\\\@=\\p{C}\\p{Zl}\\p{Zp}]");
    private final ResearchSession session;
    private boolean opened;

    private StudioSubmissionReceipt(ResearchSession session) {
        this.session = session;
    }

    static void open(ResearchSession s) throws IOException {
        if (s.screen != ResearchSession.Screen.REPORT || s.paper == null) {
            s.message = "请在本篇投稿工作区登记回执。";
            return;
        }
        StudioDecisions.handle(s, s.profile, "record_submission", new StudioSubmissionReceipt(s));
    }

    @Override public void edit(String title, String initial, ResearchSession.Edit onConfirm) {
        if (opened) {
            // Attachment approval and package preparation must keep their own native prompts.
            session.edit(title, initial, onConfirm);
            return;
        }
        opened = true;
        int edition = session.edition;
        String form = initial.replace("\n事件=\n", "\n事件=投稿\n")
                .replace("\n版本=\n", "\n版本=" + edition + "\n");
        if (form.contains("\n期刊=\n")) {
            String suggested = StudioSubmissionExport.suggestedJournal(session.notebook, session.installation(),
                    session.profile, session.run, session.paper.id(), edition);
            if (suggested.codePoints().noneMatch(Character::isISOControl))
                form = form.replace("\n期刊=\n", "\n期刊=" + suggested + "\n");
        }
        String hint = "# 按期刊回执修改事件。外审等沿用实际投出版次，保留预填版号即可。\n";
        session.edit("登记回执  ·  仅在本机记录，不会向期刊发送", hint + form, input -> {
            if (input == null) return;
            try {
                var fields = StudioSubmissions.parse(input);
                if (!WITH_EDITION.contains(fields.get("事件")) && Integer.toString(edition).equals(fields.get("版本"))) {
                    input = input.replaceFirst("(?m)^\\h*版本\\h*=\\h*" + edition + "\\h*$", "版本=");
                }
            } catch (StudioSubmissions.FormError invalid) {
                session.message = "未登记。" + invalid.getMessage();
                return;
            }
            onConfirm.accept(input);
        });
    }

    // Use the committed event and its effective delivery, including for corrections to older attempts.
    // Never copy the form, evidence locator, correction reason, attachment paths or article links.
    static boolean copy(ResearchSession s, Path profile, Map<String, String> fields) throws IOException {
        String paper = s.paper.id();
        UUID id = UUID.fromString(fields.get("绑定"));
        var history = new SubmissionLedger(profile).timelines().stream()
                .filter(t -> paper.equals(t.registration().paperId())).toList();
        for (int i = 0; i < history.size(); i++) {
            var attempt = history.get(i);
            Delivery delivery = null;
            for (int j = 0; j < attempt.events().size(); j++) {
                var event = attempt.events().get(j);
                if (event.delivery() != null) delivery = event.delivery();
                if (!id.equals(event.id())) continue;
                if (delivery == null) throw new IOException();
                var registration = attempt.registration();
                int change = 1;
                for (var item : attempt.history()) {
                    if (item.event().id().equals(id)) break;
                    change++;
                }
                String text = "投稿记录 " + (i + 1) + "." + (j + 1) + " · 第 " + change + " 项登记"
                        + (fields.get("更正序号").isEmpty() ? "" : "（更正）")
                        + "\n事件=" + fields.get("事件")
                        + "\n时间=" + (event.at() == null ? "未填写" : event.at())
                        + "\n期刊=" + safe(registration.journal())
                        + "\n稿型=" + safe(registration.articleType())
                        + "\n版本=" + delivery.edition()
                        + "\n稿号=" + safe(delivery.manuscriptNumber())
                        + "\n附件摘要=" + delivery.attachmentSha256()
                        + (event.deadline() == null ? "" : "\n截止=" + event.deadline())
                        + "\n" + (event.confirmed() ? "已记录人工核对。" : "依据待补充或核对。");
                // An unconfirmed entry, old delivery or unrelated update must not clear a pending portal action.
                boolean receipt = event.confirmed() && delivery.edition() == s.edition
                        && (event.type() == Type.SUBMITTED || event.type() == Type.RESUBMITTED);
                String kind = receipt ? "RECEIPT" : "RECORDED";
                var local = SubmissionHistory.read(s.installation(), s.notebook.collection(), paper);
                if (local.entries().stream().anyMatch(row -> row.kind().equals(kind) && row.text().equals(text)))
                    return receipt;
                SubmissionHistory.append(s.installation(), s.notebook.collection(), paper,
                        local.head(), delivery.edition(), kind, text);
                return receipt;
            }
        }
        throw new IOException();
    }

    private static String safe(String value) {
        if (value.isEmpty()) return "";
        try {
            if (StudioSubmissionModel.safe(value) && !UNSAFE.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC)).find()) {
                OutboundMaterial.check(value, false);
                return value;
            }
        } catch (IOException privateValue) {
            // The original remains available in the player's local ledger.
        }
        return "已隐藏";
    }
}
