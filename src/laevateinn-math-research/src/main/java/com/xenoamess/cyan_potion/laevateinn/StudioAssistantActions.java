package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewDesk;
import com.xenoamess.cyan_potion.laevateinn.bibdesk.BibDesk;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.crosspaper.SearchDesk;
import com.xenoamess.cyan_potion.laevateinn.ideas.IdeaDesk;
import com.xenoamess.cyan_potion.laevateinn.leandesk.LeanDesk;
import com.xenoamess.cyan_potion.laevateinn.lessonsdesk.LessonDesk;
import com.xenoamess.cyan_potion.laevateinn.letters.LetterDesk;
import com.xenoamess.cyan_potion.laevateinn.meetings.MeetingDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.prior.PriorDesk;
import com.xenoamess.cyan_potion.laevateinn.refdesk.ReferenceDesk;
import com.xenoamess.cyan_potion.laevateinn.revisiondesk.RevisionDesk;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.texdesk.TexDesk;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueDesk;

import java.io.IOException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.Map;
import java.util.regex.Pattern;

import static java.util.Map.entry;

/** Dispatches assistant buttons without retaining a paper, notebook or player profile. */
final class StudioAssistantActions {
    // A local form attached to the review desk, with no independent report or excerpt action.
    static final String PREVIOUS_REVIEW = "auditprevious";
    static final String IDEA_HISTORY = "ideashistory";

    @FunctionalInterface
    private interface Read {
        String apply(Notebook notebook, String paperId, int edition, Path gameHome, Path profile) throws IOException;
    }

    @FunctionalInterface
    private interface Write {
        String apply(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
                throws IOException;
    }

    private record Desk(String title, Read report, Read excerpt, Read template, Write save) { }

    private enum Access { REPORT, EXCERPT, EDIT, IDEA_HISTORY }

    // Reject a suspicious excerpt as a whole. Editing fragments can change a mathematical assertion.
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)[\\p{Cs}\\p{Cf}\\p{Cc}&&[^\\t\\r\\n]]|[\\p{L}\\p{N}._+-]@"
                    + "|orcid\\.org/|\\d{4}[- ]\\d{4}[- ]\\d{4}[- ]\\d{3}[\\dx]|(?<!\\d)\\d{15}[\\dx](?!\\d)"
                    + "|\\.laevateinn\\b|(?:^|[\\s(=:\\x22])(?:\\.{1,2}[/\\\\]|/[\\p{L}._-]+/)"
                    + "|https?://(?:localhost|127\\.0\\.0\\.1|\\[::1])(?:[:/]|$)"
                    + "|file:/{1,3}|\\\\\\\\[^\\s\\\\]+\\\\|(?:~/|/(?:users|home|root|tmp|mnt|var)/)"
                    + "|(?<![a-z])(?:sk-|gh[pousr]_|github_pat_|xox[baprs]-)[a-z0-9_-]{6,}"
                    + "|eyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+"
                    + "|(?:orcid|author|affiliation|e-?mail|account|username|phone|address|passwd|"
                    + "funding|grant(?:[ _-]?(?:no\\.?|id|number))?|api[ _-]?key|token|secret|password|cookie|authorization|"
                    + "姓名|作者|署名|邮箱|机构|地址|电话|手机|账号|帐号|密码|口令|密钥|令牌|凭据|项目号|资助|经费|稿号)"
                    + "[\\x22']?\\s*[:=]");

    private static final Map<String, Desk> DESKS = Map.ofEntries(
            entry("prior", new Desk("前作对照", PriorDesk::report, PriorDesk::excerpt,
                    PriorDesk::template, PriorDesk::save)),
            entry("claims", new Desk("数学结论", ClaimDesk::report, ClaimDesk::excerpt,
                    ClaimDesk::template, ClaimDesk::save)),
            entry("venues", new Desk("期刊选择", VenueDesk::report, VenueDesk::excerpt,
                    VenueDesk::template, VenueDesk::save)),
            entry("auditdesk", new Desk("审稿轮次", ReviewDesk::report, ReviewDesk::excerpt,
                    ReviewDesk::template, ReviewDesk::save)),
            entry("refdesk", new Desk("引用核验", ReferenceDesk::report, ReferenceDesk::excerpt,
                    ReferenceDesk::template, ReferenceDesk::save)),
            entry("leandesk", new Desk("Lean 草稿", LeanDesk::report, LeanDesk::excerpt,
                    LeanDesk::template, LeanDesk::save)),
            entry("texdesk", new Desk("TeX 原稿", TexDesk::report, TexDesk::excerpt,
                    TexDesk::template, TexDesk::save)),
            entry("lessonsdesk", new Desk("研究经验", LessonDesk::report, LessonDesk::excerpt,
                    LessonDesk::template, LessonDesk::save)),
            entry("preprints", new Desk("预印本预检", PreprintDesk::report, PreprintDesk::excerpt,
                    PreprintDesk::template, PreprintDesk::save)),
            entry("letters", new Desk("投稿附信", LetterDesk::report, LetterDesk::excerpt,
                    LetterDesk::template, LetterDesk::save)),
            entry("ideas", new Desk("猜想簿", IdeaDesk::report, IdeaDesk::excerpt,
                    IdeaDesk::template, IdeaDesk::save)),
            entry("meetings", new Desk("圆桌讨论", MeetingDesk::report, MeetingDesk::excerpt,
                    MeetingDesk::template, MeetingDesk::save)),
            entry("crosspaper", new Desk("跨文检索", SearchDesk::report, SearchDesk::excerpt,
                    SearchDesk::template, SearchDesk::save)),
            entry("bibdesk", new Desk("文献库", BibDesk::report, BibDesk::excerpt,
                    BibDesk::template, BibDesk::save)),
            entry("sources", new Desk("资料档案", SourceDesk::report, SourceDesk::excerpt,
                    SourceDesk::template, SourceDesk::save)),
            entry("revisiondesk", new Desk("修订说明", RevisionDesk::report, RevisionDesk::excerpt,
                    RevisionDesk::template, RevisionDesk::save)));

    private StudioAssistantActions() { }

    static String title(String key) {
        Desk desk = key == null ? null : DESKS.get(key);
        if (desk == null) throw new IllegalArgumentException("找不到所选研究助手。");
        return desk.title();
    }

    // Only a candidate for the player's review. Empty means this edition has nothing to offer.
    static String excerpt(String key, Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Desk desk = select(key, notebook, paperId, edition, Access.EXCERPT);
        String material = desk.excerpt().apply(notebook, paperId, edition, gameHome, profile);
        String candidate = checkedExcerpt(material);
        // Another window may have saved or shelved the paper while the report was still open.
        if (!candidate.isEmpty() && (notebook.kind(paperId) == Notebook.Kind.COMPLETED
                || notebook.store().open(paperId).versions().size() != edition)) {
            throw new IOException("稿件已换版或已上架，请重新打开可编辑的最新研究笔记。");
        }
        return candidate;
    }

    static String checkedExcerpt(String material) throws IOException {
        if (material == null) throw new IOException("未取得研究摘录。");
        if (material.isBlank()) return "";
        if (SENSITIVE.matcher(Normalizer.normalize(material, Normalizer.Form.NFKC)).find()) {
            throw new IOException("摘录可能含私人信息或凭据，请在本机核对。");
        }
        OutboundMaterial.check(material, true);
        return material;
    }

    static String report(String key, Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Desk desk = select(key, notebook, paperId, edition, Access.REPORT);
        return desk.report().apply(notebook, paperId, edition, gameHome, profile);
    }

    static String template(String key, Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (IDEA_HISTORY.equals(key)) {
            select("ideas", notebook, paperId, edition, Access.IDEA_HISTORY);
            return IdeaDesk.historyTemplate(notebook, paperId, edition, profile);
        }
        boolean previous = PREVIOUS_REVIEW.equals(key);
        Desk desk = select(previous ? "auditdesk" : key, notebook, paperId, edition, Access.EDIT);
        if (previous) return ReviewDesk.previousTemplate(notebook, paperId, edition, gameHome, profile);
        return desk.template().apply(notebook, paperId, edition, gameHome, profile);
    }

    static String save(String key, Notebook notebook, String paperId, int edition, Path gameHome, Path profile,
                       String form) throws IOException {
        if (IDEA_HISTORY.equals(key)) {
            select("ideas", notebook, paperId, edition, Access.IDEA_HISTORY);
            return IdeaDesk.historyQuery(notebook, paperId, edition, profile, form);
        }
        boolean previous = PREVIOUS_REVIEW.equals(key);
        Desk desk = select(previous ? "auditdesk" : key, notebook, paperId, edition, Access.EDIT);
        if (previous) return ReviewDesk.savePrevious(notebook, paperId, edition, gameHome, profile, form);
        return desk.save().apply(notebook, paperId, edition, gameHome, profile, form);
    }

    // Opening the form and accepting it are separate operations. Another window may have saved a new edition.
    private static Desk select(String key, Notebook notebook, String paperId, int edition, Access access)
            throws IOException {
        Desk desk = key == null ? null : DESKS.get(key);
        if (desk == null) throw new IOException("找不到所选研究助手。");
        var versions = notebook.store().open(paperId).versions();
        if (edition < 1 || edition > versions.size() || versions.get(edition - 1).number() != edition) {
            throw new IOException("请先选择本篇已保存的稿件版本。");
        }
        if (access == Access.IDEA_HISTORY) {
            if (!key.equals("ideas") || edition == versions.size()) throw new IOException("请选择猜想簿的历史版本。");
        } else if (access != Access.REPORT && edition != versions.size()) {
            throw new IOException("历史版本仅供查阅，请打开最新稿件。");
        }
        if (access == Access.EDIT && notebook.kind(paperId) == Notebook.Kind.IMPORTED) {
            switch (key) {
                case "claims", "leandesk", "texdesk", "refdesk", "revisiondesk" ->
                        throw new IOException("导入 PDF 只读。请打开带正文原稿的论文。");
                case "letters", "ideas", "preprints" -> {
                    if (versions.getLast().pdf().isEmpty()) {
                        throw new IOException("找不到本版归档 PDF，请先恢复原件。");
                    }
                }
            }
        }
        return desk;
    }
}
