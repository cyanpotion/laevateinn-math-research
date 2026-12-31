package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;

/**
 * Step 4 acceptance for a frozen paper. Isolation describes the run, not the mathematics. The trusted local verifier owns the inventory
 * and replay bytes, separate from both model replies and the model-writable paper. The records below
 * describe its normalized JSON, not the output of an arbitrary command or a remote service.
 */
public final class Formalization {
    /** Leave room for decoding, hashing, the other frozen files and the serialized replay. */
    public static int readBudget() {
        Runtime vm = Runtime.getRuntime();
        long available = vm.maxMemory() - vm.totalMemory() + vm.freeMemory();
        return (int) Math.min(Integer.MAX_VALUE - 8L, available / 8);
    }

    static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();
    static final Set<String> AXIOMS = Set.of("propext", "Classical.choice", "Quot.sound");

    private Formalization() {
    }

    /** Independently enumerated manuscript conclusion and its exact normalized Lean statement. */
    public record Claim(String id, String target, String statementSha256, boolean exact) {}

    /**
     * The independent review covers all text, appendices, supplements and unnumbered results.
     * Manuscript keys are relative to manuscript/, including main.tex.
     */
    public record Inventory(String revision, String session, String claimsSha256,
                            Map<String, String> manuscriptSha256, boolean complete,
                            List<String> unresolved, List<Claim> claims) {}

    /** Only the two local checks exist. */
    public enum Tool { LEAN, COMPARATOR }

    /** Exact files and measured Lean toolchain of this invocation. configSha256 is empty for Lean. */
    public record Inputs(String toolchain, String manifestSha256,
                         String challengeModule, String challengeSha256,
                         String solutionModule, String solutionSha256, String configSha256) {}

    /** Per-declaration kernel result, with transitive Solution dependencies and axioms. */
    public record Target(String id, String target, String statementSha256, boolean accepted,
                         boolean replayedFromSource, boolean statementMatches, boolean dependenciesAudited,
                         boolean hasPlaceholders, List<String> missingDefinitions, List<String> axioms) {}

    /**
     * Actual process observation from the local verifier, keeping host and execution platform separate.
     * Record the tool's own argv, without launcher wrappers. For Lean, toolVersion is its exact tag.
     */
    public record Run(Tool tool, Inputs inputs, String toolVersion, String lakeVersion, String host,
                      String platform, boolean local, boolean isolated, boolean cleanBuild,
                      List<String> command, String output, int exitCode, boolean timedOut, List<Target> targets) {}

    /** Runs are bound to the exact independent inventory bytes. Multiple distinct shards are allowed. */
    // The optional native command journal is diagnostic evidence only. It never supplies a proof
    // or replaces the checked per-target runs. Historical replays do not have this field.
    // A reused receipt retains the original process observations. Only the local edition IDs
    // change. The reference is validated against the archived bytes before accepting any run.
    @JsonIgnoreProperties({"nativeAudit", "reusedFrom"})
    public record Replay(String revision, String session, String inventorySha256, List<Run> runs) {}

    /** Execution provenance is retained independently of either mathematical check. */
    public enum Isolation {
        UNKNOWN(""), YES("，已隔离"), NO("，未隔离"), MIXED("，含已隔离与未隔离运行");

        private final String label;

        Isolation(String label) { this.label = label; }

        Isolation including(boolean isolated) {
            Isolation next = isolated ? YES : NO;
            return this == UNKNOWN || this == next ? next : MIXED;
        }
    }

    /** Known IDs and valid results for this revision. An unknown denominator never earns a full receipt. */
    public record Result(boolean inventoryVerified, Set<String> known, Set<String> lean, Set<String> comparator,
                         Set<String> both, List<String> gaps, List<StepReport.Receipt> receipts, Isolation isolation,
                         boolean reused) {
        public Result(boolean inventoryVerified, Set<String> known, Set<String> lean, Set<String> comparator,
                      Set<String> both, List<String> gaps, List<StepReport.Receipt> receipts, Isolation isolation) {
            this(inventoryVerified, known, lean, comparator, both, gaps, receipts, isolation, false);
        }

        public Result(boolean inventoryVerified, Set<String> known, Set<String> lean, Set<String> comparator,
                      Set<String> both, List<String> gaps, List<StepReport.Receipt> receipts) {
            this(inventoryVerified, known, lean, comparator, both, gaps, receipts, Isolation.UNKNOWN);
        }

        public Result {
            known = Set.copyOf(known);
            lean = Set.copyOf(lean);
            comparator = Set.copyOf(comparator);
            both = Set.copyOf(both);
            gaps = List.copyOf(gaps);
            receipts = List.copyOf(receipts);
        }

        /** All known IDs must have both valid checks, with no inventory or run discrepancies. */
        public boolean passed() {
            return inventoryVerified && !known.isEmpty() && known.equals(both) && gaps.isEmpty();
        }

        /** Local coverage only. */
        public String summary() {
            String total = inventoryVerified ? Integer.toString(known.size()) : "?";
            return (inventoryVerified ? "全部 " + total + " 项" : "全文清单未核定，已知 " + known.size() + " 项")
                    + "，Lean " + lean.size() + "/" + total + "，本机 Comparator " + comparator.size() + "/" + total
                    + "，两项同时通过 " + both.size() + "/" + total
                    + (reused ? "，已核对并沿用原版的本机执行记录" : "")
                    + (gaps.isEmpty() ? "" : "，待核事项 " + gaps.size() + " 项") + isolation.label + "，官方核验未执行";
        }

        /** Ordered instructions for the player or the next research step, without command output. */
        public String report() {
            var text = new StringBuilder(summary());
            for (int i = 0; i < gaps.size(); i++) {
                text.append('\n').append(i + 1).append(". ").append(gaps.get(i));
            }
            return text.toString();
        }
    }

    /**
     * Read-only. Supply null for missing trusted evidence. The caller must independently identify
     * the frozen revision and verifier session and retain both artifacts by SHA-256 for audit.
     */
    public static Result verify(Path paperRoot, String revision, String verifierSession,
                                byte[] trustedInventory, byte[] trustedReplay) {
        var claims = new LinkedHashMap<String, Claim>();
        var gaps = new LinkedHashSet<String>();
        var receipts = new ArrayList<StepReport.Receipt>();
        var lean = new Column();
        var comparator = new Column();
        var isolation = Isolation.UNKNOWN;
        boolean reused = false;
        var files = new ProofInputs(paperRoot);
        try {
            require(paperRoot != null && revision != null && !revision.isBlank()
                    && verifierSession != null && !verifierSession.isBlank(), "缺少冻结版本或独立核验会话。请先冻结本稿并建立本机独立核验会话。");
            var inventory = read(trustedInventory, Inventory.class, "全文独立清点");
            require(revision.equals(inventory.revision) && verifierSession.equals(inventory.session),
                    "清单版本或核验会话不符。请在本次会话中重新清点当前冻结稿。");
            var names = new HashSet<String>();
            for (Claim claim : inventory.claims) {
                require(claim != null && !claim.id.isBlank() && !claim.target.isBlank()
                        && claims.putIfAbsent(claim.id, claim) == null && names.add(claim.target),
                        "清单编号或声明目标缺失、重复。请逐项绑定唯一的结论编号与 Lean 声明，再独立清点。");
                if (!claim.exact || !claim.statementSha256.matches("[0-9a-f]{64}")) {
                    gaps.add(claim.id + " · 请对照原文核定假设、量词与边界，重新记录准确声明的摘要。");
                }
            }
            require(!claims.isEmpty(), "全文清单为空。请独立清点正文、附录和补编，登记每条结论。");
            try {
                files.checkInventory(inventory, claims);
            } catch (IOException e) {
                throw new IOException(e.getMessage() + "。请核对稿源及 claims.json，重新独立清点本版全文。", e);
            }
            if (!inventory.complete || !inventory.unresolved.isEmpty()) {
                gaps.add("正文、附录和补编尚未全部清点。请逐处核对未编号结论与补充材料，补齐独立清单。");
                for (String issue : inventory.unresolved) {
                    if (issue != null && !issue.isBlank()) {
                        gaps.add("请复核清单疑点 · " + issue);
                    }
                }
            }
            if (gaps.isEmpty()) {
                receipts.add(receipt(StepReport.Check.INVENTORY, revision, verifierSession, trustedInventory));
            }
            var document = read(trustedReplay, JsonNode.class, "本机重放");
            var replay = readReplay(files, inventory, document);
            reused = document.has("reusedFrom");
            require(revision.equals(replay.revision) && verifierSession.equals(replay.session)
                    && sha256(trustedInventory).equals(replay.inventorySha256), "重放版本、核验会话或清单摘要不符。请用本次会话的清单重新运行两项本机检查。");
            String lock = files.toolchainLock();
            for (Run run : replay.runs) {
                require(run != null, "缺少本机运行记录。请重跑本机核验并保存完整回执。");
                var column = run.tool == Tool.LEAN ? lean : comparator;
                try {
                    checkRun(run, lock);
                    isolation = isolation.including(run.isolated);
                    column.checkVersion(run);
                    Set<String> allowed = files.checkInputs(run, claims);
                    var exports = NativeComparatorReport.checkedExports(run, inventory, allowed);
                    if (exports.isEmpty()) ProofExecution.localDiagnostics(inventory, run);
                    for (Target target : run.targets) {
                        column.add(run, target, claims, allowed, exports, gaps);
                    }
                } catch (IOException e) {
                    gaps.add(label(run.tool) + " · " + e.getMessage() + "。请核对本篇输入与环境，重新运行并保留完整回执。");
                }
            }
        } catch (IOException e) {
            gaps.add(e.getMessage());
        }
        boolean verified = !receipts.isEmpty();
        var both = new LinkedHashSet<String>();
        for (String id : claims.keySet()) {
            if (!lean.seen.contains(id)) {
                gaps.add(id + " · 缺少有效 Lean 源码重放。请用本篇锁定版本从源码重放并保存该目标的内核结果。");
            }
            if (!comparator.seen.contains(id)) {
                gaps.add(id + " · 缺少有效本机 Comparator 比较。请核对目标映射，在本机比较并保存逐项结果。");
            }
            if (lean.valid.containsKey(id) && comparator.valid.containsKey(id)) {
                if (lean.valid.get(id).equals(comparator.valid.get(id))) {
                    both.add(id);
                } else {
                    gaps.add(id + " · 两项检查的声明、证明或依赖版本不一致。请统一源码、依赖与公理清单，再重跑两项检查。");
                }
            }
        }
        boolean passed = verified && gaps.isEmpty() && both.equals(claims.keySet());
        if (passed) {
            receipts.add(receipt(StepReport.Check.LOCAL_PROOFS, revision, verifierSession, trustedReplay));
        }
        return new Result(verified, claims.keySet(), lean.valid.keySet(), comparator.valid.keySet(),
                both, List.copyOf(gaps), receipts, isolation, reused && passed);
    }

    private static String label(Tool tool) {
        return tool == Tool.LEAN ? "Lean" : "本机 Comparator";
    }

    private static StepReport.Receipt receipt(StepReport.Check check, String revision, String session, byte[] bytes) {
        return new StepReport.Receipt(check, revision, session, "sha256:" + sha256(bytes));
    }

    private static Replay readReplay(ProofInputs files, Inventory inventory, JsonNode document) throws IOException {
        try {
            if (document.has("reusedFrom")) ProofReuse.checkOrigin(files, inventory, document);
            var replay = JSON.treeToValue(document, Replay.class);
            require(replay != null, "空回执");
            return replay;
        } catch (IOException | IllegalArgumentException invalid) {
            throw new IOException("本机重放回执格式不符。请按本版独立清单重跑 Lean 与本机 Comparator，保存命令、版本、输出和逐项结果。", invalid);
        }
    }

    private static <T> T read(byte[] bytes, Class<T> type, String name) throws IOException {
        String action = type == Inventory.class
                ? "请独立清点本版正文、附录与补编，保存结论清单及稿源摘要。"
                : "请按本版独立清单重跑 Lean 与本机 Comparator，保存命令、版本、输出和逐项结果。";
        require(bytes != null && bytes.length != 0, "缺少" + name + "回执。" + action);
        try {
            T record = JSON.readValue(bytes, type);
            require(record != null, "空回执");
            return record;
        } catch (IOException invalid) {
            throw new IOException(name + "回执格式不符。" + action, invalid);
        }
    }

    static void require(boolean condition, String message) throws IOException {
        if (!condition) {
            throw new IOException(message);
        }
    }

    private static void checkRun(Run run, String lock) throws IOException {
        require(lock.equals(run.inputs.toolchain), "实际 Lean 与本篇锁定版本不符");
        if (run.tool == Tool.LEAN) {
            require(run.inputs.configSha256.isEmpty(), "Lean 重放混入了比较器配置");
            checkLeanTag(run.toolVersion, lock);
        }
        require(run.local && !run.host.isBlank() && !run.platform.isBlank(), "缺少本机运行记录");
        require(!run.toolVersion.isBlank() && !run.lakeVersion.isBlank() && !run.command.isEmpty()
                && run.command.stream().allMatch(s -> s != null && !s.isBlank())
                && !run.output.isBlank(), "缺少命令、版本或输出");
        String path = run.command.getFirst().replace('\\', '/');
        String executable = path.substring(path.lastIndexOf('/') + 1).replaceFirst("(?i)\\.exe$", "");
        int index = 1;
        while (index < run.command.size()) {
            String flag = run.command.get(index);
            if (flag.startsWith("+")) checkLeanTag(flag.substring(1), lock);
            else if (!flag.startsWith("-")) break;
            index++;
        }
        String subcommand = index < run.command.size() ? run.command.get(index) : "";
        boolean envLean = subcommand.equals("env") && index + 1 < run.command.size()
                && run.command.get(index + 1).equals("lean");
        if (envLean && index + 2 < run.command.size() && run.command.get(index + 2).startsWith("+")) {
            checkLeanTag(run.command.get(index + 2).substring(1), lock);
        }
        boolean matches = switch (run.tool) {
            case LEAN -> executable.equals("lean") || executable.equals("lake") && (subcommand.equals("check") || envLean)
                    || executable.equals("leanchecker") && run.command.subList(1, run.command.size())
                    .equals(List.of("--silent", "--from-export", "Solution.ndjson"));
            case COMPARATOR -> run.isolated() && run.platform().equals("Windows") && NativeLeanCommands.library(run.command())
                    || executable.equals("comparator")
                    || executable.equals("lake") && subcommand.equals("comparator");
        };
        require(matches && !run.command.contains("--help") && !run.command.contains("--version"),
                "命令与检查类型不符");
        if (run.tool == Tool.LEAN && (executable.equals("lean") || envLean)) {
            String expected = run.inputs.solutionModule.replace('.', '/') + ".lean";
            int firstArgument = envLean ? index + 2 : 1;
            for (String argument : run.command.subList(firstArgument, run.command.size())) {
                if (argument.startsWith("-") || !argument.regionMatches(true, argument.length() - 5, ".lean", 0, 5)) continue;
                String file = argument.replace('\\', '/');
                file = file.replaceFirst("^(?:\\./)++", "");
                boolean absolute = file.startsWith("/") || file.matches("^[a-zA-Z]:/.*");
                require(file.equals(expected) || file.equals("lean/" + expected)
                        || absolute && file.endsWith("/" + expected), "Lean 命令指定的源码与 Solution 模块不符");
            }
        }
        require(!run.timedOut, "运行超时，请排查资源限制");
        require(run.exitCode == 0, "运行失败，请核对本机日志中的退出码 " + run.exitCode);
        require(run.cleanBuild, "缺少干净构建记录，请从冻结源码重新构建");
        require(!run.targets.isEmpty(), "缺少逐项结果，请启用目标级核验记录");
    }

    private static void checkLeanTag(String tag, String lock) throws IOException {
        try {
            var actual = LeanToolchains.resolve(LeanToolchains.choose(tag), LeanToolchains.offline());
            require(actual.filter(lock::equals).isPresent(), "Lean 运行版本与锁不符");
        } catch (IllegalArgumentException e) {
            throw new IOException("无法确认 Lean 运行版本", e);
        }
    }

    private record Version(String challenge, String statement, String solution, String proof,
                           String manifest, String lakeVersion, Set<String> axioms, List<String> exports) {}

    private static final class Column {
        private final Set<String> seen = new HashSet<>();
        private final Map<String, Version> valid = new LinkedHashMap<>();
        private String lake;
        private String tool;

        void checkVersion(Run run) throws IOException {
            // Lean version aliases have already been resolved against this paper's toolchain lock.
            if (lake == null) {
                lake = run.lakeVersion;
                tool = run.toolVersion;
            }
            require(lake.equals(run.lakeVersion) && (run.tool == Tool.LEAN || tool.equals(run.toolVersion)),
                    "分批回执的 Lake 或 Comparator 版本不一致");
        }

        void add(Run run, Target result, Map<String, Claim> claims, Set<String> allowed,
                 List<String> exports, Set<String> gaps) throws IOException {
            require(result != null, "目标回执为空，请补齐逐项记录");
            String id = result.id;
            String prefix = id + " · " + label(run.tool) + " · ";
            Claim claim = claims.get(id);
            if (!seen.add(id)) {
                valid.remove(id);
                gaps.add(prefix + "目标回执重复。请核对分批范围，为本目标保留一次独立重放结果。");
            } else if (claim == null || !claim.target.equals(result.target)) {
                gaps.add(prefix + "未知结论或目标映射不符。请按独立清单校对编号与声明名后重放。");
            } else if (!claim.exact || !claim.statementSha256.matches("[0-9a-f]{64}")
                    || !claim.statementSha256.equals(result.statementSha256)
                    || !result.statementMatches) {
                gaps.add(prefix + "声明不一致或命题被弱化。请恢复原文的全部条件与结论，核对声明摘要并重放。");
            } else if (checkProof(result, allowed, prefix, gaps)) {
                valid.put(id, new Version(run.inputs.challengeModule, run.inputs.challengeSha256,
                        run.inputs.solutionModule, run.inputs.solutionSha256,
                        run.inputs.manifestSha256, run.lakeVersion, Set.copyOf(result.axioms), exports));
            }
        }

        private static boolean checkProof(Target target, Set<String> allowed, String prefix, Set<String> gaps) {
            var actions = new ArrayList<String>();
            if (!target.accepted) actions.add("内核未接受，请检查首个证明错误");
            if (!target.replayedFromSource) actions.add("缺少源码重放，请从冻结的 Solution 重新构建");
            if (!target.dependenciesAudited) actions.add("缺少依赖审计，请逐层核对引用的定义与公理");
            if (target.hasPlaceholders) actions.add("证明含占位，请补全 Solution 及其依赖中的证明");
            if (!target.missingDefinitions.isEmpty()) {
                actions.add("缺失 " + target.missingDefinitions.size() + " 个定义，请按本机日志补齐定义与导入");
            }
            if (target.axioms.stream().anyMatch(a -> a == null || !allowed.contains(a))) {
                actions.add("使用未许可公理，请改写相关推导并复核传递依赖");
            }
            if (actions.isEmpty()) return true;
            gaps.add(prefix + String.join("。", actions) + "。修正后请重放此目标。");
            return false;
        }
    }
}
