package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.*;

/** Reads only the frozen paper inputs. No scripts, imports or commands in these files are evaluated. */
final class ProofInputs {
    private static final Pattern MODULE = Pattern.compile("[\\p{L}_][\\p{L}\\p{N}_']*(\\.[\\p{L}_][\\p{L}\\p{N}_']*)*");
    static final String VERSION_HINT = "lake-manifest.json 缺少有效格式版本，请核对本篇 Lake 清单的 version 或旧版 schemaVersion";
    private static final Pattern MANIFEST_VERSION =
            Pattern.compile("([0-9]++)\\.([0-9]++)\\.[0-9]++(?:-[^\\s\\p{C}\\p{Z}]++)?");
    private final Path root;
    private final Map<String, String> digests = new HashMap<>();
    private final Map<String, JsonNode> documents = new HashMap<>();

    ProofInputs(Path root) {
        this.root = root;
    }

    void checkInventory(Inventory inventory, Map<String, Claim> expected) throws IOException {
        var sources = inventory.manuscriptSha256();
        require(sources.containsKey("main.tex"), "清单未绑定正文");
        for (var entry : sources.entrySet()) {
            String name = entry.getKey();
            require(name.toLowerCase(Locale.ROOT).endsWith(".tex"), "清单中的稿源格式不符");
            checkDigest("manuscript/" + name, entry.getValue());
        }
        checkUnlistedSources(sources.keySet());
        var registration = json("research/claims.json", inventory.claimsSha256());
        // A minimal registration can omit these pins. An explicit one must match this exact snapshot.
        require(!registration.has("sourceSha256")
                || sources.get("main.tex").equals(registration.path("sourceSha256").textValue()),
                "论文结论清单与正文摘要不符");
        require(!registration.has("revision") || inventory.revision().equals(registration.path("revision").textValue()),
                "论文结论清单与冻结版本不符");
        checkArchive(registration, sources.get("main.tex"));
        var registered = registration.path("claims");
        require(registered.isArray(), "缺少论文结论清单");
        var seen = new HashSet<String>();
        for (var entry : registered) {
            String id = entry.path("id").textValue();
            Claim claim = expected.get(id);
            require(claim != null && seen.add(id) && claim.target().equals(entry.path("target").textValue()),
                    "论文结论清单含重复、漏登或目标映射不符");
            require(!entry.has("statementSha256")
                    || claim.statementSha256().equals(entry.path("statementSha256").textValue()),
                    "论文结论清单与独立清点的声明摘要不符");
        }
        if (!seen.equals(expected.keySet())) {
            throw new IOException("论文结论清单与独立清点不符，" + missing(expected.keySet().stream()
                    .filter(id -> !seen.contains(id)).toList()));
        }
    }

    // KnowledgeIndex registrations carry paper and edition pins. Read only this frozen tree:
    // reopening the collection would also inspect unrelated manuscripts.
    private void checkArchive(JsonNode registration, String source) throws IOException {
        if (!registration.has("paperId") && !registration.has("edition")) return;
        String id = registration.path("paperId").textValue();
        var version = registration.path("edition");
        require(id != null && !id.isBlank() && version.isIntegralNumber() && version.canConvertToInt()
                        && version.intValue() > 0 && registration.has("sourceSha256"),
                "登记缺少有效论文编号、稿次或正文摘要");
        int edition = version.intValue();
        var archive = parseObject("paper.json", read("paper.json"));
        require(archive.path("schema").isInt() && archive.path("schema").intValue() == 1
                && id.equals(archive.path("paper_id").textValue()), "登记的论文编号与本篇存档不符");
        var versions = archive.path("versions");
        var current = versions.path(edition - 1);
        require(versions.isArray() && versions.size() == edition && current.path("number").equals(version)
                && source.equals(current.path("sourceSha256").textValue()),
                "登记稿次或正文摘要与冻结存档不符，请重新核对该版结论");
        checkDigest(String.format(Locale.ROOT, "editions/v%03d/main.tex", edition), source);
    }

    private static String missing(List<String> ids) {
        int limit = Math.min(ids.size(), 6);
        return "请补齐 " + ids.size() + " 项结论编号（" + String.join("、", ids.subList(0, limit))
                + (limit < ids.size() ? "等" : "") + "）";
    }

    private void checkUnlistedSources(Set<String> reviewed) throws IOException {
        Path manuscript = root.toRealPath().resolve("manuscript");
        Files.walkFileTree(manuscript, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) throws IOException {
                require(dir.toRealPath().equals(dir), "稿源目录含未核实的链接");
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                String name = manuscript.relativize(file).toString().replace('\\', '/');
                require(!attributes.isSymbolicLink() && !attributes.isOther(), "稿源含未核实的链接或特殊文件");
                require(!name.toLowerCase(Locale.ROOT).endsWith(".tex") || reviewed.contains(name), "独立清单未核对稿源 " + name);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    String toolchainLock() throws IOException {
        Path lock = root.toAbsolutePath().normalize().resolve("lean/lean-toolchain");
        try {
            var before = RecoveryFiles.fileKey(lock);
            checkSpelling(lock, "lean/lean-toolchain");
            var pin = LeanToolchains.readLock(root);
            require(before.equals(RecoveryFiles.fileKey(lock)), "版本锁已替换");
            return pin.orElseThrow(() -> new IOException("版本锁已移除"));
        } catch (NoSuchFileException missing) {
            throw new IOException("缺少本篇 Lean 版本锁。请在「研究记录」中固定 Lean，再按锁定版本重放。", missing);
        } catch (IOException invalid) {
            throw new IOException("本篇 Lean 版本锁无效、已更换或存在链接。请核实独立副本及锁定版本后重放。", invalid);
        }
    }

    Set<String> checkInputs(Run run, Map<String, Claim> claims) throws IOException {
        return checkInputs(run.tool(), run.inputs(), claims);
    }

    // Lake/Load/Manifest.lean, Manifest.getVersion. Integers denote 0.<n>.0.
    // The string form uses StdVer, ignoring the optional suffix for schema compatibility.
    static boolean compatibleManifest(JsonNode manifest) {
        if (manifest == null || !manifest.isObject()) return false;
        JsonNode value = manifest.has("version") ? manifest.get("version") : manifest.path("schemaVersion");
        if (value.isIntegralNumber()) return value.bigIntegerValue().compareTo(BigInteger.valueOf(5)) >= 0;
        if (!value.isTextual()) return false;
        var version = MANIFEST_VERSION.matcher(value.textValue());
        if (!version.matches()) return false;
        // Only major 1 and versions >= 0.5.0 of major 0. Avoid parsing arbitrary-size decimal strings.
        String major = version.group(1).replaceFirst("^0++", "");
        if (!major.isEmpty()) return major.equals("1");
        String minor = version.group(2).replaceFirst("^0++", "");
        return minor.length() > 1 || minor.length() == 1 && minor.charAt(0) >= '5';
    }

    Set<String> checkInputs(Tool tool, Inputs inputs, Map<String, Claim> claims) throws IOException {
        var manifest = json("lean/lake-manifest.json", inputs.manifestSha256());
        require(compatibleManifest(manifest), VERSION_HINT);
        var packages = manifest.path("packages");
        require(packages.isArray(), "缺少 Lake 依赖列表");
        var names = new HashSet<String>();
        for (var dependency : packages) {
            String name = dependency.path("name").textValue();
            require(name != null && !name.isBlank() && names.add(name), "Lake 依赖名称缺失或重复");
            // inputRev may be a branch or a tag. Only the resolved revision pins a Git dependency.
            if ("git".equals(dependency.path("type").textValue()) || dependency.has("rev")
                    || dependency.has("inputRev") || dependency.has("url")) {
                String revision = dependency.path("rev").textValue();
                require(revision != null && revision.matches("[0-9a-fA-F]{40}(?:[0-9a-fA-F]{24})?"),
                        "Lake 的第 " + names.size() + " 项 Git 依赖未锁定，请核对 lake-manifest.json 中的完整修订号 rev");
            }
        }
        String challenge = module(inputs.challengeModule());
        String solution = module(inputs.solutionModule());
        require(!challenge.equalsIgnoreCase(solution) && !inputs.challengeSha256().equals(inputs.solutionSha256()),
                "Challenge 与 Solution 必须独立");
        checkDigest(challenge, inputs.challengeSha256());
        checkDigest(solution, inputs.solutionSha256());
        if (tool == Tool.LEAN) {
            return AXIOMS;
        }
        var config = json("lean/comparator.json", inputs.configSha256());
        require(inputs.challengeModule().equals(config.path("challenge_module").textValue())
                && inputs.solutionModule().equals(config.path("solution_module").textValue()),
                "Comparator 模块映射与回执不符");
        var mapped = new HashSet<String>();
        addNames(config.path("theorem_names"), mapped);
        if (config.has("definition_names")) {
            addNames(config.path("definition_names"), mapped);
        }
        var absent = new ArrayList<String>();
        for (var claim : claims.values()) {
            if (!mapped.remove(claim.target())) absent.add(claim.id());
        }
        if (!absent.isEmpty() || !mapped.isEmpty()) {
            throw new IOException("Comparator 目标清单与论文不符"
                    + (absent.isEmpty() ? "" : "，" + missing(absent) + "对应的声明")
                    + (mapped.isEmpty() ? "" : "，请核对 " + mapped.size() + " 个清单外声明"));
        }
        var allowed = new HashSet<String>();
        addNames(config.path("permitted_axioms"), allowed);
        require(AXIOMS.containsAll(allowed), "Comparator 配置允许额外公理");
        return allowed;
    }

    private static void addNames(JsonNode array, Set<String> result) throws IOException {
        require(array.isArray(), "Comparator 配置缺少声明或公理列表");
        for (var name : array) {
            require(name.isTextual() && !name.textValue().isBlank() && result.add(name.textValue()),
                    "Comparator 配置含重复或无效名称");
        }
    }

    private static String module(String name) throws IOException {
        require(name.length() <= 256 && MODULE.matcher(name).matches(), "无效的 Lean 模块名");
        return "lean/" + name.replace('.', '/') + ".lean";
    }

    private JsonNode json(String relative, String expected) throws IOException {
        if (documents.containsKey(relative)) {
            checkDigest(relative, expected);
            return documents.get(relative);
        }
        byte[] bytes = read(relative);
        require(sha256(bytes).equals(expected), relative + " 摘要不符");
        var data = parseObject(relative, bytes);
        documents.put(relative, data);
        digests.put(relative, expected);
        return data;
    }

    private static JsonNode parseObject(String relative, byte[] bytes) throws IOException {
        try {
            var data = JSON.readTree(bytes);
            require(data != null && data.isObject(), "无效 JSON");
            return data;
        } catch (IOException e) {
            throw new IOException(relative + " 不是有效的 JSON 对象", e);
        }
    }

    private void checkDigest(String relative, String expected) throws IOException {
        if (!digests.containsKey(relative)) {
            digests.put(relative, sha256(read(relative)));
        }
        require(digests.get(relative).equals(expected), relative + " 摘要不符");
    }

    byte[] read(String relative) throws IOException {
        try {
            Path path = root.toAbsolutePath().normalize();
            for (String segment : relative.split("/", -1)) {
                require(!segment.isBlank() && !segment.equals(".") && !segment.equals("..")
                        && !segment.contains("\\") && !segment.contains(":"), "无效路径");
                path = path.resolve(segment);
            }
            // Content hashes alone cannot establish that a frozen input is private to this paper.
            byte[] bytes = RecoveryFiles.read(path, 16 * 1024 * 1024);
            checkSpelling(path, relative);
            require(bytes.length > 0, "空文件");
            return bytes;
        } catch (IOException | IllegalArgumentException e) {
            throw new IOException("请检查本篇输入文件 " + relative + "，确认路径大小写一致、文件可读、未变更且没有链接", e);
        }
    }

    // Windows Path.equals ignores case, but the isolated Linux replay uses exact module names.
    private void checkSpelling(Path path, String relative) throws IOException {
        String actual = root.toRealPath().relativize(path.toRealPath()).toString().replace('\\', '/');
        require(actual.equals(relative), "文件路径与回执不符");
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
