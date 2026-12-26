package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.paperio.PdfDisclosure;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.DepositMetadata.required;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoApi.DEPOSITS;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoApi.JSON;

/**
 * A single account and site for depositing a new, open, single-PDF preprint.
 * Call from a background worker. Only an explicit user action may call publish.
 */
public final class ZenodoClient implements AutoCloseable {
    /** Separate HTTPS destinations with separate credentials. */
    public enum Site {
        /** Test service with its own accounts and tokens. */
        SANDBOX("https://sandbox.zenodo.org", "10.5072/zenodo."),
        /** Live service. Publishing creates a public record. */
        PRODUCTION("https://zenodo.org", "10.5281/zenodo.");

        final String origin;
        final String doiPrefix;

        Site(String origin, String doiPrefix) {
            this.origin = origin;
            this.doiPrefix = doiPrefix;
        }
    }

    /**
     * Author selected for public attribution.
     * @param name Family, Given
     * @param affiliation optional approved public affiliation
     * @param orcid optional identifier or full ORCID URL
     */
    public record Author(String name, String affiliation, String orcid) {
        /** Checks single-line author fields before normalization and verifies the ORCID check digit. */
        public Author {
            checkLine(name);
            checkLine(affiliation);
            checkLine(orcid);
            name = required(name);
            if (!name.matches("[^,]+,\\s*[^,\\s][^,]*")) {
                throw new IllegalArgumentException("请按姓、英文逗号、名的顺序填写作者。");
            }
            affiliation = affiliation == null ? "" : affiliation.strip();
            orcid = DepositMetadata.orcid(orcid);
        }

        private static void checkLine(String value) {
            if (value != null && value.codePoints().anyMatch(c -> switch (Character.getType(c)) {
                case Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR,
                        Character.PARAGRAPH_SEPARATOR, Character.SURROGATE -> true;
                default -> false;
            })) {
                throw new IllegalArgumentException("作者姓名、单位和 ORCID 请各填一行，移除控制字符。");
            }
        }
    }

    /**
     * Only the approved public fields belong here.
     * @param title English manuscript title
     * @param abstractText plain-text abstract
     * @param aiDisclosure explicit AI use statement, including purpose and scope when relevant
     * @param authors ordered human authors
     * @param keywords selected public keywords
     * @param date first publication date
     * @param license Zenodo license identifier
     */
    public record Metadata(String title, String abstractText, String aiDisclosure, List<Author> authors,
                           List<String> keywords, LocalDate date, String license) {
        /** Copies the author's choices before preview. */
        public Metadata {
            title = required(title);
            abstractText = required(abstractText);
            aiDisclosure = required(aiDisclosure);
            authors = List.copyOf(authors);
            keywords = keywords.stream().map(DepositMetadata::required).toList();
            license = required(license);
            if (authors.isEmpty() || date == null || !license.matches("[A-Za-z0-9.+-]{1,80}")) {
                throw new IllegalArgumentException("请检查作者、发布日期和 Zenodo 许可。");
            }
        }
    }

    /**
     * Caller must resolve actual research and passing audit evidence for this exact PDF locally.
     * @param verifiedPdfSha256 digest tied to the audit
     * @param humanResearchEvidenceId local evidence of work by human authors
     * @param passedReferenceAuditId passing reference audit for the reviewed version
     * @param publicationRightsConfirmed author approvals and distribution rights checked
     */
    public record Review(String verifiedPdfSha256, String humanResearchEvidenceId,
                         String passedReferenceAuditId, boolean publicationRightsConfirmed) {
    }

    /** The user has just confirmed public release of the displayed plan. */
    public enum Confirmation {
        /** The public release button was activated by the author. */
        PUBLIC_RELEASE
    }

    /** Durable checkpoints, including the two ambiguous states before non-repeatable requests. */
    public enum Stage {
        /** Creation requested. Inspect remote drafts before any further attempt. */
        CREATING,
        /** Known draft identifier. */
        DRAFT,
        /** Upload acknowledged, pending verification. */
        UPLOADED,
        /** Publication requested. The response may have been lost. */
        PUBLISHING,
        /** Awaiting the public record or DOI. */
        PENDING,
        /** Anonymous API readback and PDF bytes match the plan. */
        VERIFIED
    }

    /**
     * Token-free progress for the caller's per-account journal.
     * @param site selected service
     * @param paperId local paper identifier
     * @param version local edition
     * @param sha256 exact uploaded PDF digest
     * @param stage last recorded checkpoint
     * @param depositId remote identifier or zero if unknown
     * @param doi verified record DOI or empty
     * @param conceptDoi series DOI or empty
     */
    public record Receipt(Site site, String paperId, String version, String sha256, Stage stage,
                          long depositId, String doi, String conceptDoi) {
        /** {@return the public page for a verified preprint} */
        public URI publicUrl() {
            if (stage != Stage.VERIFIED) {
                throw new IllegalStateException("尚未核验公开记录。");
            }
            return URI.create(site.origin + "/records/" + depositId);
        }
    }

    private record Edition(String paperId, String version) {
    }

    private record DepositBinding(Edition edition, String sha256) { }

    /** Local preview of the one PDF that will be published as main.pdf. Bound to this session. */
    public static final class Plan {
        private final Object session;
        private final Edition edition;
        private final Path pdf;
        private final String sha256;
        private final String md5;
        private final int size;
        private final ObjectNode metadata;

        private Plan(Object session, Edition edition, Path pdf, Metadata metadata) throws IOException {
            this.session = session;
            this.edition = edition;
            this.pdf = pdf.toAbsolutePath();
            this.metadata = DepositMetadata.encode(metadata);
            byte[] bytes = readPdf();
            var risks = PdfDisclosure.inspect(bytes, metadata.authors().stream().map(Author::name).toList(),
                    metadata.title(), metadata.abstractText(), metadata.keywords());
            if (!risks.isEmpty()) {
                throw new IOException("请先清理 PDF 中未确认的公开内容，再重新预览。" + risks);
            }
            size = bytes.length;
            sha256 = digest("SHA-256", bytes);
            md5 = digest("MD5", bytes); // Required by Zenodo's deposit file checksum field.
        }

        /** {@return the SHA-256 of the reviewed local file} */
        public String sha256() {
            return sha256;
        }

        /** {@return the exact PDF size in bytes} */
        public int size() {
            return size;
        }

        private byte[] readPdf() throws IOException {
            try {
                return PaperPdf.readValidated(pdf);
            } catch (IOException | SecurityException failure) {
                throw new IOException("无法核对 PDF，请检查文件和读取权限。");
            }
        }

        private byte[] unchangedPdf() throws IOException {
            byte[] current = readPdf();
            if (!sha256.equals(digest("SHA-256", current))) {
                throw new IOException("预览后 PDF 已更改。请重新核查本版。");
            }
            return current;
        }
    }

    private final Object session = new Object();
    private final Site site;
    private final ZenodoApi api;
    private final Set<Edition> started = ConcurrentHashMap.newKeySet();
    private final Map<Long, DepositBinding> deposits = new ConcurrentHashMap<>();

    /**
     * Opens a session without contacting Zenodo.
     * @param site account destination
     * @param token personal access token, copied so the caller can clear its array immediately
     */
    public ZenodoClient(Site site, char[] token) {
        this(site, token, ZenodoApi.https());
    }

    ZenodoClient(Site site, char[] token, ZenodoApi.Transport transport) {
        this.site = Objects.requireNonNull(site);
        api = new ZenodoApi(site, token, transport);
    }

    /**
     * Reads only the draft list. Success does not establish write or publication permissions.
     * @throws IOException if the draft list is unavailable
     */
    public void testConnection() throws IOException {
        if (!api.json("GET", DEPOSITS + "?status=draft&size=1", null, 200).isArray()) {
            throw new IOException("无法读取 Zenodo 草稿列表。");
        }
    }

    /**
     * Freezes metadata and checks an authorized local PDF without a network request.
     * @param paperId local paper identifier
     * @param version local edition identifier
     * @param pdf exact approved manuscript file
     * @param metadata fields selected for public disclosure
     * @return session-bound preview
     * @throws IOException if validation fails or the file contains unapproved structural data
     */
    public Plan prepare(String paperId, String version, Path pdf, Metadata metadata) throws IOException {
        return new Plan(session, new Edition(required(paperId), required(version)), pdf, metadata);
    }

    /**
     * Checks a journal binding locally, before reserving a release or using a cached receipt.
     * @param plan preview from this session
     * @param expectedSite journal destination
     * @param expectedPaperId permanent identifier of the journal's paper
     * @param expectedVersion local edition tracked by the journal
     * @throws IOException if the session, destination or edition differs
     */
    public void checkPreview(Plan plan, Site expectedSite, String expectedPaperId, String expectedVersion)
            throws IOException {
        checkSession(plan);
        if (site != expectedSite || !plan.edition.paperId.equals(expectedPaperId)
                || !plan.edition.version.equals(expectedVersion)) {
            throw new IOException("请核对预览和发布记录的站点、论文及版本。");
        }
    }

    /**
     * Creates a new deposit once per edition in this session. The checkpoint must persist progress
     * synchronously and refuse a second CREATING reservation across restarts. On error consult the
     * last checkpoint and remote status. Never retry creation or publication automatically.
     * @param plan displayed local preview
     * @param review version-specific evidence checked by the caller
     * @param confirmation explicit user action on this preview
     * @param checkpoint per-account journal writer
     * @return pending or verified receipt
     * @throws IOException if checks fail or a network operation cannot be confirmed
     */
    public Receipt publish(Plan plan, Review review, Confirmation confirmation,
                           Consumer<Receipt> checkpoint) throws IOException {
        checkSession(plan);
        if (confirmation != Confirmation.PUBLIC_RELEASE || review == null || !review.publicationRightsConfirmed()
                || !plan.sha256.equals(review.verifiedPdfSha256()) || review.humanResearchEvidenceId() == null
                || review.humanResearchEvidenceId().isBlank() || review.passedReferenceAuditId() == null
                || review.passedReferenceAuditId().isBlank() || checkpoint == null) {
            throw new IOException("请核对本版研究证据、引用回执、发布授权及操作记录。");
        }
        plan.unchangedPdf();
        if (!started.add(plan.edition)) {
            throw new IOException("本版已有发布操作，请核对原草稿或公开记录。");
        }
        checkpoint.accept(receipt(plan, Stage.CREATING, 0));
        ObjectNode payload = JSON.createObjectNode();
        payload.set("metadata", plan.metadata);
        // Persisting each checkpoint may block while the author edits or replaces the local file.
        plan.unchangedPdf();
        JsonNode draft = api.json("POST", DEPOSITS, JSON.writeValueAsBytes(payload), 201);
        long id = identifier(draft.path("id"));
        if (id <= 0) {
            throw new IOException("未收到有效草稿编号，请到 Zenodo 检查已有草稿。");
        }
        // A conflicting response must not bind the journal to someone else's deposit, even for identical PDFs.
        rememberDeposit(plan, id);
        checkpoint.accept(receipt(plan, Stage.DRAFT, id));
        checkDraft(draft, plan, id, 0);
        String file = api.filePath(draft);
        byte[] pdf = plan.unchangedPdf();
        api.upload(file, pdf);
        checkpoint.accept(receipt(plan, Stage.UPLOADED, id));
        if (!Arrays.equals(pdf, api.download(file, plan.size))) {
            throw new IOException("远端 PDF 与预览文件不符。");
        }
        String path = DEPOSITS + "/" + id;
        JsonNode readback = api.json("GET", path, null, 200);
        checkDraft(readback, plan, id, 1);
        if (!file.equals(api.filePath(readback)) || !draft.path("owner").equals(readback.path("owner"))
                || !draft.path("metadata").equals(readback.path("metadata"))) {
            throw new IOException("上传期间草稿归属或元数据已更改。");
        }
        checkFile(readback, plan);
        plan.unchangedPdf();
        checkpoint.accept(receipt(plan, Stage.PUBLISHING, id));
        plan.unchangedPdf();
        api.publish(path);
        Receipt pending = receipt(plan, Stage.PENDING, id);
        checkpoint.accept(pending);
        Receipt result = verifyPublic(plan, id);
        if (result.stage == Stage.VERIFIED) {
            checkpoint.accept(result);
        }
        return result;
    }

    /**
     * Anonymous, read-only recovery after publication or a lost response. Does not repeat any writes.
     * @param plan original preview or one reconstructed from the saved edition
     * @param depositId remote identifier from the journal
     * @return pending or verified receipt for the public record
     * @throws IOException if public content differs or cannot be checked
     */
    public Receipt verifyPublic(Plan plan, long depositId) throws IOException {
        rememberDeposit(plan, depositId);
        String path = "/api/records/" + depositId;
        JsonNode record = api.json("GET", path, null, 200);
        if (record.isMissingNode()) {
            return receipt(plan, Stage.PENDING, depositId);
        }
        String doi = optionalDoi(record, "doi");
        String concept = checkIdentifiers(record, depositId);
        if (doi.isBlank()) return receipt(plan, Stage.PENDING, depositId);
        DepositMetadata.checkPublic(record.path("metadata"), plan.metadata);
        checkFile(record, plan);
        byte[] published = api.download(path + "/files/main.pdf/content", plan.size);
        if (!plan.sha256.equals(digest("SHA-256", published))) {
            throw new IOException("公开 PDF 与本次发布版本不一致。");
        }
        return new Receipt(site, plan.edition.paperId, plan.edition.version, plan.sha256,
                Stage.VERIFIED, depositId, doi, concept);
    }

    /**
     * Restore a known deposit binding locally, including when a journal already has a verified receipt.
     * @param plan current preview matched to the journal's site, paper, version and PDF
     * @param depositId original deposit ID, never the series DOI
     * @throws IOException if the preview belongs to another session or the ID conflicts
     */
    public void rememberDeposit(Plan plan, long depositId) throws IOException {
        checkSession(plan);
        if (depositId <= 0) throw new IOException("需要已知的 Zenodo 记录编号。");
        var binding = new DepositBinding(plan.edition, plan.sha256);
        var previous = deposits.putIfAbsent(depositId, binding);
        if (previous != null && !previous.equals(binding)) {
            throw new IOException("此 Zenodo 编号已关联其他论文、版本或 PDF，请在原站点核对，勿重复提交。");
        }
        started.add(plan.edition);
    }

    // A new version has its own deposit ID and DOI. The series DOI may be shared
    // with its predecessors, but neither it nor a production DOI identifies a sandbox version.
    private String checkIdentifiers(JsonNode record, long id) throws IOException {
        String expected = site.doiPrefix + id;
        String concept = optionalDoi(record, "conceptdoi");
        if (identifier(record.path("id")) != id || !optionalMatches(record, expected)
                || !optionalMatches(record.path("metadata"), expected)) {
            throw new IOException("Zenodo 记录编号或版本 DOI 不匹配。");
        }
        if (!concept.isEmpty() && (!concept.startsWith(site.doiPrefix) || concept.equals(expected)
                || !concept.substring(site.doiPrefix.length()).matches("[1-9][0-9]{0,18}"))) {
            throw new IOException("Zenodo 系列 DOI 与站点或版本不符。");
        }
        return concept;
    }

    private static boolean optionalMatches(JsonNode source, String expected) throws IOException {
        String value = optionalDoi(source, "doi");
        return value.isBlank() || expected.equals(value);
    }

    private static String optionalDoi(JsonNode record, String field) throws IOException {
        if (!record.hasNonNull(field)) return "";
        if (!record.path(field).isTextual()) throw new IOException("Zenodo DOI 格式异常。");
        return record.get(field).textValue();
    }

    // The JSON APIs can return a decimal string or an integer. Never truncate a
    // floating-point value or wrap an oversized numeric ID into a different record.
    private static long identifier(JsonNode value) {
        if (value.isIntegralNumber() && value.canConvertToLong()) return value.longValue();
        if (!value.isTextual() || !value.textValue().matches("[1-9][0-9]{0,18}")) return 0;
        try {
            return Long.parseLong(value.textValue());
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    private void checkSession(Plan plan) throws IOException {
        if (plan == null || plan.session != session) {
            throw new IOException("请在当前账号及站点重新预览。");
        }
    }

    private Receipt receipt(Plan plan, Stage stage, long id) {
        return new Receipt(site, plan.edition.paperId, plan.edition.version, plan.sha256, stage, id, "", "");
    }

    private void checkDraft(JsonNode draft, Plan plan, long id, int files) throws IOException {
        checkIdentifiers(draft, id);
        if (identifier(draft.path("owner")) <= 0
                || !draft.path("submitted").isBoolean() || draft.path("submitted").asBoolean()
                || !draft.path("files").isArray() || draft.path("files").size() != files) {
            throw new IOException("草稿编号、归属、状态或附件数量不符。");
        }
        DepositMetadata.check(draft.path("metadata"), plan.metadata);
    }

    private static void checkFile(JsonNode record, Plan plan) throws IOException {
        JsonNode files = record.path("files");
        if (!files.isArray() || files.size() != 1) throw new IOException("Zenodo 附件数量与预览不符。");
        JsonNode file = files.path(0);
        if (!matchesFileField(file, "filename", "key", "main.pdf"))
            throw new IOException("Zenodo 附件名与预览不符。");
        if (!matchesFileField(file, "filesize", "size", Integer.toString(plan.size)))
            throw new IOException("Zenodo 附件字节数与预览不符。");
        String checksum = file.path("checksum").asText("").replaceFirst("^md5:", "");
        if (!plan.md5.equalsIgnoreCase(checksum)) throw new IOException("Zenodo 附件校验值与预览不符。");
    }

    // The deposit and public APIs use different keys. If both occur, neither may contradict the preview.
    private static boolean matchesFileField(JsonNode file, String draft, String published, String expected) {
        return (file.has(draft) || file.has(published))
                && (!file.has(draft) || expected.equals(file.path(draft).asText()))
                && (!file.has(published) || expected.equals(file.path(published).asText()));
    }

    private static String digest(String algorithm, byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("缺少文件校验算法。", e);
        }
    }

    /** Clears the session credential and stops subsequent network requests. */
    @Override
    public void close() {
        api.close();
    }
}
