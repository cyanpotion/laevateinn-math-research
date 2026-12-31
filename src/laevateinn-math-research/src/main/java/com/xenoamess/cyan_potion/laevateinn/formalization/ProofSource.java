package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Claim;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Inputs;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Inventory;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Tool;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier.require;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Frozen files for a fresh, offline core-Lean project. Never copy a paper's build script or binaries. */
record ProofSource(Inputs inputs, JsonNode config, byte[] payload) {
    private static final String PROJECT = """
            name = "LocalReplay"
            defaultTargets = ["Solution"]
            [[lean_lib]]
            name = "Challenge"
            [[lean_lib]]
            name = "Solution"
            """;
    private static final Set<String> CONFIG_KEYS = Set.of("challenge_module", "solution_module",
            "theorem_names", "definition_names", "permitted_axioms");
    private static final Set<String> MANIFEST_KEYS = Set.of("version", "schemaVersion", "packages", "packagesDir", "name",
            "lakeDir", "fixedToolchain");
    private static final Pattern LINE = Pattern.compile("([^\\r\\n]*+)(?:\\r\\n?|\\n|\\z)");
    private static final Set<String> PREAMBLE = Set.of("module", "import Init", "import Std", "public section",
            "public import Init", "public import Std");
    private static final String THEOREM = "theorem ";
    // Permit @name for explicit arguments. Check only its first character so the full name
    // still passes through the forbidden-word scan, including @sorryAx and qualified names.
    private static final Pattern COMMAND = Pattern.compile(
            "(?U)\\b(?:axiom|sorry|admit|sorryAx|native_decide|run_tac|run_cmd|elab|elab_rules|macro|macro_rules|syntax|"
                    + "unsafe|implemented_by|initialize|builtin_initialize|set_option|def|example|import|"
                    + "partial|theorem|lemma|attribute|opaque|instance|structure|inductive)\\b"
                    + "|@(?![\\p{L}_])|[#\"\\x60]|/-|--");
    private static final String MISSING_PROOF = "Solution 中有定理只写了 by，请为每条声明补齐证明策略。";
    private static final String UNSUPPORTED = "请逐项提供同名、声明头一致的独立 Challenge 和 Solution，"
            + "声明续行和证明策略须缩进，仅使用普通 theorem 证明，不含额外命令或占位。";
    private static final String MISMATCH = "定理与独立清单的目标、声明头或摘要不一致。";
    private static final String COVERAGE = "Challenge 和 Solution 必须逐条覆盖本版独立清单。";
    private static final String TOO_LARGE = "本机重放输入超出单次核验上限。";

    private static final String PRELUDE = "两份 Lean 文件的内置定义前缀不一致。请保留同一版完整前缀，或两份均不使用它。";
    private static final String NUMBER = "([1-9][0-9]{0,9})";
    private static final Pattern LOCATION = Pattern.compile(
            "(?:Challenge|Solution|两份 Lean 文件) 第 " + NUMBER + " (?:项(?:（第 " + NUMBER + " 行）)?|行)");

    // Keep old replay messages intact. A model-facing notice contains no source text or target name.
    private enum Issue {
        EMPTY(UNSUPPORTED, "缺少声明。请补齐与 claims 逐项同名的顶层 theorem。"),
        TOP_LEVEL(UNSUPPORTED, "应以顶层 theorem 开始。请将证明策略缩进，移除额外的顶层命令。"),
        INDENT(UNSUPPORTED, "声明头续行未缩进，或本项缺少 :=。请核对声明边界。"),
        BRACKET(UNSUPPORTED, "声明头括号不匹配。请核对成对的括号和 := 的位置。"),
        SEPARATOR(UNSUPPORTED, "声明头尚未结束。请补齐括号及类型后的 := by。"),
        NAME(MISMATCH, "声明名不合规。请在 theorem 后使用点分隔的合法名称，与 target 保持一致。"),
        TYPE(MISMATCH, "声明头缺少完整类型。请在名称和参数后补齐冒号与命题。"),
        HEADER_COMMAND(MISMATCH, "声明头含不支持的命令或标记。请移除额外命令、属性、引号或行内注释。"),
        DUPLICATE(MISMATCH, "声明名重复。请与前项逐一核对，每个 target 只声明一次。"),
        PLACEHOLDER(UNSUPPORTED, "独立命题须以 := by sorry 结束。请将实际证明放在 Solution。"),
        BY(UNSUPPORTED, "缺少 by。请在 := 后写 by 并补齐证明。"),
        TACTIC(MISSING_PROOF, "在 by 后缺少缩进的证明策略。请在下一行缩进写出证明。"),
        ADMIT(UNSUPPORTED, "证明仍有占位。请将 sorry、admit 或 sorryAx 换成实际证明。"),
        COMMENT(UNSUPPORTED, "含本机无法解析的注释。请改用独立的 -- 注释行。"),
        COMMAND(UNSUPPORTED, "证明含不支持的命令或标记。请移除额外命令、属性或引号。"),
        FEWER(COVERAGE, "起与 Challenge 对不上，声明总数较少。请检查漏项。"),
        MORE(COVERAGE, "起与 Challenge 对不上，声明总数较多。请检查额外的顶层声明。"),
        TARGET(COVERAGE, "声明名与 Challenge 不符。请逐项核对两份文件和 claims 中的 target。"),
        ORDER(MISMATCH, "声明顺序与 Challenge 不符。请按相同的依赖顺序排列两份 Lean 文件。"),
        HEADER(MISMATCH, "声明头与 Challenge 不一致。请逐字对齐参数、类型、空格和分行位置，保留各自的证明。CRLF 和 LF 都算一次换行。"),
        MISSING_TARGET(COVERAGE, "起与 claims 对不上，声明总数较少。请补齐目标，不要删减清单。"),
        EXTRA_TARGET(COVERAGE, "起与 claims 对不上，声明总数较多。请核对清单漏项和额外的顶层声明。"),
        CLAIM_NAME(MISMATCH, "声明名与 claims 的 target 不符。请逐项对齐名称。");

        final String legacy;
        final String detail;

        Issue(String legacy, String detail) {
            this.legacy = legacy;
            this.detail = detail;
        }
    }

    private record Position(String file, int item, int line) {
        LocalProofVerifier.ReviewFailure failure(Issue issue) {
            String at = item == 0 ? file + " 第 " + line + " 行"
                    : file + " 第 " + item + " 项" + (line > 0 ? "（第 " + line + " 行）" : "");
            return new LocalProofVerifier.ReviewFailure(issue.legacy, at + issue.detail);
        }

        void check(boolean valid, Issue issue) throws LocalProofVerifier.ReviewFailure {
            if (!valid) throw failure(issue);
        }
    }

    static boolean recognizes(String gap) {
        if (gap == null) return false;
        if (PRELUDE.equals(gap)) return true;
        var at = LOCATION.matcher(gap);
        if (!at.lookingAt() || Long.parseLong(at.group(1)) > Integer.MAX_VALUE
                || at.group(2) != null && Long.parseLong(at.group(2)) > Integer.MAX_VALUE) return false;
        String detail = gap.substring(at.end());
        for (Issue issue : Issue.values()) if (issue.detail.equals(detail)) return true;
        return false;
    }

    static ProofSource freeze(ProofInputs files, Inventory inventory) throws IOException {
        String lock;
        try {
            lock = files.toolchainLock();
        } catch (IOException invalid) {
            throw new LocalProofVerifier.Diagnostic("无法确认版本锁，请在研究记录中固定本篇 Lean 版本并重新核对。");
        }
        byte[] manifest = required(files, "lake-manifest.json");
        byte[] challenge = required(files, "Challenge.lean");
        byte[] solution = required(files, "Solution.lean");
        byte[] config = required(files, "comparator.json");
        require(manifest.length <= 65536, TOO_LARGE);
        var inputs = new Inputs(lock, sha256(manifest), "Challenge", sha256(challenge),
                "Solution", sha256(solution), sha256(config));
        Map<String, Claim> claims = new HashMap<>();
        Map<String, String> statements = new HashMap<>();
        for (var claim : inventory.claims()) {
            require(DeclarationNames.source(claim.target()), UNSUPPORTED);
            require(claims.putIfAbsent(claim.id(), claim) == null
                    && statements.putIfAbsent(claim.target(), claim.statementSha256()) == null, MISMATCH);
        }
        var deps = JSON.readTree(manifest);
        require(ProofInputs.compatibleManifest(deps), ProofInputs.VERSION_HINT + "。");
        files.checkInputs(Tool.COMPARATOR, inputs, claims);
        var cfg = JSON.readTree(config);
        require(CONFIG_KEYS.containsAll(cfg.properties().stream().map(Map.Entry::getKey).toList())
                && cfg.path("definition_names").isEmpty(), "比较配置仅允许定理目标、模块和公理清单，不能覆盖工具命令。");
        require(deps.path("packages").isEmpty()
                && MANIFEST_KEYS.containsAll(deps.properties().stream().map(Map.Entry::getKey).toList())
                && deps.path("packagesDir").asText(".lake/packages").equals(".lake/packages")
                && deps.path("lakeDir").asText(".lake").equals(".lake"),
                "当前本机重放仅支持无外部依赖、使用默认目录的本篇 Lake 清单。");
        // Older reviewed solutions may order their proofs differently. Bind each digest by target as before.
        var headers = matchingHeaders(challenge, solution, false);
        require(headers.keySet().equals(statements.keySet()), COVERAGE);
        require(headers.equals(statements), MISMATCH);
        var audit = new StringBuilder(new String(solution, UTF_8)).append('\n');
        for (var claim : inventory.claims()) audit.append("#print axioms ").append(claim.target()).append('\n');
        var bytes = new ByteArrayOutputStream();
        for (byte[] file : List.of(PROJECT.getBytes(UTF_8), manifest, challenge, solution, config,
                audit.toString().getBytes(UTF_8))) {
            bytes.writeBytes(Base64.getEncoder().encode(file));
            bytes.write('\n');
        }
        return new ProofSource(inputs, cfg, bytes.toByteArray());
    }

    private static byte[] required(ProofInputs files, String name) throws IOException {
        try {
            return files.read("lean/" + name);
        } catch (IOException missing) {
            throw new LocalProofVerifier.Diagnostic("请检查本篇 lean 目录下的 " + name + " 是否存在、可读且没有链接。");
        }
    }

    Inputs forTool(Tool tool) {
        return tool == Tool.COMPARATOR ? inputs : new Inputs(inputs.toolchain(), inputs.manifestSha256(),
                inputs.challengeModule(), inputs.challengeSha256(), inputs.solutionModule(), inputs.solutionSha256(), "");
    }

    static Map<String, String> challengeHeaders(byte[] challenge) throws IOException {
        require(challenge != null, TOO_LARGE);
        byte[] body = ProofPrelude.body(challenge);
        return headers(body, true, body.length != challenge.length);
    }

    static Map<String, String> matchingHeaders(byte[] challenge, byte[] solution, boolean sameOrder) throws IOException {
        require(challenge != null && solution != null, TOO_LARGE);
        // Only declaration parsing skips bundled definitions. Digests, audit and replay cover both full files.
        byte[] challengeBody = ProofPrelude.body(challenge);
        byte[] solutionBody = ProofPrelude.body(solution);
        if (!Arrays.equals(challenge, 0, challenge.length - challengeBody.length,
                solution, 0, solution.length - solutionBody.length))
            throw new LocalProofVerifier.ReviewFailure(UNSUPPORTED, PRELUDE);
        boolean prelude = challengeBody.length != challenge.length;
        var expected = headers(challengeBody, true, prelude);
        var actual = headers(solutionBody, false, prelude);
        // Keep the original Challenge digests for the inventory. On mismatch only,
        // compare declarations by line, preserving every space and line boundary.
        var signed = expected;
        if (!expected.equals(actual)) {
            expected = headers(challengeBody, true, prelude, true);
            actual = headers(solutionBody, false, prelude, true);
        }
        if (sameOrder) {
            requireTargets(List.copyOf(expected.keySet()), actual.keySet(), false);
            int item = 0;
            for (var entry : expected.entrySet()) {
                new Position("Solution", ++item, 0).check(
                        entry.getValue().equals(actual.get(entry.getKey())), Issue.HEADER);
            }
        } else {
            require(expected.keySet().equals(actual.keySet()), COVERAGE);
            require(expected.equals(actual), MISMATCH);
        }
        return signed;
    }

    static void requireTargets(List<String> expected, Set<String> names, boolean claims) throws IOException {
        var actual = List.copyOf(names);
        if (actual.equals(expected)) return;
        int i = 0;
        while (i < Math.min(expected.size(), actual.size()) && expected.get(i).equals(actual.get(i))) i++;
        var at = new Position(claims ? "两份 Lean 文件" : "Solution", i + 1, 0);
        if (actual.size() < expected.size()) throw at.failure(claims ? Issue.MISSING_TARGET : Issue.FEWER);
        if (actual.size() > expected.size()) throw at.failure(claims ? Issue.EXTRA_TARGET : Issue.MORE);
        at.check(names.equals(Set.copyOf(expected)), claims ? Issue.CLAIM_NAME : Issue.TARGET);
        // Candidate rows carry their own locations and IDs. Only the two Lean modules
        // must agree on declaration order, since later proofs can depend on earlier ones.
        if (!claims) throw at.failure(Issue.ORDER);
    }

    private enum Part { DECLARATION, HEADER, BY, TACTIC, PROOF }

    // A type may contain named arguments, default values and dependent let/have bindings.
    // Keep those assignments in the signed header. Stop before inspecting any tactic text.
    private static final class Header {
        private static final String OPEN = "([{⟨⦃⟦";
        private static final String CLOSE = ")]}⟩⦄⟧";
        private static final Pattern TOKEN = Pattern.compile(
                "(?U)(?<![\\w'.])(?:let|have)I?(?![\\w'])|:=|[()\\[\\]{}⟨⟩⦃⦄⟦⟧]");
        private final StringBuilder stack = new StringBuilder();
        private int bindings;

        int separator(String line, int offset, Position at) throws IOException {
            var tokens = TOKEN.matcher(line).region(offset, line.length());
            while (tokens.find()) {
                char ch = line.charAt(tokens.start());
                int opening = OPEN.indexOf(ch);
                if (opening >= 0) {
                    stack.append(CLOSE.charAt(opening));
                } else if (CLOSE.indexOf(ch) >= 0) {
                    at.check(!stack.isEmpty() && stack.charAt(stack.length() - 1) == ch, Issue.BRACKET);
                    stack.setLength(stack.length() - 1);
                } else if (stack.isEmpty()) {
                    if (ch != ':') bindings++;
                    else if (bindings == 0) return tokens.start();
                    else bindings--;
                }
            }
            return -1;
        }
    }

    // Slice the original text so internal line breaks, indentation and spaces all count toward the digest.
    private static Map<String, String> headers(byte[] bytes, boolean challenge, boolean prelude) throws IOException {
        return headers(bytes, challenge, prelude, false);
    }

    private static Map<String, String> headers(byte[] bytes, boolean challenge, boolean prelude,
                                               boolean compareLines) throws IOException {
        String source = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        var result = new LinkedHashMap<String, String>();
        Part part = Part.DECLARATION;
        var boundary = new Header();
        int start = -1;
        int number = prelude ? (int) ProofPrelude.TEXT.lines().count() : 0;
        String file = challenge ? "Challenge" : "Solution";
        var at = new Position(file, 1, 0);
        var declaration = at;
        var comments = new LeanProofComments();
        var lines = LINE.matcher(source);
        while (lines.find() && lines.start() < source.length()) {
            number++;
            String raw = comments.code(lines.group(1), number);
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("--")) continue;
            boolean indented = !raw.equals(raw.stripLeading());
            if (part == Part.TACTIC || (part == Part.PROOF && indented)) {
                at.check(indented, challenge ? Issue.PLACEHOLDER : Issue.TACTIC);
                at = new Position(file, result.size(), number);
                if (challenge) at.check(line.equals("sorry"), Issue.PLACEHOLDER);
                else checkTactic(line, at);
                part = challenge ? Part.DECLARATION : Part.PROOF;
                continue;
            }
            at = new Position(file, part == Part.BY ? result.size() : result.size() + 1, number);
            String proof = line;
            if (part != Part.BY) {
                if (part == Part.HEADER) {
                    at.check(indented || line.startsWith(":="), Issue.INDENT);
                } else {
                    if (result.isEmpty() && PREAMBLE.contains(line)) continue;
                    // A stray top-level command may come after the last theorem. Do not invent a next item.
                    if (!line.startsWith(THEOREM) && !line.startsWith("public " + THEOREM))
                        throw new Position(file, 0, number).failure(line.startsWith("/-") ? Issue.COMMENT : Issue.TOP_LEVEL);
                    declaration = at;
                    start = lines.start() + raw.indexOf(THEOREM);
                }
                int separator = boundary.separator(raw, Math.max(0, start - lines.start()), at);
                if (separator < 0) {
                    part = Part.HEADER;
                    continue;
                }
                String header = source.substring(start, lines.start() + separator).stripTrailing();
                addHeader(result, compareLines ? header.replace("\r\n", "\n") : header, declaration);
                proof = raw.substring(separator + 2).strip();
                if (proof.isEmpty()) {
                    part = Part.BY;
                    continue;
                }
            }
            if (proof.equals("by")) {
                part = Part.TACTIC;
            } else {
                if (challenge) at.check(proof.equals("by sorry"), Issue.PLACEHOLDER);
                else {
                    at.check(proof.startsWith("by "), Issue.BY);
                    checkTactic(proof, at);
                }
                part = challenge ? Part.DECLARATION : Part.PROOF;
            }
        }
        if (comments.unclosedLine() != 0)
            throw new Position(file, Math.max(1, result.size()), comments.unclosedLine()).failure(Issue.COMMENT);
        at.check(part != Part.TACTIC, challenge ? Issue.PLACEHOLDER : Issue.TACTIC);
        at.check(part != Part.BY, challenge ? Issue.PLACEHOLDER : Issue.BY);
        at.check(part != Part.HEADER, Issue.SEPARATOR);
        at.check(!result.isEmpty() && (part == Part.DECLARATION || part == Part.PROOF), Issue.EMPTY);
        return Collections.unmodifiableMap(result);
    }

    private static void checkTactic(String proof, Position at) throws IOException {
        var token = COMMAND.matcher(proof);
        if (token.find()) throw at.failure(switch (token.group()) {
            case "sorry", "sorryAx", "admit" -> Issue.ADMIT;
            case "--", "/-" -> Issue.COMMENT;
            default -> Issue.COMMAND;
        });
    }

    private static void addHeader(Map<String, String> result, String header, Position at) throws IOException {
        at.check(header.length() > THEOREM.length(), Issue.NAME);
        var name = DeclarationNames.SOURCE.matcher(header).region(THEOREM.length(), header.length());
        at.check(name.lookingAt() && name.end() < header.length()
                && " :({[\r\n".indexOf(header.charAt(name.end())) >= 0, Issue.NAME);
        at.check(header.indexOf(':', name.end()) >= 0 && !header.endsWith(":"), Issue.TYPE);
        at.check(!COMMAND.matcher(header.substring(THEOREM.length())).find(), Issue.HEADER_COMMAND);
        at.check(result.putIfAbsent(name.group(), sha256(header.getBytes(UTF_8))) == null, Issue.DUPLICATE);
    }

    @Override public String toString() { return "Frozen local proof"; }
}
