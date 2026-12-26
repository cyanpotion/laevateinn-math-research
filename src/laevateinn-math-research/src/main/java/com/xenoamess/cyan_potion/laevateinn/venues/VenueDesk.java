package com.xenoamess.cyan_potion.laevateinn.venues;

import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Local, edition-bound journal comparison. No network, payment or submission authority. */
public final class VenueDesk {
    private VenueDesk() {}

    /** Review-only discussion material from this edition. Never consult the shared submission ledger. */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        String revision = revision(notebook, paperId, edition);
        String text = new VenueStore(profile, paperId, revision).read().form();
        if (text.isBlank()) return "";
        try {
            var form = VenueForm.parse(text, paperId, revision);
            return VenueReport.excerpt(form.request(), edition, LocalDate.now());
        } catch (IllegalArgumentException invalid) {
            throw new IOException("选刊表内容无效，请先在本机核对。");
        }
    }

    /** Re-evaluate the evidence against today's rules and plans. Never reserve a place. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        String revision = revision(notebook, paperId, edition);
        var snapshot = new VenueStore(profile, paperId, revision).read();
        String title = "第 " + edition + " 版  ·  选刊\n";
        if (snapshot.form().isBlank()) {
            return title + "本版尚未录入期刊。请在最新稿填写期刊、发表路线和逐项核查来源。\n"
                    + "其他版本的选刊依据不能直接沿用。已有计划和在投记录仍按论文计入同刊名额。";
        }
        var form = VenueForm.parse(snapshot.form(), paperId, revision);
        var decision = planner(gameHome, profile).compare(form.request());
        String status = form.release() ? "本表选择取消计划。以下比较仅供参考，请核对名额状态。\n" : "";
        if (edition != notebook.store().open(paperId).versions().size())
            status += "历史稿只读。以下按当前政策时效、首投指令和名额重算。\n";
        if (!form.release() && !decision.playerChoice().equals(Optional.ofNullable(form.choice())))
            status += "当前首投指令与本表不同。请在最新稿复核并重新保存。\n";
        return title + status + VenueReport.render(form.request(), decision);
    }

    /** Supply a local editor with the full evidence and an optimistic concurrency token. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        var snapshot = new VenueStore(profile, paperId, revision(notebook, paperId, edition)).read();
        return "绑定=" + snapshot.token() + "\n"
                + (snapshot.form().isBlank() ? VenueForm.template() : snapshot.form());
    }

    /** Validate and retain the manual policy record. Only this call may update the local plan. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        if (form == null || form.length() > 262_144 || form.lines().limit(5001).count() > 5000)
            return "未保存。请核对选刊表长度。";
        String[] parts = form.replace("\r\n", "\n").split("\n", 2);
        if (parts.length != 2 || !parts[0].matches("绑定=[0-9a-f]{64}"))
            return "未保存。请保留选刊表首行绑定。";
        String revision = revision(notebook, paperId, edition);
        var store = new VenueStore(profile, paperId, revision);
        String token = parts[0].substring("绑定=".length());
        if (!store.read().token().equals(token)) return "未保存。稿件或选刊表已变动，请重新打开。";
        if (edition != notebook.store().open(paperId).versions().size()) return "未保存。请从最新稿打开选刊表。";
        VenueForm input;
        try {
            input = VenueForm.parseForSave(parts[1], paperId, revision);
        } catch (IllegalArgumentException invalid) {
            return "未保存。" + invalid.getMessage() + "。";
        }
        var planner = planner(gameHome, profile);
        var before = planner.compare(input.request());
        if (input.release() && (before.registered().isEmpty()
                || !before.registered().get().revision().matches("v[1-9][0-9]*-[0-9a-f]{64}")
                || before.registered().get().submitted()))
            return "未保存。本篇没有可释放的选刊计划。已登记投稿请在投稿记录中处理。";
        return store.save(token, parts[1], () -> {
            try {
                if (edition != notebook.store().open(paperId).versions().size())
                    return "已保存历史版选刊表。稿件已更新，未更改计划。";
                JournalPlanner.Decision decision;
                if (input.release()) {
                    planner.release(before.registered().orElseThrow());
                    return "已释放本篇选刊计划名额。未更改投稿记录。";
                }
                if (input.choice() == null) decision = planner.resumeAutomatic(input.request());
                else decision = planner.override(input.request(), input.choice());
                return "已保存第 " + edition + " 版选刊表。\n" + VenueReport.render(input.request(), decision);
            } catch (IOException | IllegalStateException conflict) {
                return "选刊表已存本机。计划变更未确认，请重新查看选刊报告和投稿记录。";
            }
        });
    }

    private static JournalPlanner planner(Path gameHome, Path profile) throws IOException {
        return new JournalPlanner(profile, new RuleLoader(gameHome.resolve("math_research_public")),
                Clock.systemDefaultZone());
    }

    private static String revision(Notebook notebook, String id, int edition) throws IOException {
        String source = notebook.store().readVersion(id, edition);
        try {
            var hash = MessageDigest.getInstance("SHA-256").digest(source.getBytes(UTF_8));
            return "v" + edition + "-" + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
