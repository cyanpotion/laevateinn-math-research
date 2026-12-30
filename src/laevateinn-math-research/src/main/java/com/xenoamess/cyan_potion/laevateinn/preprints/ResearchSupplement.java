package com.xenoamess.cyan_potion.laevateinn.preprints;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier;
import com.xenoamess.cyan_potion.laevateinn.lesson.LessonBook;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.reproduce.RebuiltAttachment;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material.SOURCE;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A public, deterministic research.zip preview. No execution, network access or release authority. */
public final class ResearchSupplement {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern PRIVATE = Pattern.compile(
            "(?im)\\b(?:token|secret|authorization|cookie|private[_ -]?key)[\"']?\\s*[:=]"
            + "|(?:^|[\\s\"'=(,:])(?:~?/[^/\\s]+/|\\\\\\\\[\\w.-]+\\\\)"
            + "|^\\h*(?:user|assistant|system|developer)\\h*[:=]|\"role\"\\s*:\\s*\"(?:user|assistant|system|developer)\"");
    private static final Pattern INVALID_NAME = Pattern.compile(
            "(?i)^[. ]|[. ]$|[\\p{C}\\p{Zl}\\p{Zp}<>:\"/\\\\|?*]"
            + "|^(?:con|prn|aux|nul|com\\d|lpt\\d|clock\\$|conin\\$|conout\\$) *(?:\\.|$)");
    private static final String PROJECT = """
            name = "LocalReplay"
            defaultTargets = ["Solution"]
            [[lean_lib]]
            name = "Challenge"
            [[lean_lib]]
            name = "Solution"
            """;

    private final byte[] zip;
    private final String sha256;
    private final String description;

    private ResearchSupplement(Map<String, byte[]> files, String status) throws IOException {
        var sums = new StringBuilder();
        var listing = new StringBuilder();
        files.forEach((path, bytes) -> {
            String hash = digest(bytes);
            sums.append(hash).append("  ").append(path).append('\n');
            listing.append(line(path, bytes, hash));
        });
        byte[] checks = sums.toString().getBytes(UTF_8);
        files.put("SHA256SUMS", checks);
        listing.append(line("SHA256SUMS", checks, digest(checks)));
        var buffer = new ByteArrayOutputStream();
        try (var archive = new ZipOutputStream(buffer, UTF_8)) {
            for (var file : files.entrySet()) {
                var entry = new ZipEntry(file.getKey());
                entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
                entry.setMethod(ZipEntry.STORED);
                byte[] bytes = file.getValue();
                entry.setSize(bytes.length);
                var crc = new CRC32();
                crc.update(bytes);
                entry.setCrc(crc.getValue());
                archive.putNextEntry(entry);
                archive.write(bytes);
                archive.closeEntry();
            }
        }
        zip = buffer.toByteArray();
        sha256 = digest(zip);
        description = line("research.zip", zip, sha256) + status + "\n" + listing
                + "请逐份核对文件名、正文、注释、数据和再分发权限。打包时未重新编译、重放证明或复现实验。";
    }

    /** Only the numbered manuscript and its receipt-bound Lean inputs are selected automatically. */
    public static ResearchSupplement build(Notebook book, String id, int edition) throws IOException {
        return build(book, id, edition, List.of());
    }

    /** Include only these explicitly selected public data files, never their directories or local paths. */
    public static ResearchSupplement build(Notebook book, String id, int edition, List<Path> data) throws IOException {
        return assemble(book, id, edition, data, (revision, source) -> proofFiles(book, id, revision, source));
    }

    /** Use the exact proof selection shown in the consent preview, including a later same-edition replay.
     * A skipped or missing check must not silently rediscover an earlier workflow pass. */
    public static ResearchSupplement forPublication(Notebook book, String id, int edition, List<Path> data,
                                                     Optional<Formalization.Result> proof) throws IOException {
        return assemble(book, id, edition, data, (revision, source) -> {
            if (proof.isEmpty()) return Map.of();
            if (!proof.get().passed()) throw new IOException();
            return checkedProof(book.store(), id, source, revision, proof.get().receipts());
        });
    }

    @FunctionalInterface
    private interface ProofFiles {
        Map<String, byte[]> read(String revision, String source) throws IOException;
    }

    private static ResearchSupplement assemble(Notebook book, String id, int edition, List<Path> data,
                                               ProofFiles selected) throws IOException {
        var files = new TreeMap<String, byte[]>();
        var rebuilds = new HashMap<Path, String>();
        try {
            addData(files, List.copyOf(data), book.collection(), rebuilds);
        } catch (IOException | RuntimeException | OutOfMemoryError | StackOverflowError invalid) {
            throw new IOException("无法核对公开数据。请选择可读且不重名的普通文件，检查内存、文件名、链接、私人内容与凭据。");
        }
        try {
            int count = files.size();
            var store = book.store();
            var preview = ReproductionBundle.preview(store, id, edition, Set.of(SOURCE));
            byte[] source = preview.bytes(SOURCE);
            String tex = new String(source, UTF_8);
            boolean manuscript = !Notebook.PDF_IMPORT_SOURCE.equals(tex);
            if (manuscript) {
                if (!preview.disclosure().equals(ReproductionBundle.DISCLOSURE)) throw new IOException();
                check(tex);
                var draft = ArticleSource.read(tex);
                if (draft.isPresent()) check(draft.get().title() + "\n" + draft.get().body());
                files.put("paper/main.tex", source);
            }
            String revision = LessonBook.archivedRevision(store, id, edition);
            var proof = selected.read(revision, digest(source));
            files.putAll(proof);
            var version = store.open(id).versions().get(edition - 1);
            // PaperStore verifies the edition hashes. Use the very same PDF for the
            // comparison and for the main-file digest printed in the supplement.
            byte[] archived = version.pdf().isPresent() ? store.readPdf(id, edition) : null;
            for (var archive : rebuilds.entrySet()) {
                if (archived == null) throw new IOException();
                RebuiltAttachment.verify(archive.getKey(), archive.getValue(), edition, tex, archived);
            }
            String pdf = archived == null ? "" : digest(archived);
            if (!Arrays.equals(source, store.readVersion(id, edition).getBytes(UTF_8))) throw new IOException();
            String status = "第 " + edition + " 版 · " + (manuscript ? "已含归档源码" : "缺少论文源码")
                    + (pdf.isEmpty() ? " · 缺少主 PDF" : " · 主 PDF 单独发布")
                    + (proof.isEmpty() ? "\n缺少可核对的同版 Lean 证明、依赖及公理检查。"
                    : "\n已含同版 Lean 题面、解答、依赖及公理检查。")
                    + (count == 0 ? "\n未附支撑数据。" : "\n已选公开数据 " + count + " 份，请人工核对与本版的对应关系及二进制内容。");
            files.put("README.md", readme(edition, pdf, manuscript ? tex : "", !proof.isEmpty(), count).getBytes(UTF_8));
            return new ResearchSupplement(files, status);
        } catch (OutOfMemoryError | StackOverflowError unavailable) {
            throw new IOException("可用内存不足或材料结构过深，无法完整核对研究附件。");
        } catch (IOException | RuntimeException invalid) {
            // Do not propagate parser errors, file names, document excerpts or host paths.
            throw new IOException("无法生成研究附件。请核对同版存档与源码，移除私密内容、外部引用和链接。");
        }
    }

    public byte[] zip() { return zip.clone(); }
    public String sha256() { return sha256; }
    public String description() { return description; }

    static void check(String text) throws IOException {
        OutboundMaterial.check(text, true);
        if (PRIVATE.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).find()) throw new IOException();
    }

    static String checkName(String name) throws IOException {
        String normalized = Normalizer.normalize(name, Normalizer.Form.NFKC);
        if (INVALID_NAME.matcher(normalized).find()) throw new IOException();
        check(name);
        return normalized;
    }

    private static void addData(Map<String, byte[]> files, List<Path> data, Path collection,
                                Map<Path, String> rebuilds) throws IOException {
        var names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (Path item : data) {
            Path file = item.toAbsolutePath();
            String name = file.getFileName().toString();
            if (name.getBytes(UTF_8).length > 255 || !names.add(checkName(name))) throw new IOException();
            // Working trees also hold private workflow, chat and audit records.
            if (file.startsWith(collection)) {
                var relative = collection.relativize(file);
                if (relative.getNameCount() < 3 || !Set.of("experiments", "data").contains(relative.getName(1).toString()))
                    throw new IOException();
            }
            byte[] bytes = RecoveryFiles.read(file);
            // The embedded PDF has binary streams. Bind the structural check to the exact
            // selected bytes, even if the file is changed before the archive is inspected.
            if (RebuiltAttachment.recognizes(bytes)) rebuilds.put(file, digest(bytes));
            else SupplementArchive.check(name, bytes);
            files.put("data/" + name, bytes);
        }
    }

    private static Map<String, byte[]> proofFiles(Notebook book, String id, String revision, String source)
            throws IOException {
        var run = book.run(id);
        if (run.isEmpty()) return Map.of();
        for (var event : run.get().history().reversed()) {
            if (event.step() != 4) continue;
            if (event.action() == ResearchRun.Action.SKIP) break;
            var report = event.report();
            if (event.action() != ResearchRun.Action.PASS || report == null || !revision.equals(report.revision()))
                continue;
            if (!report.gaps(4).isEmpty()) break;
            try {
                return checkedProof(book.store(), id, source, revision, report.receipts());
            } catch (IOException | RuntimeException missing) {
                // A historical pass may have lost its files. Never substitute a draft or a different edition.
                break;
            }
        }
        return Map.of();
    }

    private static byte[] evidence(PaperStore store, String id, String name, String hash) throws IOException {
        byte[] bytes = store.readEvidence(id, name, Formalization.readBudget()).orElseThrow(IOException::new);
        if (!digest(bytes).equals(hash)) throw new IOException();
        return bytes;
    }

    private static byte[] receipt(PaperStore store, String id, List<StepReport.Receipt> checks, StepReport.Check kind)
            throws IOException {
        var entry = checks.stream().filter(r -> r.check() == kind).findFirst().orElseThrow(IOException::new);
        if (!entry.location().matches("sha256:[a-f0-9]{64}")) throw new IOException();
        String hash = entry.location().substring(7);
        return evidence(store, id, "research/proofs/" + hash + ".json", hash);
    }

    // The private receipts select the public files. No report, command output, host, session or raw ledger is copied.
    private static Map<String, byte[]> checkedProof(PaperStore store, String id, String source, String revision,
                                                    List<StepReport.Receipt> checks) throws IOException {
        byte[] inventory = receipt(store, id, checks, StepReport.Check.INVENTORY);
        byte[] replay = receipt(store, id, checks, StepReport.Check.LOCAL_PROOFS);
        var claims = JSON.readValue(inventory, Formalization.Inventory.class);
        var result = Formalization.verify(store.open(id).directory(), revision, claims.session(), inventory, replay);
        if (!result.passed() || !checks.containsAll(result.receipts())
                || !claims.manuscriptSha256().equals(Map.of("main.tex", source))) throw new IOException();
        var comparison = JSON.readValue(replay, Formalization.Replay.class).runs().stream()
                .filter(r -> r.tool() == Formalization.Tool.COMPARATOR).findFirst().orElseThrow(IOException::new);
        var inputs = comparison.inputs();
        if (!inputs.challengeModule().equals("Challenge") || !inputs.solutionModule().equals("Solution"))
            throw new IOException();
        byte[] challenge = evidence(store, id, "lean/Challenge.lean", inputs.challengeSha256());
        byte[] solution = evidence(store, id, "lean/Solution.lean", inputs.solutionSha256());
        var headers = LocalProofVerifier.reviewHeaders(challenge, solution);
        if (headers.size() != claims.claims().size() || headers.size() != comparison.targets().size())
            throw new IOException();
        byte[] manifest = evidence(store, id, "lean/lake-manifest.json", inputs.manifestSha256());
        byte[] config = evidence(store, id, "lean/comparator.json", inputs.configSha256());
        checkProject(JSON.readTree(manifest), JSON.readTree(config));

        var registration = evidence(store, id, "research/claims.json", claims.claimsSha256());
        var locations = new HashMap<String, JsonNode>();
        for (var row : JSON.readTree(registration).path("claims")) {
            var lines = row.path("locations");
            if (lines.isArray()) locations.put(row.path("target").textValue(), lines);
        }
        var audit = new StringBuilder(new String(solution, UTF_8)).append('\n');
        var targets = JSON.createArrayNode();
        for (var target : comparison.targets()) {
            if (!target.statementSha256().equals(headers.get(target.target()))) throw new IOException();
            audit.append("#print axioms ").append(target.target()).append('\n');
            var row = targets.addObject().put("target", target.target()).put("statementSha256", target.statementSha256());
            row.set("axioms", JSON.valueToTree(target.axioms()));
            // The original ledger also contains private notes. Keep only numbered body lines.
            var lines = locations.get(target.target());
            if (lines != null) {
                var publicLines = row.putArray("locations");
                for (var line : lines) if (line.asText().matches("L[1-9][0-9]*")) publicLines.add(line.asText());
            }
        }
        var files = Map.of("lean/Challenge.lean", challenge, "lean/Solution.lean", solution,
                "lean/lean-toolchain", (inputs.toolchain() + "\n").getBytes(UTF_8),
                "lean/lake-manifest.json", manifest, "lean/lakefile.toml", PROJECT.getBytes(UTF_8),
                "lean/comparator.json", config, "lean/Audit.lean", audit.toString().getBytes(UTF_8),
                "lean/claims.json", JSON.writeValueAsBytes(targets));
        for (byte[] bytes : files.values()) check(new String(bytes, UTF_8));
        return files;
    }

    // Formalization.verify already checks the comparator's modules, names, permitted axioms and digests.
    // Also exclude free-form fields and local dependency locations from the public copies.
    private static void checkProject(JsonNode lake, JsonNode config) throws IOException {
        if (!lake.path("packages").isEmpty() || !lake.path("packagesDir").asText(".lake/packages").equals(".lake/packages")
                || !lake.path("lakeDir").asText(".lake").equals(".lake")
                || !lake.path("name").asText("LocalReplay").equals("LocalReplay")
                || lake.has("fixedToolchain") && !lake.get("fixedToolchain").isBoolean()
                || lake.has("schemaVersion") && !lake.get("schemaVersion").isIntegralNumber()
                || lake.has("version") && !lake.get("version").asText().matches("[0-9]+(?:\\.[0-9]+\\.[0-9]+)?")
                || !Set.of("version", "schemaVersion", "name", "packages", "lakeDir", "packagesDir", "fixedToolchain")
                        .containsAll(lake.propertyStream().map(Map.Entry::getKey).toList())
                || !Set.of("challenge_module", "solution_module", "theorem_names", "definition_names", "permitted_axioms")
                        .containsAll(config.propertyStream().map(Map.Entry::getKey).toList()))
            throw new IOException();
    }

    private static String manuscriptInstructions(String source) {
        if (source.isEmpty()) return "No manuscript source was supplied.";
        // Match TexCompiler's OT1 startup without changing the archived source or copying build logs.
        String input = source.contains("\\$") ? "\"\\DeclareTextSymbol{\\textdollar}{OT1}{36}\\input{main.tex}\"" : "main.tex";
        return """
                Inspect paper/main.tex as UTF-8. The article template uses pdfLaTeX, article,
                amsmath, amssymb, AMS fonts, a prepared format and a font map. Use a clean
                offline directory with automatic package installation disabled. After review,
                copy only main.tex there and run the command for your installation once.

                MiKTeX

                    pdflatex --miktex-disable-maintenance --miktex-disable-diagnose --disable-installer --disable-write18 --dont-parse-first-line -halt-on-error -interaction=nonstopmode %1$s

                TeX Live

                    pdflatex -no-shell-escape -no-parse-first-line -halt-on-error -interaction=nonstopmode %1$s

                Compare the rendered pages to the separate PDF. File IDs and metadata may differ.
                Check for additional dependencies before compiling a custom manuscript.""".formatted(input);
    }

    private static String readme(int edition, String pdf, String source, boolean proof, int data) {
        return """
                # Research supplement

                Archived edition %s. %s
                Use "sha256sum -c SHA256SUMS" in this directory to check every other file.
                Review all inputs in isolation before use. Packaging did not rerun any build,
                proof checker or experiment and does not certify independent verification.

                ## Manuscript
                %s

                ## Formal proofs
                %s

                ## Supporting data
                %s
                """.formatted(Integer.toString(edition), pdf.isEmpty() ? "Main PDF unavailable."
                : "The separate main PDF has SHA-256 " + pdf + ".",
                manuscriptInstructions(source),
                proof ? """
                        Use the toolchain pinned in lean/lean-toolchain. No external Lake packages are required.
                        In lean/, check Solution.lean with "lean Solution.lean" and run "lean Audit.lean"
                        to compare the printed axiom dependencies with the archived results in claims.json.
                        Locations such as L3 refer to lines of the manuscript body before typesetting.
                        Audit.lean repeats the solution and adds one #print axioms per declaration.
                        Challenge.lean is a statement template with intentional placeholders.
                        For the sandboxed comparison use Linux with bubblewrap and the matching Lake
                        as an unprivileged user. In a fresh copy of lean/ without a .lake directory,
                        review the project files and run "lake comparator" with comparator.json.
                        Native Windows lacks this Linux sandbox. The two lean commands alone do
                        not compare the solution against the challenge.
                        The checks recorded for this edition were local.""" : "No matching verified Lean inputs or axiom checks available.",
                data == 0 ? "No supporting data supplied."
                        : "data/ contains explicitly selected files. Their correspondence to the article requires manual review.");
    }

    private static String line(String name, byte[] bytes, String hash) {
        return name + " · " + bytes.length + " 字节 · SHA-256 " + hash + "\n";
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
