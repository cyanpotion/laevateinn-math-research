package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleHistory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Passive desk report. Read the same dependencies as a research turn, without displaying the prompt. */
final class StudioRules {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BUNDLE = "math_research_public";
    private static final String[] STEPS = {"选题", "开题与初稿", "选刊", "迭代优化", "本机形式化",
            "审计与修稿", "核验参考文献", "梳理经验与上架"};
    private static final String SCOPE = "\n本次仅检查本机规则资料，未联网、未执行脚本，也未核验论文。";

    private StudioRules() { }

    static String report(Path home, int step) throws IOException {
        return report(home, step, null, null);
    }

    static String report(Path home, Path profile, ResearchRun run) throws IOException {
        return report(home, run.step(), profile, run);
    }

    private static String report(Path home, int step, Path profile, ResearchRun run) throws IOException {
        if (step < 0 || step >= STEPS.length) return reportText("公共研究规范  ·  请选择第 0 至 7 步。") + reportText(SCOPE);
        String heading = reportText("研究规范  ·  第 ") + step + reportText(" 步  ") + reportText(STEPS[step]);
        Loaded selection;
        try {
            selection = load(home, profile, step);
        } catch (IOException | SecurityException failure) {
            if (profile != null && home != null) {
                try {
                    if (RuleLoader.selected(home, profile).isPrivate()) {
                        return reportText("私人") + heading + reportText("\n未就绪。请核对私人规范目录和本步摘录，重新核准已变化的内容。") + reportText(SCOPE);
                    }
                } catch (IOException | SecurityException unavailable) {
                    return heading + reportText("\n未就绪。请重新确认规范来源和摘录核准状态。") + reportText(SCOPE);
                }
            }
            String detail = failure instanceof IOException io ? problem(io, step) : reportText("请检查 ") + BUNDLE + reportText(" 的读取权限。");
            return reportText("公共") + heading + reportText("\n未就绪。") + detail
                    + reportText("\n保存修正后，重新打开「研究记录 → 本步规范」检查当前版本。") + reportText(SCOPE);
        }
        var snapshot = selection.snapshot();
        var paths = snapshot.paths();
        long documents = paths.stream().filter(p -> p.endsWith(".md")).count();
        long scripts = paths.stream().filter(p -> p.endsWith(".py")).count();
        var report = new StringBuilder(snapshot.privateSource() ? reportText("私人") : reportText("公共")).append(heading)
                .append(reportText("\n规则包已就绪。已核对 "))
                .append(documents).append(reportText(" 份文档、")).append(paths.size() - documents - scripts)
                .append(reportText(" 份清单或配置"));
        if (scripts > 0) report.append(ReportText.format("rules.scripts", "、" + scripts + " 份脚本摘要", "count", scripts));
        report.append(reportText("。\n本步流程要求核对"))
                .append(StepReport.required(step).stream().sorted()
                        .map(c -> reportText(c.description())).collect(Collectors.joining(reportText("、"))));
        if (step == 3) report.append(reportText("，并核对")).append(reportText(StepReport.Check.TARGET.description()))
                .append(reportText("或")).append(reportText(StepReport.Check.EXHAUSTED.description()));
        report.append(reportText("。"));
        if (step == 6) report.append(reportText("\n协调者与独立复核者的提示词已分节读取，依赖版本一致。"));
        report.append(reportText("\n本机适用范围  ·  ")).append(scope(step));
        String referenceScript = switch (step) {
            case 0 -> "analysis/review_topics.py";
            case 5 -> "analysis/render_review_zh.py";
            default -> null;
        };
        if (snapshot.privateSource()) {
            report.append(reportText("\n本步只使用已核准的私人摘录。此处不显示摘录正文和文件名。"));
        } else if (referenceScript != null && !paths.contains(referenceScript)) {
            report.append(reportText("\n评分对照脚本未列入本步依赖，请核对 rules.json 中的 ")).append(referenceScript).append(reportText("。"));
        }
        if (referenceScript != null || scripts > 0) {
            report.append(reportText("\n脚本仅供对照。核对脚本摘要和量表后，由内置评分器计算分数。"));
        }
        if (run != null) comparison(report, profile, run, snapshot);
        report.append(reportText("\n规则版本  ·  SHA-256\n")).append(snapshot.digest()).append(reportText(SCOPE));
        if (snapshot.privateSource()) return report.toString();
        report.append(reportText("\n\n来源  ·  相对于 ")).append(BUNDLE).append(reportText(" 的路径与摘要前 12 位"));
        report.append(reportText("\n步骤编号仅表示清单的直接引用。其他步骤的链接与正文未在此逐一核对。"));
        snapshot.hashes().forEach((path, hash) -> report.append('\n').append(hash, 0, 12).append("  ")
                .append(source(path)).append("  ·  ").append(selection.origin(path)));
        return report.toString();
    }

    private static void comparison(StringBuilder out, Path profile, ResearchRun run, RuleLoader.Snapshot current) {
        out.append(reportText("\n\n本步上次答复  ·  "));
        for (var event : run.history().reversed()) {
            if (event.step() != run.step() || event.action() == ResearchRun.Action.DERIVE
                    || event.action() == ResearchRun.Action.REAUDIT) break;
            if (event.attempt() == null || event.report() == null) continue;
            var sent = event.attempt();
            out.append(reportText("第 ")).append(sent.group()).append(reportText(" 组第 ")).append(sent.number()).append(reportText(" 轮"));
            String previous = sent.rulesVersion();
            if (previous.equals(current.digest())) {
                out.append(reportText("，规范版本一致。\n"));
                return;
            }
            if (!previous.matches("[a-f0-9]{64}")) {
                out.append(reportText("，旧版摘要不可核对。\n"));
                return;
            }
            out.append(reportText("\n规范已变化，请重新核对受影响的依据。原版本 ")).append(previous, 0, 12);
            if (current.privateSource()) {
                out.append(reportText("\n私人规范只比较整体版本，请重新核对摘录。\n"));
                return;
            }
            try {
                var saved = RuleHistory.sources(profile, run.step(), previous);
                if (saved.isPresent()) {
                    changes(out, saved.get(), current.hashes());
                    return;
                }
            } catch (IOException | SecurityException unavailable) {
                // A damaged comparison record is not a failure of the live rules.
            }
            out.append(reportText("\n没有可核实的历史文件清单，只能比较整体版本。\n"));
            return;
        }
        out.append(reportText("本阶段还没有收到可比较的答复。\n"));
    }

    // Match the loader's Windows path handling without reopening any historical or unrelated files.
    private static Map<String, String> pathLookup() {
        return File.separatorChar == '\\' ? new TreeMap<>(String.CASE_INSENSITIVE_ORDER) : new LinkedHashMap<>();
    }

    private static void changes(StringBuilder out, Map<String, String> before, Map<String, String> now) {
        var remaining = pathLookup();
        remaining.putAll(before);
        int count = 0;
        for (var item : now.entrySet()) {
            String prior = remaining.remove(item.getKey());
            if (item.getValue().equals(prior)) continue;
            if (++count <= 16) {
                out.append(prior == null ? reportText("\n新增  ") : reportText("\n修改  ")).append(source(item.getKey())).append("  ");
                if (prior != null) out.append(prior, 0, 12).append(" → ");
                out.append(item.getValue(), 0, 12);
            }
        }
        for (String old : before.keySet()) {
            if (remaining.containsKey(old) && ++count <= 16) out.append(reportText("\n不再引用  ")).append(source(old));
        }
        if (count == 0) out.append(reportText("\n文件摘要相同，依赖顺序或版本算法已变化。"));
        if (count > 16) out.append(reportText("\n另有 ")).append(count - 16).append(reportText(" 项变化。"));
        out.append('\n');
    }

    private static String scope(int step) {
        return switch (step) {
            case 0 -> reportText("卡面 X 表示手录，量表 X 表示冻结。有内容的落选题以 F 废牌一起揭晓，不自动入池。");
            case 1 -> reportText("先核查前作。核心问题被覆盖时，暂停等待玩家决定。稿件用英文，报告语言可自行指定。");
            case 2 -> reportText("首投推荐还需核对费用、AI 政策和本机在投安排。推荐不触发投稿。");
            case 3 -> reportText("优化目标按本篇设置。主线讲透时可凭依据收束，未达目标仍须注明。");
            case 4 -> reportText("使用本篇锁定的 Lean 版本逐项重放和比较。官方核验未执行，无须公开预印本。");
            case 5 -> reportText(StudioReview.PAIR_REQUIREMENT) + reportText("量表变动后先按新版复评。");
            case 6 -> reportText("初核和独立盲核共用冻结稿与空表。修订后双方重新全量核验，每轮归档到本机 Git。");
            case 7 -> reportText("经验写入游戏目录的 paper_lessons_learned。上架后仍标注跳过和未核实项。");
            default -> throw new IllegalArgumentException();
        };
    }

    private record Loaded(RuleLoader.Snapshot snapshot, Map<String, String> entries) {
        String origin(String path) {
            if (path.equals("rules.json")) return reportText("来源清单");
            String entry = entries.get(path);
            if (entry != null) return entry;
            if (path.endsWith("AGENTS.md") || path.endsWith("AGENTS.override.md")) return reportText("目录指令");
            return reportText("关联资料");
        }
    }

    private static Loaded load(Path home, Path profile, int step) throws IOException {
        if (home == null || home.toString().startsWith("\\\\") || home.toString().startsWith("//")) {
            throw new IOException("请选择本机安装目录");
        }
        var loader = profile == null ? new RuleLoader(home.toRealPath().resolve(BUNDLE))
                : RuleLoader.selected(home, profile);
        var snapshot = loader.snapshot(step, RuleLoader.Role.COORDINATOR);
        if (step == 6 && !snapshot.digest().equals(loader.snapshot(step, RuleLoader.Role.INDEPENDENT).digest())) {
            throw new IOException("两种角色的依赖版本不同");
        }
        if (snapshot.privateSource()) return new Loaded(snapshot, Map.of());
        Path root = home.toRealPath().resolve(BUNDLE);
        var attributes = Files.readAttributes(root, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!attributes.isDirectory() || attributes.isOther() || !root.toRealPath().equals(root)) {
            throw new IOException("公共规范目录不可用");
        }
        return new Loaded(snapshot, entries(root, snapshot));
    }

    // Use the manifest pinned by the loader. Do not reopen unrelated steps or disclose section names.
    private static Map<String, String> entries(Path root, RuleLoader.Snapshot snapshot) throws IOException {
        byte[] bytes = RecoveryFiles.read(root.resolve("rules.json"), 4 * 1024 * 1024);
        try {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            if (!digest.equals(snapshot.hashes().get("rules.json"))) throw new IOException("来源清单已变化");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        JsonNode manifest = JSON.readTree(bytes);
        var active = pathLookup();
        snapshot.hashes().keySet().forEach(path -> active.put(path, path));
        var entries = new LinkedHashMap<String, String>();
        for (JsonNode item : manifest.path("common")) {
            String name = active.get(item.asText().split("#", 2)[0]);
            if (name != null) entries.put(name, reportText("共享入口"));
        }
        var steps = new LinkedHashMap<String, StringJoiner>();
        for (int i = 0; i < STEPS.length; i++) {
            JsonNode items = manifest.path("steps").path(Integer.toString(i));
            if (!items.isArray()) continue;
            for (String name : items.valueStream().filter(JsonNode::isTextual)
                    .map(item -> active.get(item.textValue().split("#", 2)[0]))
                    .filter(Objects::nonNull).distinct().toList()) {
                steps.computeIfAbsent(name, unused -> new StringJoiner(reportText("、"))).add(Integer.toString(i));
            }
        }
        steps.forEach((name, ids) -> entries.putIfAbsent(name, ReportText.format("rules.stepEntry", "第 " + ids + " 步入口", "steps", ids.toString())));
        return entries;
    }

    // Dynamic section titles and OS diagnostics may contain private information.
    private static String problem(IOException failure, int step) {
        String reason = Objects.toString(failure.getMessage(), "");
        if (failure instanceof java.nio.file.FileSystemException || reason.startsWith("规范目录")
                || reason.startsWith("公共规范目录") || reason.startsWith("研究规范目录")
                || reason.contains("本机安装目录")) {
            return reportText("请检查游戏目录下的 ") + BUNDLE + reportText(" 是否完整、可读，且没有被重定向。");
        }
        String entry = "steps[\"" + step + "\"]";
        String guide = reportText("\n请检查 ") + BUNDLE + reportText("/rules.json 中的 ") + entry + reportText("、共享列表 common 和文档相对链接。");
        if (reason.contains("rules.json 缺少任务") || reason.contains("rules.json 缺少有效清单")) {
            return reportText("请在 ") + BUNDLE + reportText("/rules.json 中为 ") + entry
                    + reportText(" 填写非空的来源路径列表，并将 common 设为共享路径列表。");
        }
        if (step == 6 && (reason.contains("REFERENCE_AUDIT_PROMPT.md") || reason.contains("rules.json"))
                && (reason.contains("章节") || reason.contains("角色") || reason.contains("二级标题"))) {
            return reportText("请核对 rules.json 的 sections[\"6\"]。use 与 independent 要分别对应 "
                    + "REFERENCE_AUDIT_PROMPT.md 中唯一且不同的二级标题，分别用于修订和独立只读复核。") + guide;
        }
        if (step == 6 && reason.contains("缺少或重复")) {
            return reportText("请确保 REFERENCE_AUDIT_PROMPT.md、REFERENCE_AUDIT.md、REFERENCE_AUDIT_TEMPLATE.md 各列一次。") + guide;
        }
        String missing = reportText("规范文件缺失、越界、过大或编码无效 ");
        int start = reason.indexOf(missing);
        if (start >= 0) {
            String name = source(reason.substring(start + missing.length()));
            if (name.equals("rules.json")) return reportText("请恢复 ") + BUNDLE + reportText("/rules.json，并核对 ") + entry + reportText(" 的来源列表。");
            return reportText("请核对 ") + name + reportText(" 是否存在、可读、未越界且使用 UTF-8。若资料已改名，请同步更新引用。") + guide;
        }
        if (reason.endsWith(" 工具入口无效")) {
            return reportText("请恢复非空脚本 ") + source(reason.substring(0, reason.lastIndexOf(' ')))
                    + reportText(" 并直接引用文件，不附加章节名。") + guide;
        }
        if (reason.endsWith(" 缺少有效内容")) {
            return reportText("请补全 ") + source(reason.substring(0, reason.lastIndexOf(' '))) + reportText(" 的正文。") + guide;
        }
        int markdown = reason.lastIndexOf(".md ");
        if (markdown >= 0) {
            String file = source(reason.substring(0, markdown + 3));
            String detail = reason.substring(markdown + 4);
            if (detail.startsWith("缺少章节")) return file + reportText(" 缺少章节，请核对链接与标题。") + guide;
            if (detail.startsWith("章节重复")) return file + reportText(" 章节重复，请为必读标题保留唯一入口。") + guide;
            if (detail.startsWith("章节为空")) return file + reportText(" 章节为空，请补全必读正文。") + guide;
            if (detail.startsWith("代码块不完整")) return file + reportText(" 代码块不完整，请检查起止标记。") + guide;
            if (detail.startsWith("存在相互冲突的链接定义")) return file + reportText(" 链接定义冲突，请核对引用名称。") + guide;
            if (detail.startsWith("包含无效相对路径")) return file + reportText(" 包含无效相对路径，请核对文档链接。") + guide;
        }
        if (reason.contains("没有正文")) return reportText("请添加至少一份有正文的规范文档。") + guide;
        if (reason.contains("章节") || reason.contains("代码块")) return reportText("请检查必读章节是否缺失、重复或不完整。") + guide;
        if (reason.contains("权重") || reason.contains("量表") || reason.contains("维度")
                || reason.contains("RESEARCH_REVIEW_V2.json")) return reportText("请核对 RESEARCH_REVIEW_V2.json 的版本、维度和权重。") + guide;
        if (reason.contains("路径")) return reportText("请移除无效路径或不支持的文件类型。") + guide;
        if (reason.contains("变化") || reason.contains("依赖版本不同")) return reportText("规范版本不一致，请等待全部文件保存完成。") + guide;
        return reportText("请核对规则包的文件格式、版本与读取权限。") + guide;
    }

    private static String source(String name) {
        if (name.length() <= 256 && !name.contains("..")
                && name.matches("[\\p{L}\\p{N}_-][\\p{L}\\p{N}_. -]*(?:/[\\p{L}\\p{N}_-][\\p{L}\\p{N}_. -]*)*")
                && !name.matches("(?i).*(?:secret|token|password|api.?key|sk-|github_pat_|gh[pousr]_).*")) {
            return name;
        }
        return reportText("本步来源文件");
    }
}
