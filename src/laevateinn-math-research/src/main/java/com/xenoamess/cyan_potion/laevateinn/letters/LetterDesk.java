package com.xenoamess.cyan_potion.laevateinn.letters;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Private per-edition cover letters. Only the native editor receives the draft text. */
public final class LetterDesk {
    private static final int LIMIT = 128 * 1024;
    private static final String EDITION = "请先保存并选择一个论文版本，再准备英文投稿附信。";
    private static final Pattern AI = Pattern.compile("(?i)\\b(AI|artificial intelligence|LLMs?|ChatGPT|Codex)\\b");
    private static final String LETTER = """
            Dear Editors of [Target journal],

            Please consider the manuscript “%s” for publication as [Article type].

            [Explain the contribution and the assumptions of the main result.]

            [Explain why this work fits the journal and its readers.]

            [Describe any preprints and related manuscripts.]

            [Check the journal's AI policy and supply any required disclosure.]

            Thank you for your consideration.

            Sincerely,
            [Author to sign personally]
            """;

    private LetterDesk() {}

    /** Read-only diagnostics. Never returns names, paths, title or letter text. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1 || edition > notebook.store().open(paperId).versions().size()) return EDITION;
        Draft draft = load(notebook, paperId, edition, gameHome, profile);
        return draft.summary(draft.text, draft.saved);
    }

    /** Provide a bound, editable English letter for a single archived edition. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        Draft draft = load(notebook, paperId, edition, gameHome, profile);
        return draft.header() + "\n" + draft.text;
    }

    /** Save the edited body locally. A stale editor cannot replace a newer letter or another edition. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome,
                              Path profile, String form) throws IOException {
        if (form == null || form.length() > LIMIT + 256) throw new IOException("请核对附信长度。");
        Draft draft = load(notebook, paperId, edition, gameHome, profile);
        String[] parts = form.split("\\R", 2);
        if (parts.length != 2 || !parts[0].equals(draft.header())) {
            throw new IOException("请保留附信首行。若稿件、草稿或投稿规范已变，请重新打开核对。");
        }
        String body = parts[1].strip();
        if (body.isBlank() || body.getBytes(UTF_8).length > LIMIT || body.codePoints().anyMatch(c ->
                Character.getType(c) == Character.SURROGATE
                        || Character.isISOControl(c) && c != '\t' && c != '\r' && c != '\n')) {
            throw new IOException("请填写有效的英文附信，最多 128 KiB。");
        }
        ProfileFiles.update(draft.profile, "letters", draft.file, old -> {
            if (draft.saved != old.isPresent()
                    || draft.saved && !java.util.Arrays.equals(old.orElseThrow(), draft.text.getBytes(UTF_8))) {
                throw new IOException("附信已在别处更新，请重新打开核对。");
            }
            return body.getBytes(UTF_8);
        });
        return draft.summary(body, true);
    }

    private record Draft(Path profile, String file, int edition, String title, String rules, boolean saved, String text) {
        @Override public String toString() { return "Private cover letter"; }

        String header() {
            return "# 第 " + edition + " 版 · 保留此行 · 下方为英文附信草稿 · 仅本机保存 · "
                    + hash(profile + "\0" + file + "\0" + rules + "\0" + text);
        }

        String summary(String body, boolean exists) {
            var gaps = new ArrayList<String>();
            if (title == null || !body.contains(title)) gaps.add("英文题名与存档对照");
            if (body.contains("[Target journal]")) gaps.add("目标期刊");
            if (body.contains("[Article type]")) gaps.add("稿型");
            if (body.contains("[Explain the contribution")) gaps.add("实质贡献与定理前提");
            if (body.contains("[Explain why")) gaps.add("期刊适配理由");
            if (body.contains("[Describe any preprints")) gaps.add("预印本和关联稿");
            if (body.contains("[Author to sign")) gaps.add("作者亲签");
            boolean disclosure = body.contains("[Check the journal's AI")
                    || !AI.matcher(title == null ? body : body.replace(title, "")).find();
            return "第 " + edition + " 版 · 英文投稿附信 · " + (exists ? "已保存本地草稿，文件前缀 " + file.substring(0, 14) : "未保存，请打开编辑")
                    + "\n" + (gaps.isEmpty() ? "未发现已知占位项。删除占位符不会核实内容。" : "待补或待核对　" + String.join("、", gaps))
                    + "\nAI 披露　" + (disclosure ? "未找到明确说明。" : "检测到相关字样，内容未经核实。")
                    + "请按期刊最新要求确认用途、范围和披露位置。"
                    + "\n" + (rules.isEmpty() ? "投稿规范不可用，请检查公共规范包。" : "本次读取投稿规范 " + rules.substring(0, 12) + "。")
                    + "逐句核对贡献、定理限制和引用。改投时请重新核对稿型、适配理由及声明。"
                    + "\n仅作起草提示，不代表作者作出声明或签字。未联网，未投稿。";
        }
    }

    private static Draft load(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        if (edition < 1 || edition > notebook.store().open(paperId).versions().size()) throw new IOException(EDITION);
        String title = notebook.draft(paperId, edition).map(Notebook.Draft::title)
                .filter(t -> !t.isBlank() && !t.contains("\n") && !t.contains("\r")).orElse(null);
        String source = notebook.store().readVersion(paperId, edition);
        String key = hash(paperId + "\0" + edition + "\0" + source);
        // Imported PDFs have the same marker source. Bind those letters to the actual PDF bytes too.
        if (notebook.kind(paperId) == Notebook.Kind.IMPORTED) {
            Path pdf = notebook.store().pdf(paperId, edition).orElseThrow(() -> new IOException("请先恢复导入的 PDF。"));
            try (var digest = new DigestOutputStream(OutputStream.nullOutputStream(), sha256())) {
                Files.copy(pdf, digest);
                key = hash(key + HexFormat.of().formatHex(digest.getMessageDigest().digest()));
            }
        }
        String rules;
        try {
            rules = new RuleLoader(gameHome.resolve("math_research_public"))
                    .snapshot("journal_delivery", RuleLoader.Role.COORDINATOR).digest();
        } catch (IOException missing) {
            rules = "";
        }
        profile = profile.toAbsolutePath().normalize();
        String file = "v" + edition + "-" + key + ".txt";
        var stored = ProfileFiles.read(profile, "letters", file, LIMIT);
        if (stored.isEmpty()) {
            return new Draft(profile, file, edition, title, rules, false,
                    LETTER.formatted(title == null ? "[Full manuscript title]" : title).strip());
        }
        String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(stored.get())).toString();
        if (text.isBlank()) throw new IOException("已保存的附信为空，请检查本地档案。");
        return new Draft(profile, file, edition, title, rules, true, text);
    }

    private static String hash(String text) {
        return HexFormat.of().formatHex(sha256().digest(text.getBytes(UTF_8)));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
