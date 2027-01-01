package com.xenoamess.cyan_potion.laevateinn.letters;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Private per-edition cover letters. Only the native editor receives the draft text. */
public final class LetterDesk {
    private static final String EDITION = "请先保存并选择一个论文版本，再准备英文投稿附信。";
    private static final String TOOL = "\\b(?:AI|artificial\\s+intelligence|LLMs?|large\\s+language\\s+models?|ChatGPT|Codex)\\b";
    private static final Pattern AI = Pattern.compile("(?i)" + TOOL);
    // These declarations cannot be established from a cover letter or an archived manuscript alone.
    private static final Pattern NO_AI = Pattern.compile("(?i)\\b(?:no|without|never|not)\\b[^.!?;]{0,60}" + TOOL
            + "|" + TOOL + "[^.!?;]{0,60}\\b(?:never|not)\\s+(?:been\\s+)?(?:used|involved|employed)\\b");
    private static final Pattern ATTACHMENT = Pattern.compile("(?i)\\b(?:attach(?:ed|ing|ments?)?|enclos(?:e|ed|ing|ures?)"
            + "|supplement(?:al|ary)\\s+(?:materials?|files?|data|appendi(?:x|ces)))\\b");
    private static final Pattern DECLARATION = Pattern.compile("(?i)\\b(?:all\\s+(?:co-?)?authors?|on\\s+behalf\\s+of"
            + "|(?:we|I|authors?)\\s+(?:hereby\\s+)?(?:confirm|declare|certify|affirm|agree|consent)"
            + "|conflicts?\\s+of\\s+interest|competing\\s+interests?|no\\s+(?:external\\s+)?funding"
            + "|not\\s+under\\s+consideration)\\b");
    private static final String LETTER = """
            Dear Editors of %s,

            Please consider the manuscript “%s” for publication as %s.

            [Explain the contribution and the assumptions of the main result.]

            [Explain why this work fits the journal and its readers.]

            [Describe any preprints and related manuscripts.]

            [Check the journal's AI policy. If applicable, name the tools, explain their purpose and
            which parts of the research or writing they affected, and describe how the authors
            verified the work. Put any required disclosure where the journal requests it.]

            Thank you for your consideration.

            Sincerely,
            [Author to sign personally]
            """;

    private LetterDesk() {}

    /** Read-only diagnostics. Never returns names, paths, title or letter text. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1 || edition > notebook.store().open(paperId).versions().size()) return reportText(EDITION);
        Draft draft = load(notebook, paperId, edition, gameHome, profile);
        return draft.summary(draft.text, draft.saved);
    }

    /** Only fixed checklist labels and the edition number may enter the discussion preview. */
    public static String excerpt(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (paperId == null || paperId.isBlank() || edition < 1) return "";
        Draft draft;
        try {
            draft = load(notebook, paperId, edition, gameHome, profile);
        } catch (IOException unavailable) {
            // A missing or unverifiable attachment must not fall back to another edition.
            return "";
        }
        if (!draft.saved || draft.rules.blocked()) return "";
        return "第 " + edition + " 版 · 英文投稿附信检查摘要（未附原文）\n" + draft.checklist(draft.text)
                + "\n仅依据模板与关键词，尚未核实期刊要求、声明和实际研究过程。";
    }

    /** Provide a bound, editable English letter for a single archived edition. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Draft draft = load(notebook, paperId, edition, gameHome, profile);
        return draft.header() + "\n" + draft.text;
    }

    /** Private snapshot for local editing. Its binding changes with the edition, profile, rules or letter. */
    public record SavedLetter(int edition, String text, String binding) {
        @Override public String toString() { return "Private cover letter"; }
    }

    /** Load an editable draft without the header. Never substitute a template or imply submission consent. */
    public static Optional<SavedLetter> saved(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Draft draft = load(notebook, paperId, edition, gameHome, profile);
        if (!draft.saved || draft.rules.blocked()) return Optional.empty();
        return Optional.of(new SavedLetter(edition, draft.text, draft.binding()));
    }

    /** Save the edited body locally. A stale editor cannot replace a newer letter or another edition. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome,
                              Path profile, String form) throws IOException {
        if (form == null) throw new IOException("请填写英文附信。");
        Draft draft = load(notebook, paperId, edition, gameHome, profile);
        if (draft.rules.blocked()) throw new IOException(draft.rules.notice);
        String[] parts = form.split("\\R", 2);
        if (parts.length != 2 || !parts[0].equals(draft.header())) {
            throw new IOException("请保留附信首行。若稿件、草稿、投稿目标或投稿规范已变，请重新打开核对。");
        }
        String body = parts[1].strip();
        if (!validBody(body)) throw new IOException("请填写有效的英文附信。");
        ProfileFiles.updateCoverLetter(draft.profile, draft.file, old -> {
            if (draft.saved != old.isPresent()
                    || draft.saved && !java.util.Arrays.equals(old.orElseThrow(), draft.text.getBytes(UTF_8))) {
                throw new IOException("附信已在别处更新，请重新打开核对。");
            }
            return body.getBytes(UTF_8);
        });
        return draft.summary(body, true);
    }

    private record Draft(Path profile, String file, int edition, String title, Rules rules, boolean saved, String text,
                         String manuscript) {
        @Override public String toString() { return "Private cover letter"; }

        String header() {
            if (rules.blocked()) return "# 第 " + edition + " 版 · 仅供查阅 · " + rules.notice;
            return "# 第 " + edition + " 版 · 保留此行 · 下方为英文附信草稿 · 仅本机保存 · " + binding();
        }

        String binding() {
            return hash(profile + "\0" + file + "\0" + rules.binding + "\0", text);
        }

        String checklist(String body) {
            var gaps = new ArrayList<String>();
            if (title == null || !body.contains(title)) gaps.add(reportText("英文题名与存档对照"));
            if (body.contains("[Target journal]")) gaps.add(reportText("目标期刊"));
            if (body.contains("[Article type]")) gaps.add(reportText("稿型"));
            if (body.contains("[Explain the contribution")) gaps.add(reportText("实质贡献与定理前提"));
            if (body.contains("[Explain why")) gaps.add(reportText("期刊适配理由"));
            if (body.contains("[Describe any preprints")) gaps.add(reportText("预印本和关联稿"));
            if (body.contains("[Author to sign")) gaps.add(reportText("作者亲签"));
            String prose = LetterScope.withoutQuotedTitle(body, title);
            if (ATTACHMENT.matcher(prose).find()) gaps.add(reportText("附件与实际文件"));
            if (DECLARATION.matcher(prose).find()) gaps.add(reportText("作者声明与本人确认"));
            if (NO_AI.matcher(prose).find()) gaps.add(reportText("AI 使用否定表述与实际记录"));
            boolean disclosure = prose.contains("[Check the journal's AI") || !AI.matcher(prose).find();
            return (gaps.isEmpty() ? reportText("未发现已知占位项。删除占位符不会核实内容。") : reportText("待补或待核对　") + String.join(reportText("、"), gaps))
                    + reportText("\nAI 披露　") + (disclosure ? reportText("未找到明确说明。") : reportText("检测到相关字样，内容未经核实。"));
        }

        String summary(String body, boolean exists) {
            String status = exists ? reportText("已保存本地草稿，文件前缀 ") + file.substring(0, 14)
                    : rules.blocked() ? reportText("未保存，仅供查阅") : reportText("未保存，请打开编辑");
            return reportText("第 ") + edition + reportText(" 版 · 英文投稿附信 · ") + status
                    + "\n" + checklist(body)
                    + reportText("请按期刊最新要求核对工具名称、实际用途、涉及的研究或写作环节、作者复核方式和披露位置。")
                    + "\n" + rules.notice
                    + (exists ? LetterScope.report(manuscript, body, title) : "")
                    + reportText("\n附信未核对附件清单或作者同意。请逐件确认文件及版本，由各作者核实声明。")
                    + reportText("\n逐句核对贡献、定理限制和引用。改投时请重新核对稿型、适配理由及声明。")
                    + reportText("\n仅作起草提示，不代表作者作出声明或签字。未联网，未投稿。");
        }
    }

    private record Target(String journal, String articleType) {
        static final Target UNKNOWN = new Target("[Target journal]", "[Article type]");
        @Override public String toString() { return "Private letter target"; }
    }

    // Derive only the editable address and article type. Never infer a declaration or a signature.
    private static Target target(Notebook notebook, String id, int edition, Path home, Path profile) {
        try {
            var history = new SubmissionLedger(profile).timelines().stream()
                    .filter(t -> t.registration().paperId().equals(id)).toList();
            if (!history.isEmpty()) {
                var latest = SubmissionLedger.asOf(history, Instant.now()).getLast().current();
                // A superseded plan cannot silently revive an earlier survey or another edition's addressee.
                if (!latest.occupiesSlot() || latest.withdrawalRequested()
                        || latest.delivery().edition() != edition) return Target.UNKNOWN;
                var registered = latest.registration();
                return new Target(VenueAutomation.publicLabel(registered.journal()),
                        VenueAutomation.publicLabel(registered.articleType()));
            }
            var snapshot = notebook.researchSnapshot(id);
            if (snapshot.edition() == edition && snapshot.run().isPresent()) {
                // Submission eligibility is independent of the optimization percentage.
                var context = new Stage.Context(notebook, home, profile, snapshot.run().get(), edition,
                        70, snapshot.revision());
                var choice = JournalStage.submissionChoice(context);
                // A route (for example, open access) is not an article type.
                return new Target(choice.journal(), Target.UNKNOWN.articleType());
            }
        } catch (IOException | IllegalArgumentException unavailable) {
            // Unverified or incomplete records leave the local template editable.
        }
        return Target.UNKNOWN;
    }

    private static Draft load(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        int latest = notebook.store().open(paperId).versions().size();
        if (edition < 1 || edition > latest) throw new IOException(EDITION);
        var draft = notebook.draft(paperId, edition);
        String manuscript = draft.map(Notebook.Draft::body).orElse(null);
        String title = draft.map(Notebook.Draft::title)
                .filter(t -> !t.isBlank() && !t.contains("\n") && !t.contains("\r")).orElse(null);
        String source = notebook.store().readVersion(paperId, edition);
        String key = hash(paperId + "\0" + edition + "\0", source);
        // Imported PDFs have the same marker source. Bind those letters to the actual PDF bytes too.
        if (notebook.kind(paperId) == Notebook.Kind.IMPORTED) {
            try {
                byte[] pdf = notebook.store().readPdf(paperId, edition);
                key = hash(key, HexFormat.of().formatHex(sha256().digest(pdf)));
            } catch (IOException unavailable) {
                throw new IOException("无法核对本版导入的 PDF。请检查存档文件及其摘要后再试。");
            }
        }
        Rules rules = rules(gameHome, profile);
        profile = profile.toAbsolutePath().normalize();
        String file = "v" + edition + "-" + key + ".txt";
        var stored = ProfileFiles.readCoverLetter(profile, file);
        if (stored.isEmpty()) {
            var target = edition == latest && !rules.blocked()
                    ? target(notebook, paperId, edition, gameHome, profile) : Target.UNKNOWN;
            String text = LETTER.formatted(target.journal(), title == null ? "[Full manuscript title]" : title,
                    target.articleType()).strip();
            return new Draft(profile, file, edition, title, rules, false, text, manuscript);
        }
        String text;
        try {
            text = UTF_8.newDecoder().decode(ByteBuffer.wrap(stored.get())).toString();
        } catch (java.nio.charset.CharacterCodingException damaged) {
            throw new IOException("已保存的附信不是有效的 UTF-8 文本。请保留原件并从备份恢复。");
        } catch (OutOfMemoryError unavailable) {
            throw new IOException("本机内存不足以完整载入附信，请释放内存后重试。", unavailable);
        }
        if (!validBody(text)) throw new IOException("已保存的附信为空或含无效字符。请保留原件并核对备份。");
        return new Draft(profile, file, edition, title, rules, true, text, manuscript);
    }

    private record Rules(String binding, String notice, boolean blocked) {}

    private static Rules rules(Path home, Path profile) {
        var loader = RuleLoader.selected(home, profile);
        try {
            String revision = loader.selectionRevision();
            Rules current;
            try {
                var snapshot = loader.snapshot("journal_delivery", RuleLoader.Role.COORDINATOR);
                String guidance = snapshot.privateSource() ? reportText("\n本次使用私人规范中已核准的摘录。")
                        : LetterScope.guidance(snapshot.text());
                current = new Rules(snapshot.digest() + "\0" + revision,
                        reportText("本次读取投稿规范 ") + snapshot.digest().substring(0, 12) + reportText("。") + guidance, false);
            } catch (IOException | SecurityException missing) {
                if (loader.isPrivate()) throw missing;
                current = new Rules(revision, reportText("投稿规范不可用，请检查公共规范包。"), false);
            }
            if (revision.equals(loader.selectionRevision())) return current;
        } catch (IOException | SecurityException unavailable) {
            // Preserve access to the local draft. Do not expose the private source or loader diagnostics.
        }
        return new Rules("", reportText("投稿规范不可用，请核对规范来源和摘录核准。"), true);
    }

    private static boolean validBody(String body) {
        boolean hasText = body.codePoints().anyMatch(c -> !Character.isWhitespace(c)
                && !Character.isSpaceChar(c) && Character.getType(c) != Character.FORMAT);
        return hasText && body.codePoints().noneMatch(c ->
                Character.getType(c) == Character.SURROGATE
                        || Character.isISOControl(c) && c != '\t' && c != '\r' && c != '\n');
    }

    private static String hash(String prefix, String text) {
        var digest = sha256();
        digest.update(prefix.getBytes(UTF_8));
        return HexFormat.of().formatHex(digest.digest(text.getBytes(UTF_8)));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
