package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Reads only the frozen paper inputs. No scripts, imports or commands in these files are evaluated. */
final class ProofInputs {
    private static final Pattern MODULE = Pattern.compile("[\\p{L}_][\\p{L}\\p{N}_']*(\\.[\\p{L}_][\\p{L}\\p{N}_']*)*");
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
        require(seen.equals(expected.keySet()), "论文结论清单与独立清点不符，存在漏登");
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

    Set<String> checkInputs(Run run, Set<String> targets) throws IOException {
        var inputs = run.inputs();
        var packages = json("lean/lake-manifest.json", inputs.manifestSha256()).path("packages");
        require(packages.isArray(), "缺少 Lake 依赖列表");
        var names = new HashSet<String>();
        for (var dependency : packages) {
            String name = dependency.path("name").textValue();
            require(name != null && !name.isBlank() && names.add(name), "Lake 依赖名称缺失或重复");
        }
        String challenge = module(inputs.challengeModule());
        String solution = module(inputs.solutionModule());
        require(!challenge.equalsIgnoreCase(solution) && !inputs.challengeSha256().equals(inputs.solutionSha256()),
                "Challenge 与 Solution 必须独立");
        checkDigest(challenge, inputs.challengeSha256());
        checkDigest(solution, inputs.solutionSha256());
        if (run.tool() == Tool.LEAN) {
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
        require(mapped.equals(targets), "Comparator 目标清单与论文不符");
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
        require(MODULE.matcher(name).matches(), "无效的 Lean 模块名");
        return "lean/" + name.replace('.', '/') + ".lean";
    }

    private JsonNode json(String relative, String expected) throws IOException {
        if (documents.containsKey(relative)) {
            checkDigest(relative, expected);
            return documents.get(relative);
        }
        byte[] bytes = read(relative);
        require(sha256(bytes).equals(expected), relative + " 摘要不符");
        try {
            var data = JSON.readTree(bytes);
            require(data != null && data.isObject(), "无效 JSON");
            documents.put(relative, data);
            digests.put(relative, expected);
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

    private byte[] read(String relative) throws IOException {
        try {
            Path path = root.toRealPath();
            for (String segment : relative.split("/", -1)) {
                require(!segment.isBlank() && !segment.equals(".") && !segment.equals("..")
                        && !segment.contains("\\") && !segment.contains(":"), "无效路径");
                path = path.resolve(segment);
                require(!Files.isSymbolicLink(path) && path.toRealPath().equals(path), "不读取链接文件");
            }
            require(Files.isRegularFile(path, NOFOLLOW_LINKS), "文件缺失");
            try (var stream = Files.newInputStream(path, NOFOLLOW_LINKS)) {
                int limit = 16 * 1024 * 1024;
                byte[] bytes = stream.readNBytes(limit + 1);
                require(bytes.length > 0 && bytes.length <= limit, "无效的文件大小");
                return bytes;
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new IOException("请检查本篇输入文件 " + relative, e);
        }
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
