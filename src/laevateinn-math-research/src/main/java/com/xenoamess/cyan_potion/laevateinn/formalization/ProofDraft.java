package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Data-only, unverified proposal for human review. Never imports a project, writes files or executes Lean.
 * The same generated header is used for both modules. Only the comparator question has a placeholder.
 */
public final class ProofDraft {
    public static final int MAX_DRAFT_CHARS = 2 * 1024 * 1024;
    private static final int SOLUTION_LINES = 10000;
    private static final int SOLUTION_BYTES = 1024 * 1024;
    private static final String TOO_LARGE = "本次候选超出本机重放输入上限。";

    public record Declaration(String target, String statement, String proof) {
        @Override public String toString() { return "Unverified declaration"; }
    }

    private enum Issue {
        FIELDS("只接受 target、statement、proof 三个字符串。"),
        TARGET("target 重复或与清单不符。"),
        LEGACY_SIZE("statement 限 4096 字，proof 限 8192 字。"),
        SIZE("statement 限 4096 字。"),
        LEGACY_STATEMENT("statement 的参数或命题超出支持的语法。请核对变量名、类型和运算。"),
        WRAPPER("statement 含注释或赋值。只写显式参数与冒号结论，证明另填 proof。"),
        TOKEN("statement 含不支持的字符或数字。请使用单行、普通空格和允许的记号，整数最多 18 位。"),
        TOKEN_LIMIT("statement 超过 512 个词法单元。请精简重复表达，不能删去数学条件。"),
        PARENS("statement 的圆括号不配对。请核对参数和内层表达式。"),
        DEPTH("statement 的圆括号超过 32 层。请减少多余嵌套。"),
        NAME("statement 的参数名无效。用单个小写字母或 h 后接一两个小写字母，可加一两位数字。"),
        DUPLICATE("statement 的参数名重复。请给不同的参数取不同名字。"),
        TYPE("statement 的参数类型或前提不受支持。请使用允许的类型和已声明的变量。"),
        COLON("statement 缺少冒号或结论。写作 (n : Nat) : 命题，无参数时直接写冒号和命题。"),
        MAP("statement 的结论未通过检查。请核对映射模板、参数作用域和嵌套，子集右侧须用 List.cons 1 (List.cons 2 List.nil)。"),
        SUM("statement 的结论未通过检查。请核对求和或递推模板、下标和变量作用域。"),
        WORD("statement 的结论未通过检查。请核对内置数对投影的 Nat 参数、全称变量范围及步长比较式。"),
        EXPRESSION("statement 的结论超出支持的语法。请核对常量、运算符和变量作用域。"),
        LEGACY_LINES("proof 展开分支后最多 32 行。"),
        LEGACY_INDUCTION("proof 归纳须指定显式 Nat 或 List Bool 参数，按类型分别写出两支并使用新变量名。"),
        LEGACY_OPTION_INDUCTION("proof 归纳须指定显式 Nat、List Bool 或 List (Option Bool) 参数，按类型分别写出两支并使用新变量名。"),
        INDUCTION("proof 归纳须指定显式 Nat、List Nat、List Bool 或 List (Option Bool) 参数，按类型分别写出两支并使用新变量名。");

        private final String message;
        Issue(String message) { this.message = message; }
    }

    private enum TacticIssue {
        LEGACY("的策略或局部名称无效。请核对允许的策略和当前分支可用的名称。"),
        UNSUPPORTED("的策略或行格式不受支持。每行只写一条允许的策略，去掉空行、注释和分支圆点。"),
        EMPTY("是空行。删除空行，每行写一条策略。"),
        TAB("含制表符。请改用普通空格，归纳分支的缩进由本机生成。"),
        COMMENT("含注释标记。请移除注释，只保留证明策略。"),
        WRAPPER("含证明外层格式。proof 只填策略，去掉代码围栏、声明头和 by。"),
        COMBINED("含策略连接符。每行只写一条策略，按子目标顺序分别完成。"),
        BULLET("以分支圆点开头。请去掉圆点，按子目标顺序逐行写策略。"),
        INDUCTION_HEADER("的 induction 格式无效。首行可写 induction n with 或 induction w with，使用已声明的参数名。"),
        LEGACY_POSITION("的 induction 位置无效。归纳只能用一次，须从 proof 第一行开始。"),
        LEGACY_NESTING("的 induction 位置无效。归纳只可用一次，后面须完整写出两支，不可嵌套。"),
        INDUCTION_POSITION("的 induction 位置无效。请在归纳后完整写出两支，分支策略要向内缩进。"),
        LEGACY_BRANCH("的分支标记位置或格式无效。归纳须从首行开始，列表用 | nil => 和 | cons b t ih =>，自然数用 | zero => 和 | succ k ih =>。"),
        BRANCH("的分支标记位置或格式无效。紧接归纳声明，列表用 | nil => 和 | cons b t ih =>，自然数用 | zero => 和 | succ k ih =>。"),
        CASE("使用了 case 标签。请去掉标签，按子目标顺序写策略。归纳时使用规定的竖线分支。"),
        CASES("使用了不支持的 cases。对 Bool 参数 b 可用 apply Or.elim (Bool.eq_false_or_eq_true b)，再分支引入不同的新名称。"),
        CONSTRUCTOR("的 constructor 带有多余内容。请单独写 constructor，再按顺序完成各子目标。"),
        INTRO_NAME("的 intro 名称无效。用单个小写字母或 h 后接一两个小写字母，末尾可加一两位数字。"),
        INTRO_DUPLICATE("的 intro 名称重复。请用新名称，并同步修改本分支的后续引用。"),
        REFERENCE("的 exact 或 apply 首项引用无效。先写当前可用名称、允许的引理或清单前项全名，再写参数。"),
        EXPRESSION("的 exact 或 apply 表达式无效。请核对括号、运算符、参数名称及其作用域。"),
        SIMP("的 simp 参数无效。可单写 simp，或在 simp、simp only 后加空格和方括号。括号内用逗号分隔有效引用，不带参数或反向箭头。"),
        REWRITE("的 rw 参数无效。rw 后加空格和方括号，用逗号分隔有效引用，可前置 ←。只有获准引理和清单前项可带一至三个局部名称或非负整数。");

        private final String message;
        TacticIssue(String message) { this.message = message; }
        String detail(int line) { return "proof 展开后第 " + line + " 行" + message; }
    }

    /** Only a bounded row, an optional normalized tactic line and fixed guidance may enter a later prompt. */
    public static final class InvalidDeclaration extends IOException {
        private static final Pattern LINE = Pattern.compile("proof 展开后第 ([1-9][0-9]*) 行");
        private final int row;

        /** One-based input position. Never infer this from localized text. */
        public int row() { return row; }

        private InvalidDeclaration(int row, Issue issue) {
            super("第 " + row + " 项未通过检查。" + issue.message);
            this.row = row;
        }

        private InvalidDeclaration(int row, TacticIssue issue, int line) {
            super("第 " + row + " 项未通过检查。" + issue.detail(line));
            this.row = row;
        }

        public static boolean knownDetail(String detail) {
            if (detail == null) return false;
            for (var issue : Issue.values()) if (issue.message.equals(detail)) return true;
            var line = LINE.matcher(detail);
            if (!line.lookingAt() || line.group(1).length() > 5 || Integer.parseInt(line.group(1)) >= SOLUTION_LINES)
                return false;
            String message = detail.substring(line.end());
            for (var issue : TacticIssue.values()) if (issue.message.equals(message)) return true;
            return false;
        }

        /** Validate the historical wording before adapting obsolete grammar hints for a new attempt. */
        public static String currentDetail(String detail) {
            if (!knownDetail(detail)) return "";
            if (Issue.LEGACY_SIZE.message.equals(detail) || Issue.LEGACY_LINES.message.equals(detail))
                return "旧版曾因长度拒收该项。本版请核对命题及整份候选的容量后重试。";
            String induction = "的归纳位置未被旧版接受。本版允许先写其他获准策略，也可多次或嵌套归纳。";
            return detail.replace(TacticIssue.LEGACY_POSITION.message, induction)
                    .replace(TacticIssue.LEGACY_NESTING.message, induction)
                    .replace(TacticIssue.LEGACY_BRANCH.message, TacticIssue.BRANCH.message);
        }
    }

    private static void check(boolean condition, int row, Issue issue) throws InvalidDeclaration {
        if (!condition) throw new InvalidDeclaration(row, issue);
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
    private static final Pattern INDUCTION = Pattern.compile("induction (" + LOCAL + ")(?: generalizing (" + LOCAL + "))? with");
    private static final Pattern SUCCESSOR = Pattern.compile("\\| succ (" + LOCAL + ") (ih[0-9]{0,2}) =>");
    private static final Pattern CONS = Pattern.compile("\\| cons (" + LOCAL + ") (" + LOCAL + ") (ih[0-9]{0,2}) =>");
    private static final Pattern NUMBER = Pattern.compile("[0-9]{1,18}");
    private static final Pattern TOKEN = Pattern.compile(
            "[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)*+|[0-9]{1,18}(?![0-9])|=>|[_():+*/^%=<>≤≥≠∣→↔∧∨¬⊆∀,-]");
    private static final String PASCAL = "(Nat.rec (fun x : Nat => Nat.casesOn x 1 (fun _ => 0)) "
            + "(fun _ f x => Nat.casesOn x 1 (fun y => f y + f (Nat.succ y)))";
    private static final List<String> PASCAL_HEAD = List.copyOf(tokens(PASCAL));
    private static final String POSITIONS = "List.filter (fun %1$s : Nat => BEq.beq (List.getD %2$s %1$s Option.none) %3$s) "
            + "(List.range (List.length %2$s))";
    private static final List<String> POSITION_SLOTS = List.copyOf(tokens(POSITIONS.formatted("j", "p", "value")));
    private static final String ENCODE = "List.map Nat.succ (List.map Bool.toNat %s)";
    private static final String DECODE = "List.map (Nat.beq 2) %s";
    private static final String PARTS = "%s ⊆ List.cons 1 (List.cons 2 List.nil)";
    private static final List<CompositionTerm> COMPOSITIONS = List.of(
            CompositionTerm.of(ENCODE.formatted("x")), CompositionTerm.of(DECODE.formatted("x")),
            CompositionTerm.of(ENCODE.formatted("(" + DECODE.formatted("x") + ")")),
            CompositionTerm.of(DECODE.formatted("(" + ENCODE.formatted("x") + ")")),
            CompositionTerm.of(PARTS.formatted("x")),
            CompositionTerm.of(PARTS.formatted(ENCODE.formatted("x"))));
    private static final String UNFOLD = "simp only [MathCoreV1.words, MathCoreV1.fib] at ih ⊢";
    private static final Set<String> ARITHMETIC = Set.of("+", "-", "*", "/", "^", "%");
    private static final Set<String> BINARY = Set.of("+", "-", "*", "/", "^", "%", "=", "<", ">",
            "≤", "≥", "≠", "∣", "→", "↔", "∧", "∨");
    private static final List<String> CONSTANTS = List.of("Nat", "Int", "Bool", "Prop", "True", "False",
            "true", "false", "Nat.succ", "Nat.pred", "Nat.gcd", "min", "max", "List.sum", "List.range",
            "List", "Option", "Option.some", "Option.none", "List.nil", "List.cons", "List.append", "List.reverse",
            "List.count", "List.length", "List.IsInfix");
    private static final List<String> LEMMAS = List.of("rfl", "True.intro", "False.elim", "Eq.refl",
            "Eq.symm", "Eq.trans", "And.intro", "And.left", "And.right", "Or.inl", "Or.inr", "Iff.rfl",
            "Nat.add_comm", "Nat.add_assoc", "Nat.add_zero", "Nat.zero_add", "Nat.mul_comm", "Nat.mul_assoc",
            "Nat.mul_one", "Nat.one_mul", "Nat.mul_zero", "Nat.zero_mul", "Nat.mul_add", "Nat.add_mul",
            "Nat.le_refl", "Nat.le_trans", "Nat.zero_le", "Nat.succ_ne_zero", "Nat.succ_eq_add_one",
            "Nat.add_succ", "Nat.succ_add", "Nat.mul_succ", "Nat.succ_mul", "Nat.two_mul", "Nat.mul_two",
            "Nat.add_left_comm", "Nat.mul_left_comm", "Nat.pow_zero", "Nat.pow_succ", "Nat.le_add_right",
            "Nat.add_le_add_right", "Nat.succ_le_succ", "Nat.sub_zero", "Nat.sub_self", "Nat.add_sub_cancel",
            "List.range_zero", "List.range_succ", "List.sum_nil", "List.sum_append", "List.sum_singleton",
            "List.map_nil", "List.map_append", "List.map_singleton", "Nat.add_add_add_comm",
            "List.map_id", "List.map_congr_left", "List.map_cons", "List.sum_cons", "List.subset_def", "List.cons_subset",
            "List.append_eq", "List.reverse_append", "List.reverse_cons", "List.append_assoc",
            "List.singleton_append", "List.reverse_reverse", "List.filterMap_reverse", "List.reverse_infix",
            "List.reverse_replicate", "List.count_reverse", "List.count_append", "List.length_reverse",
            "List.count_eq_zero", "List.count_pos_iff", "List.count_eq_countP", "List.countP_map", "Function.comp_def",
            "List.countP_eq_length_filter", "List.count_cons", "List.range_succ_eq_map", "List.countP_cons",
            "List.count_filter", "List.count_range", "List.getElem?_append",
            "List.drop_drop", "List.take_append_drop", "List.length_take_of_le", "Nat.le_of_not_ge", "List.cons_ne_nil",
            "imp_not_comm", "Or.elim", "Exists.elim", "List.eq_nil_or_concat", "Bool.eq_false_or_eq_true");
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
                target 各段以英文字母开头，后接字母、数字或下划线，可用点分隔。避开关键字、内核原语和公理名。
                statement 单行，只写显式 (a b : Nat) (h : a = b) 等参数与冒号结论，无参数如 : True。
                变量名用单个小写字母或 h 后接一两个小写字母，可加一两位数字。支持圆括号、整数、
                算术、= ≠ < ≤ > ≥ ∣ → ↔ ∧ ∨ ¬，常量限 %s。
                另准许 List.replicate 2 后接变量或布尔值，次数只能写 2。List.filterMap 只接受 id 后接列表变量或括号内的列表。
                对布尔列表 w 逐项取反可写 List.map Bool.not w，只接受这个固定函数后接一个变量。
                内置定义只可在结论中使用 Prod.fst (MathCoreV1.words n)、Prod.snd (MathCoreV1.words n)，
                或将 words 换成 fib。n 为显式 Nat 参数。words 依次列总步长 n−1 和 n 的布尔词，
                初始为无词与仅有空词，下一层分别在前层前加 true 和本层前加 false 后拼接。fib 从 (0,1) 递推为 (b,a+b)。
                允许一个 (∀ w : List Bool, 命题)。范围内可用 Bool.toNat (Nat.beq (List.count true w + List.length w) n)，
                或将第一个比较量加一，写成 (Nat.succ (List.count true w + List.length w))。证明须核对词表无重无漏。
                对列表全称目标可用 apply List.rec。含内置定义的自然数归纳后继支可单写 %s 以展开定义。
                例如 (w : List (Option Bool)) : List.length (List.filterMap id (List.reverse w)) = List.length (List.filterMap id w)
                可用 rw [List.filterMap_reverse, List.length_reverse] 证明。
                布尔词和有序组成可用 %s（false 变 1，true 变 2）和 %s（判断部件是否为 2）。
                两式只接已绑定变量，或互套一次并给内式加括号。%s 要求每项都是 1 或 2，
                左侧只用已绑定变量或正向映射，两种都可以加括号。证明双射需验证范围和双向还原。若涉及权重，还需证明部件之和等于原词权重。
                若要证明映射后恢复原列表，可用 List.map_id 和 List.map_congr_left 化为逐元素相等，
                用 List.subset_def 展开取值限制，再用 Or.elim 分情况。只能在确有该限制时使用，不能擅加前提。
                List.getD p i Option.none 按从 0 起的下标取值，默认值只能写 Option.none。列表用变量或括号内的列表，下标用变量或自然数。
                List.take i w 取前 i 项，List.drop i w 去掉前 i 项。下标只用 0、1、i、(i + 1)、(List.length l) 或
                (List.length l + 1)，i、l 须已绑定。列表用变量或括号内的列表。标记下标 i 的 false 可写
                List.take 1 (List.drop i w) = List.cons false List.nil。若证明切分互逆，需恢复原词和原下标，反向需恢复两侧列表。
                在 List (Option Bool) 中按值列出位置，只接受固定模板 %s。
                j 须为新名称，两处 p 须为同一变量。匹配值也可用 Option.none、(Option.some false) 或 (Option.some b)，b 已绑定。
                List.map Option.some 只接一个列表变量或括号内的上述筛选。每条引理须在清单中有独立目标。
                若 h 用显式 List.append 给出分解，处理 List.count 时优先试 simp [h]。
                若目标使用显式 List.append，而重写引理（如 List.take_append_drop）匹配 ++，先用 List.append_eq 改写。
                用 List.countP_eq_length_filter 时核对筛选的底层列表。原列表与下标列表不同，须另证计数相等。
                对 0 ≤ i < n 求和可用 List.sum (List.range n) 或 List.sum (List.map (fun i : Nat => 2 * i + 1) (List.range n))。
                同一奇数和也可写作 (Nat.rec 0 (fun i s => s + (2 * i + 1)) n : Nat)。求和上限用已绑定变量，
                也可加一或两层 (Nat.succ n)。索引 i 和累加器 s 须为新名字。求和项只用索引、外层变量、
                自然数、算术运算及下述二项式系数。递归写法中，含加减的求和项须整体加括号。
                二项式系数 C(n,k) 须完整写作 %s n k : Nat)，也可直接放入求和项。
                只替换最后的行列下标，可用变量、0、(n + k) 或它们的一、二层 Nat.succ，如 (Nat.succ (n + k))。
                禁止省略模板或改变递推式，不接受其他函数定义。
                proof 是逐行策略字符串，不含 by、占位、注释、导入、代码围栏或额外命令。
                可用 %s，或 intro h、exact h、apply h、rw [h, ← h2, Nat.succ_mul k k]、simp [h]、simp only [Nat.add_assoc]。
                对 Bool 参数分情况可用 apply Or.elim (Bool.eq_false_or_eq_true b)。按引理的实际顺序逐支完成，
                Lean 4.37.1 中先得到 b = true，再得到 b = false。两支各用不同的新名称引入等式，不写 cases、分支圆点或竖线。
                例如 (b : Bool) : b = false ∨ b = true
                "apply Or.elim (Bool.eq_false_or_eq_true b)\\nintro ht\\nright\\nexact ht\\nintro hf\\nleft\\nexact hf"
                可对显式 Nat、List Nat、List Bool 或 List (Option Bool) 参数多次或嵌套归纳。
                induction 可放在其他允许的策略之后。分支标记与对应的 induction 对齐，分支内策略多缩进两格。
                完成两支后退回原缩进可继续其他目标。自然数用 induction n with，按 | zero => 和 | succ k ih => 分两支。
                若归纳假设须对另一显式 Nat 参数 k 的不同取值成立，可用 induction n generalizing k with。
                列表用 induction w with，按 | nil => 和 | cons b t ih => 分两支，b 为表头，t 为表尾。
                每支至少一行策略。仅第二支可用该支引入的变量和 ih。嵌套时用不同的归纳假设名，如 ih1。
                上面奇数和的递归写法等于 n * n 的示例
                "induction n with\\n| zero => rfl\\n| succ k ih =>\\n  rw [Nat.mul_succ, Nat.succ_mul k k, ← ih, Nat.add_assoc]\\n  rw [← Nat.add_assoc k k 1, ← Nat.two_mul k]"
                证明可引用已绑定变量及 %s。也可按本版清单顺序引用前项已证结论，先列引理再列推论。
                前项目标名须以大写字母开头且含点，写全名，如 exact Example.identity n、rw [Example.identity n]。
                不可在 statement 中引用清单目标。无法忠实表达或证明时报告缺口，禁止弱化命题、增添假设或声称通过。
                """.formatted(String.join(" ", CONSTANTS), UNFOLD, ENCODE.formatted("w"), DECODE.formatted("a"), PARTS.formatted("a"),
                POSITIONS.formatted("j", "p", "(Option.some true)"),
                PASCAL, String.join(" ", SIMPLE), String.join(" ", LEMMAS));
    }

    /** Check the entire inventory before accepting a partial draft. Positions are zero-based. */
    public static Map<String, Integer> validateTargets(List<String> expectedTargets) throws IOException {
        require(expectedTargets != null && !expectedTargets.isEmpty() && expectedTargets.size() <= 1000,
                "请按本版全部目标逐项提供声明候选，每批限 1 至 1000 项。");
        var positions = new HashMap<String, Integer>();
        for (String target : expectedTargets) {
            require(target != null && target.length() <= 240
                    && positions.putIfAbsent(target, positions.size()) == null, "候选目标过长、缺失或重复。");
            require(!NativeLeanCommands.reservedTarget(target), "候选目标与 Lean 内核原语或公理同名，请更换声明名。");
            for (String part : target.split("\\.", -1)) {
                require(SEGMENT.matcher(part).matches() && !RESERVED.contains(part), "请使用普通英文声明名，避开关键字。");
            }
        }
        return Collections.unmodifiableMap(positions);
    }

    public static ProofDraft assemble(List<String> expectedTargets, JsonNode declarations) throws IOException {
        var positions = validateTargets(expectedTargets);
        require(declarations != null && declarations.isArray() && declarations.size() == positions.size(),
                "请按本版全部目标逐项提供声明候选，每批限 1 至 1000 项。");
        var parsed = new HashMap<String, Declaration>();
        boolean needsPrelude = false;
        int index = 0;
        long characters = 0;
        int remainingLines = SOLUTION_LINES - positions.size();
        for (JsonNode item : declarations) {
            index++;
            check(item != null && item.isObject() && item.size() == 3 && item.path("target").isTextual()
                    && item.path("statement").isTextual() && item.path("proof").isTextual(),
                    index, Issue.FIELDS);
            String target = item.get("target").textValue();
            Integer position = positions.get(target);
            check(position != null && !parsed.containsKey(target), index, Issue.TARGET);
            String statement = item.get("statement").textValue();
            String proof = item.get("proof").textValue();
            check(statement.length() <= 4096, index, Issue.SIZE);
            characters += (long) statement.length() + proof.length();
            require(characters <= MAX_DRAFT_CHARS, "候选声明与策略总长度超出本版预览上限。");
            var locals = new HashSet<String>();
            var induction = new HashMap<String, Pattern>();
            statement = normalize(statement);
            var items = new ArrayList<String>();
            var issue = statementIssue(statement, items, locals, induction);
            if (issue != null) throw new InvalidDeclaration(index, issue);
            boolean wordStatement = items.stream().anyMatch(token ->
                    token.equals("MathCoreV1.words") || token.equals("MathCoreV1.fib"));
            needsPrelude |= wordStatement;
            // Lean sees inventory order, even if the model supplied declarations out of order.
            Predicate<String> earlier = ref -> ref.indexOf('.') > 0 && Character.isUpperCase(ref.charAt(0))
                    && positions.getOrDefault(ref, Integer.MAX_VALUE) < position;
            String checked = proof(proof, locals, induction, index, earlier, wordStatement, remainingLines);
            remainingLines -= (int) checked.lines().count();
            parsed.put(target, new Declaration(target, statement, checked));
        }
        if (needsPrelude) {
            require(expectedTargets.stream().noneMatch(t -> t.equals("MathCoreV1") || t.startsWith("MathCoreV1.")),
                    "MathCoreV1 是内置定义的命名空间。请更换候选目标名。");
        }
        return render(expectedTargets.stream().map(parsed::get).toList(), needsPrelude);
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
        var result = new ArrayList<String>();
        return scan(text, result) == null ? result : List.of();
    }

    // The same scanner handles completed statements and partial templates (some end in an open '(').
    private static Issue scan(String text, List<String> result) {
        if (text.contains("--") || text.contains("/-") || text.contains("-/") || text.contains(":="))
            return Issue.WRAPPER;
        var matcher = TOKEN.matcher(text);
        for (int i = 0; i < text.length();) {
            if (text.charAt(i) == ' ') {
                i++;
            } else {
                if (!matcher.region(i, text.length()).lookingAt()) return Issue.TOKEN;
                if (result.size() >= 512) return Issue.TOKEN_LIMIT;
                result.add(matcher.group());
                i = matcher.end();
            }
        }
        return null;
    }

    private static Issue statementIssue(String text, List<String> items, Set<String> locals,
                                        Map<String, Pattern> induction) {
        Issue issue = scan(text, items);
        if (issue != null) return issue;
        int level = 0;
        for (String item : items) {
            if (item.equals("(")) level++;
            if (item.equals(")") && --level < 0) return Issue.PARENS;
        }
        if (level != 0) return Issue.PARENS;
        int i = 0;
        while (i < items.size() && items.get(i).equals("(")) {
            i++;
            var names = new HashSet<String>();
            while (i < items.size() && LOCAL.matcher(items.get(i)).matches()) {
                String name = items.get(i++);
                if (locals.contains(name) || !names.add(name)) return Issue.DUPLICATE;
            }
            if (names.isEmpty()) return Issue.NAME;
            if (i >= items.size() || !items.get(i++).equals(":")) return Issue.COLON;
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
            if (i == items.size() || !expression(items.subList(first, i), locals, ref -> false)) return Issue.TYPE;
            var type = items.subList(first, i);
            if (type.equals(List.of("Nat"))) names.forEach(name -> induction.put(name, SUCCESSOR));
            if (type.equals(List.of("List", "Bool")) || type.equals(List.of("List", "Nat"))
                    || type.equals(List.of("List", "(", "Option", "Bool", ")"))) {
                names.forEach(name -> induction.put(name, CONS));
            }
            locals.addAll(names);
            i++;
        }
        if (i + 1 >= items.size() || !items.get(i).equals(":")) return Issue.COLON;
        var result = items.subList(i + 1, items.size());
        if (expression(result, locals, ref -> false, induction)) return null;
        // Give a fixed hint about the family in use. Never quote a rejected term or guess its value.
        for (String item : result) {
            if (item.equals("(") && ++level > 32) return Issue.DEPTH;
            if (item.equals(")")) level--;
        }
        if (result.contains("MathCoreV1.words") || result.contains("MathCoreV1.fib") || result.contains("∀"))
            return Issue.WORD;
        if (result.contains("Nat.rec") || result.contains("List.range")) return Issue.SUM;
        if (result.contains("⊆") || result.contains("List.map")) return Issue.MAP;
        return Issue.EXPRESSION;
    }

    // Restrict the vocabulary and nesting, leaving elaboration and proof checking to the local verifier.
    private static boolean expression(List<String> items, Set<String> locals, Predicate<String> proofReference) {
        return expression(items, locals, proofReference, null);
    }

    private static boolean expression(List<String> items, Set<String> locals, Predicate<String> proofReference,
                                      Map<String, Pattern> binders) {
        int depth = 0;
        String word = null;
        int scope = -1;
        boolean operand = true;
        for (int i = 0; i < items.size(); i++) {
            String item = items.get(i);
            int composition = compositionEnd(items, i, locals, depth);
            if (item.equals("∀")) {
                // A single, parenthesized word binder. It does not introduce a name in the tactics.
                if (binders == null || word != null || i == 0 || !items.get(i - 1).equals("(")
                        || i + 6 >= items.size() || !items.subList(i + 2, i + 6).equals(List.of(":", "List", "Bool", ",")))
                    return false;
                word = items.get(i + 1);
                if (!LOCAL.matcher(word).matches() || locals.contains(word)) return false;
                locals = new HashSet<>(locals);
                locals.add(word);
                scope = depth;
                i += 5;
            } else if (item.equals("Prod.fst") || item.equals("Prod.snd")) {
                if (binders == null || depth >= 32 || !operand || i + 4 >= items.size()
                        || !items.get(i + 1).equals("(") || !items.get(i + 4).equals(")")
                        || !endOfTerm(items, i + 4) || binders.get(items.get(i + 3)) != SUCCESSOR) return false;
                String function = items.get(i + 2);
                if (!function.equals("MathCoreV1.words") && !function.equals("MathCoreV1.fib")) return false;
                i += 4;
                operand = false;
            } else if (item.equals("Bool.toNat")) {
                if (scope < 0 || !operand) return false;
                i = weightIndicator(items, i, word, binders, depth);
                if (i < 0) return false;
                operand = false;
            } else if (composition >= 0) {
                i = composition;
                operand = false;
            } else if (pascalHead(items, i)) {
                i = pascal(items, i, locals::contains, depth);
                if (i < 0) return false;
                operand = false;
            } else if (item.equals("(")) {
                if (++depth > 32) return false;
                operand = true;
            } else if (item.equals(")")) {
                if (depth == scope) {
                    locals.remove(word);
                    scope = -1;
                }
                if (operand || --depth < 0) return false;
            } else if (item.equals("¬") || operand && item.equals("-")) {
                if (!operand) return false;
            } else if (BINARY.contains(item) || depth > 0 && item.equals(":")) {
                if (operand) return false;
                operand = true;
            } else if (item.equals("List.getD")) {
                // Validate the shape here. The ordinary expression walk still checks the list itself.
                if (!optionLookup(items, i, locals)) return false;
                operand = true;
            } else if (item.equals("List.take") || item.equals("List.drop")) {
                if (!slice(items, i, locals)) return false;
                operand = true;
            } else if (item.equals("List.filter")) {
                i = positions(items, i, locals, depth);
                if (i < 0) return false;
                operand = false;
            } else if (item.equals("List.map") && i + 2 < items.size() && items.get(i + 1).equals("Option.some")) {
                i += 2;
                if (items.get(i).equals("(")) {
                    i = positions(items, i + 1, locals, depth + 1);
                    if (i < 0 || ++i >= items.size() || !items.get(i).equals(")")) return false;
                } else if (!locals.contains(items.get(i))) return false;
                if (!endOfTerm(items, i)) return false;
                operand = false;
            } else if (item.equals("List.replicate") || item.equals("List.filterMap")) {
                // The size and projection are literals. Neither head may be passed as a function.
                if (i + 2 >= items.size()) return false;
                String fixed = items.get(++i);
                String arg = items.get(i + 1);
                if (item.equals("List.replicate")) {
                    if (!fixed.equals("2") || !locals.contains(arg) && !arg.equals("true") && !arg.equals("false")) {
                        return false;
                    }
                } else if (!fixed.equals("id") || !locals.contains(arg) && !arg.equals("(")) {
                    return false;
                }
                operand = true;
            } else if (item.equals("List.map") && i + 2 < items.size() && items.get(i + 1).equals("Bool.not")) {
                if (!locals.contains(items.get(i + 2))) return false;
                i += 2;
                operand = false;
            } else if (item.equals("List.map") || item.equals("Nat.rec")) {
                i = finiteSum(items, i, locals, depth);
                if (i < 0) return false;
                operand = false;
            } else {
                if (!Character.isDigit(item.charAt(0)) && !CONSTANTS.contains(item) && !locals.contains(item)
                        && !proofReference.test(item)) return false;
                operand = false;
            }
        }
        return !operand && depth == 0;
    }

    // In a word-count statement the only tests needed are weight = n and weight + 1 = n.
    private static int weightIndicator(List<String> items, int start, String word, Map<String, Pattern> binders, int depth) {
        if (start + 4 >= items.size()) return -1;
        boolean successor = items.get(start + 4).equals("Nat.succ");
        if (depth + (successor ? 3 : 2) > 32) return -1;
        String weight = "(List.count true " + word + " + List.length " + word + ")";
        var shape = tokens("Bool.toNat (Nat.beq " + (successor ? "(Nat.succ " + weight + ")" : weight));
        int index = start + shape.size();
        if (index + 1 >= items.size() || !items.subList(start, index).equals(shape)
                || binders.get(items.get(index)) != SUCCESSOR || !items.get(index + 1).equals(")")
                || !endOfTerm(items, index + 1)) return -1;
        return index + 1;
    }

    private static boolean endOfTerm(List<String> items, int last) {
        if (last + 1 == items.size()) return true;
        String next = items.get(last + 1);
        return next.equals(")") || next.equals(":") || BINARY.contains(next);
    }

    // Match only these two maps, their inverse compositions and the fixed subset predicate.
    // Additional grouping never changes stored bytes or permits an arbitrary application.
    private record CompositionTerm(List<String> shape, boolean subset) {
        static CompositionTerm of(String text) {
            var shape = List.copyOf(tokens(text));
            return new CompositionTerm(shape, shape.contains("⊆"));
        }

        int end(List<String> items, int at, Set<String> locals, int depth) {
            // A subset's left side may be bare or grouped. All other outer parentheses
            // are counted by the usual expression loop. Each inner argument still needs
            // its mandatory delimiters, even when the author adds more pairs around it.
            int left = at;
            if (subset) while (at < items.size() && items.get(at).equals("(")) at++;
            int outer = at - left;
            if (depth + outer > 32) return -1;
            depth += outer;
            int[] groups = new int[3]; // deepest shape: encode(decode(x))
            int open = 0;
            for (String expected : shape) {
                if (at < 0) return -1;
                if (expected.equals("⊆")) {
                    at = close(items, at, outer);
                    depth -= outer;
                }
                if (at < 0 || at >= items.size()) return -1;
                if (expected.equals("(")) {
                    int start = at;
                    while (at < items.size() && items.get(at).equals("(")) at++;
                    int count = at - start;
                    depth += count;
                    if (count == 0 || depth > 32) return -1;
                    groups[open++] = count;
                } else if (expected.equals(")")) {
                    int count = groups[--open];
                    at = close(items, at, count);
                    depth -= count;
                } else if (expected.equals("x") || expected.equals("Nat.succ") || expected.equals("Bool.toNat")) {
                    int start = at;
                    while (at < items.size() && items.get(at).equals("(")) at++;
                    int count = at - start;
                    if (depth + count > 32 || at == items.size()) return -1;
                    String actual = items.get(at++);
                    if (expected.equals("x") ? !locals.contains(actual) : !expected.equals(actual)) return -1;
                    at = close(items, at, count);
                } else if (!expected.equals(items.get(at++))) return -1;
            }
            return at > 0 && endOfTerm(items, at - 1) ? at - 1 : -1;
        }

        private static int close(List<String> items, int at, int count) {
            while (count-- > 0) {
                if (at >= items.size() || !items.get(at++).equals(")")) return -1;
            }
            return at;
        }
    }

    private static int compositionEnd(List<String> items, int at, Set<String> locals, int depth) {
        if (at + 1 >= items.size()) return -1;
        String first = items.get(at), next = items.get(at + 1);
        if (!first.equals("List.map") && !next.equals("⊆") && !first.equals("(")) return -1;
        if (at > 0) {
            String previous = items.get(at - 1);
            if (!previous.equals("(") && !previous.equals(":") && !previous.equals("¬")
                    && !BINARY.contains(previous)) return -1;
        }
        for (var term : COMPOSITIONS) {
            if (first.equals("(") && !term.subset()) continue;
            int end = term.end(items, at, locals, depth);
            if (end >= 0) return end;
        }
        return -1;
    }

    // Look ahead only. The expression walk still checks nesting, vocabulary and scope inside parentheses.
    private static int listArgumentEnd(List<String> items, int list, Set<String> locals) {
        if (list >= items.size()) return -1;
        if (items.get(list).equals("(")) {
            int open = 1;
            while (open > 0 && ++list < items.size()) {
                if (items.get(list).equals("(")) open++;
                else if (items.get(list).equals(")")) open--;
            }
            return open == 0 ? list : -1;
        }
        return locals.contains(items.get(list)) ? list : -1;
    }

    private static boolean optionLookup(List<String> items, int at, Set<String> locals) {
        int list = listArgumentEnd(items, at + 1, locals);
        if (list < 0 || list + 2 >= items.size()) return false;
        String index = items.get(list + 1);
        return (locals.contains(index) || NUMBER.matcher(index).matches())
                && items.get(list + 2).equals("Option.none") && endOfTerm(items, list + 2);
    }

    // Only 0, 1, i, (i + 1), (List.length l) and (List.length l + 1) can index a slice.
    private static boolean slice(List<String> items, int at, Set<String> locals) {
        int i = at + 1;
        if (i >= items.size()) return false;
        String index = items.get(i++);
        if (index.equals("(")) {
            boolean length = i < items.size() && items.get(i).equals("List.length");
            if (length) i++;
            if (i >= items.size() || !locals.contains(items.get(i++))) return false;
            if (i + 1 < items.size() && items.get(i).equals("+") && items.get(i + 1).equals("1")) i += 2;
            else if (!length) return false;
            if (i >= items.size() || !items.get(i++).equals(")")) return false;
        } else if (!locals.contains(index) && !index.equals("0") && !index.equals("1")) return false;
        int end = listArgumentEnd(items, i, locals);
        return end >= 0 && endOfTerm(items, end);
    }

    // Match every token, including both occurrences of the list and the new, non-escaping index.
    // The predicate and the range each add two levels of parentheses to the surrounding term.
    private static int positions(List<String> items, int at, Set<String> locals, int depth) {
        if (depth + 2 > 32 || at + POSITION_SLOTS.size() > items.size()) return -1;
        String index = items.get(at + POSITION_SLOTS.indexOf("j"));
        String list = items.get(at + POSITION_SLOTS.indexOf("p"));
        if (!LOCAL.matcher(index).matches() || locals.contains(index) || !locals.contains(list)) return -1;
        int match = at + POSITION_SLOTS.indexOf("value");
        String value = "Option.none";
        if (items.get(match).equals("(")) {
            String flag = items.get(match + 2);
            if (!flag.equals("true") && !flag.equals("false") && !locals.contains(flag)) return -1;
            value = "(Option.some " + flag + ")";
        }
        var expected = tokens(POSITIONS.formatted(index, list, value));
        int end = at + expected.size();
        return !expected.isEmpty() && end <= items.size() && items.subList(at, end).equals(expected)
                && endOfTerm(items, end - 1) ? end - 1 : -1;
    }

    // The entire closed Pascal recursor counts against the token and depth limits.
    // Internal binders never enter the scope of either index.
    private static boolean pascalHead(List<String> items, int at) {
        return items.get(at).equals("(") && at + PASCAL_HEAD.size() <= items.size()
                && items.subList(at, at + PASCAL_HEAD.size()).equals(PASCAL_HEAD);
    }

    private static int pascal(List<String> items, int at, Predicate<String> bound, int depth) {
        if (depth + 4 > 32) return -1;
        int row = naturalIndex(items, at + PASCAL_HEAD.size(), bound, depth + 1, true);
        if (row < 0) return -1;
        int col = naturalIndex(items, row + 1, bound, depth + 1, true);
        return col >= 0 && col + 3 < items.size()
                && items.subList(col + 1, col + 4).equals(List.of(":", "Nat", ")")) ? col + 3 : -1;
    }

    // Up to two successors of a bound variable. Pascal indices also allow zero and n + k.
    private static int naturalIndex(List<String> items, int at, Predicate<String> bound, int depth, boolean pascal) {
        int successors = 0;
        while (at + 1 < items.size() && items.get(at).equals("(") && items.get(at + 1).equals("Nat.succ")) {
            if (++successors > 2 || ++depth > 32) return -1;
            at += 2;
        }
        if (at >= items.size()) return -1;
        String arg = items.get(at);
        if (pascal && arg.equals("(")) {
            if (depth >= 32 || at + 4 >= items.size() || !items.get(at + 2).equals("+")
                    || !items.get(at + 4).equals(")") || !bound.test(items.get(at + 1))
                    || !bound.test(items.get(at + 3))) return -1;
            at += 4;
        } else if (!bound.test(arg) && !(pascal && arg.equals("0"))) return -1;
        while (successors-- > 0) {
            if (++at >= items.size() || !items.get(at).equals(")")) return -1;
        }
        return at;
    }

    // The index cannot escape the lambda or shadow a theorem binder.
    private static int finiteSum(List<String> items, int at, Set<String> locals, int depth) {
        boolean map = items.get(at).equals("List.map");
        int open = at + (map ? 1 : 2);
        if (depth >= 32 || open + 7 >= items.size() || !items.get(open).equals("(")
                || !items.get(open + 1).equals("fun")) return -1;
        String index = items.get(open + 2);
        if (!LOCAL.matcher(index).matches() || locals.contains(index)) return -1;
        if (map) {
            if (at < 2 || !items.get(at - 2).equals("List.sum") || !items.get(at - 1).equals("(")
                    || !items.subList(open + 3, open + 6).equals(List.of(":", "Nat", "=>"))) return -1;
        } else {
            String acc = items.get(open + 3);
            if (!items.get(at + 1).equals("0") || !LOCAL.matcher(acc).matches() || locals.contains(acc)
                    || acc.equals(index) || !items.subList(open + 4, open + 7).equals(List.of("=>", acc, "+"))) return -1;
        }
        int nested = 0;
        boolean operand = true;
        for (int i = open + (map ? 6 : 7); i < items.size(); i++) {
            String token = items.get(i);
            if (pascalHead(items, i)) {
                if (!operand) return -1;
                i = pascal(items, i, name -> locals.contains(name) || index.equals(name), depth + 1 + nested);
                if (i < 0) return -1;
                operand = false;
            } else if (token.equals("(")) {
                nested++;
                if (!operand || depth + 1 + nested > 32) return -1;
            } else if (token.equals(")")) {
                if (operand) return -1;
                if (nested == 0) {
                    if (!map) return naturalIndex(items, i + 1, locals::contains, depth, false);
                    if (i + 2 >= items.size() || !items.get(i + 1).equals("(")
                            || !items.get(i + 2).equals("List.range")) return -1;
                    int end = naturalIndex(items, i + 3, locals::contains, depth + 1, false);
                    return end >= 0 && end + 2 < items.size() && items.get(end + 1).equals(")")
                            && items.get(end + 2).equals(")") ? end + 1 : -1;
                }
                nested--;
            } else if (ARITHMETIC.contains(token)) {
                // In a recursive step, s + i - j elaborates as (s + i) - j, not s + (i - j).
                if (operand || !map && nested == 0 && (token.equals("-") || token.equals("+"))) return -1;
                operand = true;
            } else {
                if (!operand || !index.equals(token) && !locals.contains(token) && !NUMBER.matcher(token).matches()) return -1;
                operand = false;
            }
        }
        return -1;
    }

    private record ProofLine(String text, int indent) {}

    // Record only the changes to each branch. Copying all introduced names at every nesting level
    // could multiply the memory required for a long proof with many parameters.
    private record Scope(Set<String> locals, Map<String, Pattern> variables, List<String> introduced) {
        boolean introduce(String name) {
            if (!locals.add(name)) return false;
            introduced.add(name);
            return true;
        }

        void rewind(int mark) {
            while (introduced.size() > mark) {
                String name = introduced.removeLast();
                locals.remove(name);
                variables.remove(name);
            }
        }
    }

    private record Induction(int indent, int mark, String variable, Pattern step, int marker, boolean second, boolean unfold) {}

    // Only the validated headers and tactics are emitted. Indentation selects a branch, never raw Lean text.
    private static String proof(String input, Set<String> locals, Map<String, Pattern> induction, int row,
                                Predicate<String> earlier, boolean wordStatement, int remainingLines) throws IOException {
        var lines = new ArrayList<ProofLine>();
        boolean flat = true;
        for (String raw : input.replace("\r\n", "\n").split("\n", remainingLines + 1)) {
            int indent = 0;
            while (indent < raw.length() && raw.charAt(indent) == ' ') indent++;
            if (!lines.isEmpty() && indent != lines.getFirst().indent()) flat = false;
            String line = normalize(raw);
            int cut = line.startsWith("| ") ? line.indexOf(" => ") : -1;
            if (cut >= 0) {
                lines.add(new ProofLine(line.substring(0, cut + 3), indent));
                line = line.substring(cut + 4);
                indent += 2;
            }
            lines.add(new ProofLine(line, indent));
            require(lines.size() <= remainingLines, TOO_LARGE);
        }

        // Early forms allowed unindented branch bodies. A new induction starts the next sibling goal.
        var scope = new Scope(locals, induction, new ArrayList<>());
        var stack = new ArrayDeque<Induction>();
        var out = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            var line = lines.get(i);
            String text = line.text();
            boolean header = text.startsWith("induction ");
            while ((!flat || header) && !stack.isEmpty() && line.indent() <= stack.peek().indent() && stack.peek().second()) {
                var frame = stack.pop();
                check(i > frame.marker() + 1, row, Issue.INDUCTION);
                scope.rewind(frame.mark());
                locals.add(frame.variable());
                induction.put(frame.variable(), frame.step());
            }
            if (!stack.isEmpty() && !stack.peek().second() && text.startsWith("|")) {
                var frame = stack.pop();
                var step = frame.step().matcher(text);
                check(i > frame.marker() + 1 && line.indent() == frame.indent() && step.matches(), row, Issue.INDUCTION);
                scope.rewind(frame.mark());
                for (int j = 1; j <= step.groupCount(); j++) check(scope.introduce(step.group(j)), row, Issue.INDUCTION);
                boolean unfold = frame.unfold();
                if (frame.step() == SUCCESSOR) {
                    induction.put(step.group(1), SUCCESSOR);
                    if (wordStatement && step.group(2).equals("ih")) unfold = true;
                } else {
                    induction.put(step.group(2), CONS);
                }
                emit(out, stack.size(), text);
                stack.push(new Induction(frame.indent(), frame.mark(), frame.variable(), frame.step(), i, true, unfold));
                continue;
            }
            check(flat || stack.isEmpty() || line.indent() > stack.peek().indent(), row, Issue.INDUCTION);
            boolean unfold = !stack.isEmpty() && stack.peek().unfold();
            if (!header) {
                if (!unfold || !text.equals(UNFOLD)) tactic(text, scope, earlier, row, i + 1);
                emit(out, stack.size(), text);
                continue;
            }
            var start = INDUCTION.matcher(text);
            if (!start.matches()) throw new InvalidDeclaration(row, TacticIssue.INDUCTION_HEADER, i + 1);
            if (i + 1 == lines.size()) throw new InvalidDeclaration(row, TacticIssue.INDUCTION_POSITION, i + 1);
            String variable = start.group(1);
            var step = induction.get(variable);
            String generalized = start.group(2);
            if (generalized != null) {
                check(step == SUCCESSOR && induction.get(generalized) == SUCCESSOR
                        && !generalized.equals(variable), row, Issue.INDUCTION);
            }
            var base = lines.get(++i);
            check(step != null && base.indent() == line.indent()
                    && base.text().equals(step == CONS ? "| nil =>" : "| zero =>"), row, Issue.INDUCTION);
            emit(out, stack.size(), text);
            emit(out, stack.size(), base.text());
            stack.push(new Induction(line.indent(), scope.introduced().size(), variable, step, i, false, unfold));
            locals.remove(variable);
            induction.remove(variable);
        }
        for (var frame : stack) check(frame.second() && lines.size() > frame.marker() + 1, row, Issue.INDUCTION);
        return out.toString();
    }

    private static void emit(StringBuilder out, int depth, String line) throws IOException {
        if (!out.isEmpty()) out.append('\n');
        require(out.length() + 2 * depth + line.length() <= SOLUTION_BYTES, TOO_LARGE);
        out.repeat("  ", depth).append(line);
    }

    private static boolean reference(String ref, Set<String> locals, Predicate<String> earlier) {
        return locals.contains(ref) || LEMMAS.contains(ref) || earlier.test(ref)
                || ref.endsWith(".symm") && locals.contains(ref.substring(0, ref.length() - 5));
    }

    private static void tactic(String line, Scope scope, Predicate<String> earlier, int row, int number)
            throws InvalidDeclaration {
        var issue = tacticIssue(line, scope, earlier);
        if (issue == null) return;
        if (issue == TacticIssue.UNSUPPORTED) issue = unsupported(line, number);
        throw new InvalidDeclaration(row, issue, number);
    }

    // Refine rejected lines only. The prompt receives a fixed reason and the expanded line number.
    private static TacticIssue unsupported(String line, int number) {
        if (line.isBlank()) return TacticIssue.EMPTY;
        if (line.indexOf('\t') >= 0) return TacticIssue.TAB;
        if (line.startsWith("```") || line.startsWith("~~~") || line.equals(":= by") || line.startsWith(":= by ")) {
            return TacticIssue.WRAPPER;
        }
        if (line.startsWith("·") || line.startsWith("•")) return TacticIssue.BULLET;
        if (line.startsWith("|")) return TacticIssue.BRANCH;
        if (line.contains("--") || line.contains("/-") || line.contains("-/")) return TacticIssue.COMMENT;
        if (line.contains(";")) return TacticIssue.COMBINED;
        int space = line.indexOf(' ');
        return switch (space < 0 ? line : line.substring(0, space)) {
            case "by", "theorem", "lemma" -> TacticIssue.WRAPPER;
            case "induction" -> number == 1 ? TacticIssue.INDUCTION_HEADER : TacticIssue.INDUCTION_POSITION;
            case "nil", "cons", "zero", "succ" -> line.contains("=>") ? TacticIssue.BRANCH : TacticIssue.UNSUPPORTED;
            case "case" -> TacticIssue.CASE;
            case "cases" -> TacticIssue.CASES;
            case "constructor" -> TacticIssue.CONSTRUCTOR;
            default -> TacticIssue.UNSUPPORTED;
        };
    }

    // Validate once. Intro extends the local context for the following lines.
    private static TacticIssue tacticIssue(String line, Scope scope, Predicate<String> earlier) {
        var locals = scope.locals();
        if (SIMPLE.contains(line) || line.equals("apply List.rec")) return null;
        if (line.startsWith("intro ")) {
            for (String name : line.substring(6).split(" ")) {
                if (!LOCAL.matcher(name).matches()) return TacticIssue.INTRO_NAME;
                if (!scope.introduce(name)) return TacticIssue.INTRO_DUPLICATE;
            }
            return null;
        }
        if (line.startsWith("exact ") || line.startsWith("apply ")) {
            var items = tokens(line.substring(6));
            if (items.isEmpty()) return TacticIssue.EXPRESSION;
            if (!reference(items.getFirst(), locals, earlier)) return TacticIssue.REFERENCE;
            return expression(items, locals, ref -> reference(ref, locals, earlier)) ? null : TacticIssue.EXPRESSION;
        }
        boolean rewrite = line.startsWith("rw [");
        if ((rewrite || line.startsWith("simp [") || line.startsWith("simp only [")) && line.endsWith("]")) {
            for (String item : line.substring(line.indexOf('[') + 1, line.length() - 1).split(",", -1)) {
                String ref = normalize(item);
                if (rewrite && ref.startsWith("←")) ref = normalize(ref.substring(1));
                if (reference(ref, locals, earlier)) continue;
                String[] words = ref.split(" ", -1);
                if (!rewrite) return TacticIssue.SIMP;
                if (words.length < 2 || words.length > 4 || !(LEMMAS.contains(words[0]) || earlier.test(words[0])))
                    return TacticIssue.REWRITE;
                for (int i = 1; i < words.length; i++) {
                    if (!locals.contains(words[i]) && !NUMBER.matcher(words[i]).matches())
                        return TacticIssue.REWRITE;
                }
            }
            return null;
        }
        if (line.equals("intro")) return TacticIssue.INTRO_NAME;
        if (line.equals("exact") || line.equals("apply")) return TacticIssue.REFERENCE;
        if (line.startsWith("simp ") || line.startsWith("simp[")) return TacticIssue.SIMP;
        if (line.equals("rw") || line.startsWith("rw ") || line.startsWith("rw[")) return TacticIssue.REWRITE;
        return TacticIssue.UNSUPPORTED;
    }

    private static ProofDraft render(List<Declaration> declarations, boolean needsPrelude) throws IOException {
        var config = JSON.createObjectNode().put("challenge_module", "Challenge").put("solution_module", "Solution");
        var names = config.putArray("theorem_names");
        config.putArray("definition_names");
        var axioms = config.putArray("permitted_axioms");
        Formalization.AXIOMS.stream().sorted().forEach(axioms::add);
        String prelude = needsPrelude ? ProofPrelude.TEXT : "";
        var challenge = new StringBuilder(prelude);
        var solution = new StringBuilder(prelude);
        int lines = (int) prelude.lines().count();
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
        require(lines <= SOLUTION_LINES && files.get("lean/Challenge.lean").length <= 100 * 1024
                && files.get("lean/Solution.lean").length <= SOLUTION_BYTES
                && files.get("lean/comparator.json").length <= 65536, TOO_LARGE);
        return new ProofDraft(declarations, files);
    }
}
