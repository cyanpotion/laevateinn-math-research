package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Data-only, unverified proposal for human review. Never imports a project, writes files or executes Lean.
 * The same generated header is used for both modules. Only the comparator question has a placeholder.
 */
public final class ProofDraft {
    public record Declaration(String target, String statement, String proof) {
        @Override public String toString() { return "Unverified declaration"; }
    }

    // This is the Lake manifest format, independent of the player's existing lean-toolchain lock.
    private static final String MANIFEST = """
            {"version":"1.2.0","name":"LocalReplay","lakeDir":".lake","packagesDir":".lake/packages","packages":[],"fixedToolchain":false}
            """;
    private static final Pattern SPACES = Pattern.compile(" +");
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");
    private static final Set<String> RESERVED = Set.of("axiom", "sorry", "admit", "sorryAx", "native_decide",
            "run_tac", "run_cmd", "elab", "macro", "syntax", "unsafe", "implemented_by", "initialize",
            "builtin_initialize", "set_option", "def", "example", "import", "partial", "theorem", "lemma",
            "attribute", "opaque", "instance", "structure", "inductive", "by", "where", "do", "let",
            "module", "namespace", "section", "open", "end", "private", "public", "extern", "IO", "Lean", "System");
    private static final Pattern LOCAL = Pattern.compile("(?:[a-z]|h[a-z]{1,2})[0-9]{0,2}");
    private static final Pattern TOKEN = Pattern.compile(
            "[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)?|[0-9]{1,18}(?![0-9])|[():+*/^%=<>≤≥≠∣→↔∧∨¬-]");
    private static final Set<String> BINARY = Set.of("+", "-", "*", "/", "^", "%", "=", "<", ">",
            "≤", "≥", "≠", "∣", "→", "↔", "∧", "∨");
    private static final List<String> CONSTANTS = List.of("Nat", "Int", "Bool", "Prop", "True", "False",
            "true", "false", "Nat.succ", "Nat.pred", "Nat.gcd", "min", "max");
    private static final List<String> LEMMAS = List.of("rfl", "True.intro", "False.elim", "Eq.refl",
            "Eq.symm", "Eq.trans", "And.intro", "And.left", "And.right", "Or.inl", "Or.inr", "Iff.rfl",
            "Nat.add_comm", "Nat.add_assoc", "Nat.add_zero", "Nat.zero_add", "Nat.mul_comm", "Nat.mul_assoc",
            "Nat.mul_one", "Nat.one_mul", "Nat.mul_zero", "Nat.zero_mul", "Nat.mul_add", "Nat.add_mul",
            "Nat.le_refl", "Nat.le_trans", "Nat.zero_le", "Nat.succ_ne_zero", "Nat.succ_eq_add_one");
    private static final List<String> SIMPLE = List.of("rfl", "trivial", "assumption", "decide", "constructor",
            "left", "right", "contradiction", "symm", "simp");

    private final List<Declaration> declarations;
    private final Map<String, byte[]> files;

    private ProofDraft(List<Declaration> declarations, Map<String, byte[]> files) {
        this.declarations = List.copyOf(declarations);
        this.files = files;
    }

    public List<Declaration> declarations() { return declarations; }

    public Map<String, byte[]> files() {
        var copy = new LinkedHashMap<String, byte[]>();
        files.forEach((name, bytes) -> copy.put(name, bytes.clone()));
        return Collections.unmodifiableMap(copy);
    }

    public static String instructions() {
        return """
                declarations 数组须逐项对应全部 target，无重复、无额外字段。每项示例
                {"target":"Example.identity","statement":"(n : Nat) : n = n","proof":"rfl"}
                target 各段以英文字母开头，后接字母、数字或下划线，可用点分隔。避免关键字。
                statement 单行，只写显式 (a b : Nat) (h : a = b) 等参数与冒号结论，无参数如 : True。
                变量名用单个小写字母或 h 后接一两个小写字母，可加一两位数字。支持圆括号、整数、
                算术、= ≠ < ≤ > ≥ ∣ → ↔ ∧ ∨ ¬，常量限 %s。
                proof 是逐行策略字符串，不含 by、占位、注释、导入、代码围栏或额外命令。最多 32 行。
                可用 %s，或 intro h、exact h、apply h、rw [h, ← h2]、simp [h] 等。
                引用仅限已绑定变量及 %s。无法忠实表达或证明时报告缺口，禁止弱化命题、增添假设或声称通过。
                """.formatted(String.join(" ", CONSTANTS), String.join(" ", SIMPLE), String.join(" ", LEMMAS));
    }

    public static ProofDraft assemble(List<String> expectedTargets, JsonNode declarations) throws IOException {
        require(expectedTargets != null && !expectedTargets.isEmpty() && expectedTargets.size() <= 1000
                && declarations != null && declarations.isArray() && declarations.size() == expectedTargets.size(),
                "请按本版全部目标逐项提供声明候选，每批限 1 至 1000 项。");
        var remaining = new HashSet<String>();
        for (String target : expectedTargets) {
            require(target != null && target.length() <= 240 && remaining.add(target), "候选目标过长、缺失或重复。");
            for (String part : target.split("\\.", -1)) {
                require(SEGMENT.matcher(part).matches() && !RESERVED.contains(part), "请使用普通英文声明名，避开关键字。");
            }
        }
        var parsed = new HashMap<String, Declaration>();
        int index = 0;
        int characters = 0;
        for (JsonNode item : declarations) {
            String at = "第 " + (++index) + " 项";
            require(item != null && item.isObject() && item.size() == 3 && item.path("target").isTextual()
                    && item.path("statement").isTextual() && item.path("proof").isTextual(),
                    at + "只接受 target、statement、proof 三个字符串。");
            String target = item.get("target").textValue();
            require(remaining.remove(target), at + "目标重复或与清单不符。");
            String statement = item.get("statement").textValue();
            String proof = item.get("proof").textValue();
            require(statement.length() <= 4096 && proof.length() <= 8192, at + "候选内容过长。");
            characters += statement.length() + proof.length();
            require(characters <= 2 * 1024 * 1024, "候选声明与策略总长度超出本版预览上限。");
            var locals = new HashSet<String>();
            statement = normalize(statement);
            require(statement(statement, locals), at + "声明超出支持的参数或命题语法。");
            String[] lines = proof.replace("\r\n", "\n").split("\n", -1);
            require(lines.length <= 32, at + "证明策略超过 32 行。");
            for (int n = 0; n < lines.length; n++) {
                lines[n] = normalize(lines[n]);
                require(tactic(lines[n], locals), at + "证明第 " + (n + 1) + " 行不符合策略语法。");
            }
            parsed.put(target, new Declaration(target, statement, String.join("\n", lines)));
        }
        return render(expectedTargets.stream().map(parsed::get).toList());
    }

    private static void require(boolean condition, String message) throws IOException {
        if (!condition) throw new IOException(message);
    }

    // Normalize ASCII spaces only. Never strip hidden controls or line separators to make input valid.
    private static String normalize(String line) {
        if (!line.contains(" ")) return line;
        String compact = SPACES.matcher(line).replaceAll(" ");
        if (compact.equals(" ")) return "";
        return compact.substring(compact.startsWith(" ") ? 1 : 0, compact.length() - (compact.endsWith(" ") ? 1 : 0));
    }

    private static List<String> tokens(String text) {
        if (text.contains("--") || text.contains("/-") || text.contains("-/") || text.contains(":=")) return List.of();
        var matcher = TOKEN.matcher(text);
        var result = new ArrayList<String>();
        for (int i = 0; i < text.length();) {
            if (text.charAt(i) == ' ') {
                i++;
            } else {
                if (!matcher.region(i, text.length()).lookingAt() || result.size() >= 512) return List.of();
                result.add(matcher.group());
                i = matcher.end();
            }
        }
        return result;
    }

    private static boolean statement(String line, Set<String> locals) {
        var items = tokens(line);
        int i = 0;
        while (i < items.size() && items.get(i).equals("(")) {
            i++;
            var names = new HashSet<String>();
            while (i < items.size() && LOCAL.matcher(items.get(i)).matches()) {
                String name = items.get(i++);
                if (locals.contains(name) || !names.add(name)) return false;
            }
            if (names.isEmpty() || i >= items.size() || !items.get(i++).equals(":")) return false;
            int first = i;
            int depth = 0;
            while (i < items.size()) {
                String token = items.get(i);
                if (token.equals("(")) depth++;
                if (token.equals(")")) {
                    if (depth == 0) break;
                    depth--;
                }
                i++;
            }
            if (i == items.size() || !expression(items.subList(first, i), locals, false)) return false;
            locals.addAll(names);
            i++;
        }
        return i < items.size() && items.get(i).equals(":")
                && expression(items.subList(i + 1, items.size()), locals, false);
    }

    // Restrict the vocabulary and nesting, leaving elaboration and proof checking to the isolated verifier.
    private static boolean expression(List<String> items, Set<String> locals, boolean term) {
        int depth = 0;
        boolean operand = true;
        for (String item : items) {
            if (item.equals("(")) {
                if (++depth > 32) return false;
                operand = true;
            } else if (item.equals(")")) {
                if (operand || --depth < 0) return false;
            } else if (item.equals("¬") || operand && item.equals("-")) {
                if (!operand) return false;
            } else if (BINARY.contains(item) || depth > 0 && item.equals(":")) {
                if (operand) return false;
                operand = true;
            } else {
                if (!Character.isDigit(item.charAt(0)) && !CONSTANTS.contains(item) && !locals.contains(item)
                        && !(term && reference(item, locals))) return false;
                operand = false;
            }
        }
        return !operand && depth == 0;
    }

    private static boolean reference(String ref, Set<String> locals) {
        return locals.contains(ref) || LEMMAS.contains(ref)
                || ref.endsWith(".symm") && locals.contains(ref.substring(0, ref.length() - 5));
    }

    private static boolean tactic(String line, Set<String> locals) {
        if (SIMPLE.contains(line)) return true;
        if (line.startsWith("intro ")) {
            for (String name : line.substring(6).split(" ")) {
                if (!LOCAL.matcher(name).matches() || !locals.add(name)) return false;
            }
            return true;
        }
        if (line.startsWith("exact ") || line.startsWith("apply ")) {
            var items = tokens(line.substring(6));
            return !items.isEmpty() && reference(items.getFirst(), locals) && expression(items, locals, true);
        }
        boolean rewrite = line.startsWith("rw [");
        if ((rewrite || line.startsWith("simp [")) && line.endsWith("]")) {
            for (String item : line.substring(rewrite ? 4 : 6, line.length() - 1).split(",", -1)) {
                String ref = normalize(item);
                if (rewrite && ref.startsWith("←")) ref = normalize(ref.substring(1));
                if (!reference(ref, locals)) return false;
            }
            return true;
        }
        return false;
    }

    private static ProofDraft render(List<Declaration> declarations) throws IOException {
        var config = JSON.createObjectNode().put("challenge_module", "Challenge").put("solution_module", "Solution");
        var names = config.putArray("theorem_names");
        config.putArray("definition_names");
        var axioms = config.putArray("permitted_axioms");
        Formalization.AXIOMS.stream().sorted().forEach(axioms::add);
        var challenge = new StringBuilder();
        var solution = new StringBuilder();
        int lines = 0;
        for (var declaration : declarations) {
            names.add(declaration.target());
            String head = "theorem " + declaration.target() + " " + declaration.statement() + " := by";
            challenge.append(head).append(" sorry\n");
            solution.append(head).append('\n');
            lines++;
            for (String tactic : declaration.proof().split("\n")) {
                solution.append("  ").append(tactic).append('\n');
                lines++;
            }
        }
        var files = new LinkedHashMap<String, byte[]>();
        files.put("lean/Challenge.lean", challenge.toString().getBytes(UTF_8));
        files.put("lean/Solution.lean", solution.toString().getBytes(UTF_8));
        files.put("lean/lake-manifest.json", MANIFEST.getBytes(UTF_8));
        files.put("lean/comparator.json", JSON.writeValueAsBytes(config));
        require(lines <= 10000 && files.get("lean/Challenge.lean").length <= 100 * 1024
                && files.get("lean/Solution.lean").length <= 1024 * 1024
                && files.get("lean/comparator.json").length <= 65536, "本次候选超出本机重放输入上限。");
        return new ProofDraft(declarations, files);
    }
}
