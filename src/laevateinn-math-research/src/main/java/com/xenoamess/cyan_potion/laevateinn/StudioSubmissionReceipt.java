package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;

import java.io.IOException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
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

    private static final String BACKFILL = "\n本机历史补录，不代表本次网页操作的结果。";
    private static final String REPLACED = "\n此项已由后续更正替代。";

    private record Row(int edition, String key, String text, boolean receipt, boolean replaced) {
        @Override public String toString() { return "Private submission record"; }
    }

    static boolean copy(ResearchSession s, Path profile, Map<String, String> fields) throws IOException {
        String paper = s.paper.id();
        UUID id = UUID.fromString(fields.get("绑定"));
        var rows = records(profile, paper, id);
        if (rows.size() != 1 || rows.getFirst().replaced()) throw new IOException();
        Row row = rows.getFirst();
        var local = SubmissionHistory.read(s.installation(), s.notebook.collection(), paper);
        var prior = copied(local).get(row.key());
        if (prior != null) {
            verify(row, prior);
            return prior.kind().equals("RECEIPT");
        }
        boolean receipt = row.receipt() && row.edition() == s.edition;
        SubmissionHistory.append(s.installation(), s.notebook.collection(), paper,
                local.head(), row.edition(), receipt ? "RECEIPT" : "RECORDED", row.text());
        return receipt;
    }

    // Explicit recovery only. A historical receipt cannot settle an unrelated pending web action.
    static int sync(StudioSubmissionThread thread) throws IOException {
        var rows = records(thread.profile, thread.id, null);
        var collection = thread.book.collection();
        var local = SubmissionHistory.read(thread.home, collection, thread.id);
        var existing = copied(local);
        var missing = new ArrayList<Row>();
        for (Row row : rows) {
            var prior = existing.get(row.key());
            if (prior == null) missing.add(row);
            else verify(row, prior);
        }
        for (Row row : missing) {
            String text = row.text() + BACKFILL + (row.replaced() ? REPLACED : "");
            local = SubmissionHistory.append(thread.home, collection, thread.id,
                    local.head(), row.edition(), "RECORDED", text);
        }
        return missing.size();
    }

    // Legacy copies already have an immutable attempt, event position and registration ordinal.
    // Check their full redacted content before filling any holes. Never match on a manuscript number.
    private static Map<String, SubmissionHistory.Entry> copied(SubmissionHistory.Log log) throws IOException {
        var existing = new HashMap<String, SubmissionHistory.Entry>();
        for (var entry : log.entries()) {
            if (!entry.kind().equals("RECORDED") && !entry.kind().equals("RECEIPT")) continue;
            String key = entry.text().lines().findFirst().orElse("");
            var other = existing.putIfAbsent(key, entry);
            if (other != null && (other.edition() != entry.edition() || !other.text().equals(entry.text())))
                throw new IOException();
        }
        return existing;
    }

    private static void verify(Row row, SubmissionHistory.Entry entry) throws IOException {
        String text = entry.text();
        if (entry.edition() != row.edition() || !(text.equals(row.text())
                || text.equals(row.text() + BACKFILL)
                || row.replaced() && text.equals(row.text() + BACKFILL + REPLACED))) throw new IOException();
    }

    // Replay changes in registration order. A later correction to a delivery must not rewrite
    // the edition or manuscript number that applied when a previous decision was recorded.
    private static List<Row> records(Path profile, String paper, UUID selected) throws IOException {
        var rows = new ArrayList<Row>();
        int number = 0;
        for (var attempt : new SubmissionLedger(profile).timelines()) {
            var registration = attempt.registration();
            if (!paper.equals(registration.paperId())) continue;
            number++;
            var positions = new HashMap<UUID, Integer>();
            var deliveries = new TreeMap<Integer, Delivery>();
            int change = 0;
            for (var item : attempt.history()) {
                change++;
                var event = item.event();
                int position = positions.size() + 1;
                if (item.corrects() != null) {
                    var target = positions.remove(item.corrects());
                    if (target == null) throw new IOException();
                    position = target;
                }
                positions.put(event.id(), position);
                if (event.delivery() == null) deliveries.remove(position);
                else deliveries.put(position, event.delivery());
                if (selected != null && !selected.equals(event.id())) continue;
                var applicable = deliveries.floorEntry(position);
                if (applicable == null) throw new IOException();
                Delivery delivery = applicable.getValue();
                String key = "投稿记录 " + number + "." + position + " · 第 " + change + " 项登记"
                        + (item.corrects() == null ? "" : "（更正）");
                // Exclude evidence locators, correction reasons, attachment paths and article links.
                String text = key + "\n事件=" + StudioSubmissions.label(event.type())
                        + "\n时间=" + (event.at() == null ? "未填写" : event.at())
                        + "\n期刊=" + safe(registration.journal())
                        + "\n稿型=" + safe(registration.articleType())
                        + "\n版本=" + delivery.edition()
                        + "\n稿号=" + safe(delivery.manuscriptNumber())
                        + "\n附件摘要=" + delivery.attachmentSha256()
                        + (event.deadline() == null ? "" : "\n截止=" + event.deadline())
                        + "\n" + (event.confirmed() ? "已记录人工核对。" : "依据待补充或核对。");
                boolean receipt = event.confirmed() && (event.type() == Type.SUBMITTED || event.type() == Type.RESUBMITTED);
                boolean replaced = !event.id().equals(attempt.events().get(position - 1).id());
                rows.add(new Row(delivery.edition(), key, text, receipt, replaced));
            }
        }
        return rows;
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
