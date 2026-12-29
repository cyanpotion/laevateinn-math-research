package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.paperio.PdfDisclosure;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.DepositMetadata.required;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoApi.DEPOSITS;
import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoApi.JSON;

/**
 * A single account and site for depositing a new, open, single-PDF preprint.
 * Call from a background worker. Only an explicit user action may call publish.
 */
public final class ZenodoClient implements AutoCloseable {
    /** The current request could not be routed and was never sent. Earlier writes remain recorded. */
    public static final class RouteUnavailable extends IOException {
        private static final long serialVersionUID = 1L;

        RouteUnavailable() {
            super("Zenodo 本次请求尚未发出，请核对网络代理设置和已有发布记录。");
        }
    }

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
            affiliation = affiliation == null ? "" : DepositMetadata.strip(affiliation);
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
        VERIFIED,
        /** The initial deposit POST was explicitly denied before a draft was created. */
        CREATE_REJECTED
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
        /** {@return whether the version DOI and optional series DOI identify distinct records on this site} */
        public boolean hasValidIdentifiers() {
            return site != null && depositId > 0 && (site.doiPrefix + depositId).equals(doi)
                    && validSeries(site, depositId, conceptDoi);
        }

        /** {@return the public page for a verified preprint} */
        public URI publicUrl() {
            if (stage != Stage.VERIFIED || !hasValidIdentifiers()) {
                throw new IllegalStateException("尚未核验公开记录。");
            }
            return URI.create(site.origin + "/records/" + depositId);
        }
    }

    private record Edition(String paperId, String version) {
    }

    private record DepositBinding(Edition edition, String sha256) { }

    /** Recheck the reviewed local manuscript, metadata and authorization immediately before each write. */
    @FunctionalInterface
    public interface Recheck {
        void verify() throws IOException;
    }

    /** Local preview of the one PDF that will be published as main.pdf. Bound to this session. */
    public static final class Plan {
        private final Object session;
        private final Edition edition;
        private final Path pdf;
        private final String sha256;
        private final String md5;
        private final int size;
        private final ObjectNode metadata;
        private final Receipt previous;
        private final int previousSize;
        private final Recheck recheck;

        private Plan(Object session, Edition edition, Path pdf, Metadata metadata, Receipt previous,
                     int previousSize, Recheck recheck) throws IOException {
            this.session = session;
            this.edition = edition;
            this.previous = previous;
            this.previousSize = previousSize;
            this.recheck = Objects.requireNonNull(recheck);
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
                return PaperPdf.readBook(pdf);
            } catch (IOException | SecurityException failure) {
                throw new IOException("无法核对 PDF，请检查文件和读取权限。");
            }
        }

        private byte[] unchangedPdf() throws IOException {
            recheck.verify();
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
    // Update both directions under the session lock. Zero means creation has no known ID yet.
    private final Map<Edition, Long> started = new HashMap<>();
    private final Map<Long, DepositBinding> deposits = new HashMap<>();

    /**
     * Opens a session without contacting Zenodo.
     * @param site account destination
     * @param token personal access token, copied so the caller can clear its array immediately
     */
    public ZenodoClient(Site site, char[] token) {
        this(site, token, Objects.requireNonNullElse(ProxySelector.getDefault(), HttpClient.Builder.NO_PROXY));
    }

    /**
     * Opens a local session. Every HTTP exchange consults the player's current route independently.
     * @param site account destination
     * @param token personal access token, copied upon construction
     * @param network live selector for this player
     */
    public ZenodoClient(Site site, char[] token, ProxySelector network) {
        this(site, token, network, null);
    }

    ZenodoClient(Site site, char[] token, ZenodoApi.Transport transport) {
        this(site, token, HttpClient.Builder.NO_PROXY, Objects.requireNonNull(transport));
    }

    ZenodoClient(Site site, char[] token, ProxySelector network, ZenodoApi.Transport transport) {
        this.site = Objects.requireNonNull(site);
        api = new ZenodoApi(site, token, Objects.requireNonNull(network), transport);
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

    /** Read-only candidate lookup after a lost creation acknowledgement. Never adopt or publish a match. */
    public String locateDrafts(Plan plan) throws IOException {
        checkSession(plan);
        // A new session must remember the unresolved creation even if today's first page is empty.
        reserveEdition(plan);
        var rows = api.json("GET", DEPOSITS + "?status=draft&size=100", null, 200, plan::unchangedPdf);
        if (!rows.isArray()) throw new IOException("无法读取草稿清单。");
        var candidates = new java.util.LinkedHashSet<Long>();
        var inherited = new java.util.LinkedHashSet<Long>();
        for (var draft : rows) {
            long id = identifier(draft.path("id"));
            if (id <= 0) continue;
            var files = draft.path("files");
            try {
                checkDraftIdentity(draft, plan, id, files.size());
            } catch (IOException mismatch) {
                continue;
            }
            try {
                DepositMetadata.check(draft.path("metadata"), plan.metadata);
                if (!files.isEmpty()) checkFile(draft, plan);
                candidates.add(id);
            } catch (IOException mismatch) {
                // A lost newversion reply precedes both PUTs. The draft can still contain the
                // parent's title, description and PDF. Never claim these match the new edition.
                if (plan.previous != null && !plan.previous.conceptDoi().isEmpty() && files.size() == 1
                        && matchesFileField(files.get(0), "filename", "key", "main.pdf")) {
                    inherited.add(id);
                }
            }
        }
        // The archive or confirmed selection may have changed while waiting for the list.
        plan.unchangedPdf();
        return "已只读核对本站草稿列表的前 " + rows.size() + " 条。"
                + (candidates.isEmpty() && inherited.isEmpty() ? "未找到可匹配项，仍可能已建稿。" : "")
                + (candidates.isEmpty() ? "" : "候选草稿编号 " + candidates + "。")
                + (inherited.isEmpty() ? "" : "同系列候选草稿编号 " + inherited
                        + "。可能仍沿用旧版字段或附件，尚未确认属于本版。")
                + "请在原站点人工核对，未接管草稿或重新发布。";
    }

    /** Inspect a known, unpublished draft without resending any operation or disclosing remote fields. */
    public String inspectDraft(Plan plan, long id) throws IOException {
        rememberDeposit(plan, id);
        // The preceding anonymous lookup can outlive the confirmed edition. Recheck before
        // each credentialed read and before reporting a match to the player.
        var draft = api.json("GET", DEPOSITS + "/" + id, null, 200, plan::unchangedPdf);
        int count = draft.path("files").size();
        checkDraft(draft, plan, id, count);
        if (count != 0) {
            checkFile(draft, plan);
            byte[] pdf = api.download(api.filePath(draft), plan.size, plan::unchangedPdf);
            if (!plan.sha256.equals(digest("SHA-256", pdf))) {
                throw new IOException("原草稿附件与本版主 PDF 不符。");
            }
            checkUnchangedDraft(plan, id, draft);
        }
        plan.unchangedPdf();
        if (count == 0) return "已只读确认原草稿的元数据，当前尚无附件。请在原站点处理。";
        return "已只读确认原草稿的元数据、唯一附件和主 PDF。未续传或发布。";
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
        return prepare(paperId, version, pdf, metadata, null, () -> {});
    }

    /** Bind an optional last verified version and the desktop's local approval checks to one release. */
    public Plan prepare(String paperId, String version, Path pdf, Metadata metadata, Receipt previous, Recheck recheck)
            throws IOException {
        return prepare(paperId, version, pdf, metadata, previous, 0, recheck);
    }

    /** Bind the verified archive length to inherited downloads. Zero means only a receipt is available. */
    public Plan prepare(String paperId, String version, Path pdf, Metadata metadata, Receipt previous,
                        int previousSize, Recheck recheck) throws IOException {
        var edition = new Edition(required(paperId), required(version));
        if (previousSize < 0 || previous == null && previousSize != 0) throw new IOException("上一版 PDF 大小无效。");
        if (previous != null && (previous.stage() != Stage.VERIFIED || previous.site() != site
                || !edition.paperId.equals(previous.paperId()) || edition.version.equals(previous.version())
                || !previous.hasValidIdentifiers() || previous.version() == null || previous.version().isBlank()
                || previous.sha256() == null || !previous.sha256().matches("[0-9a-f]{64}"))) {
            throw new IOException("上一版的站点、论文、版本或发布回执不符。");
        }
        return new Plan(session, edition, pdf, metadata, previous, previousSize, recheck);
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
     * synchronously and refuse another CREATING reservation unless CREATE_REJECTED was recorded.
     * A rejected creation requires a new session and confirmation. On error consult the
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
        // A read-only parent lookup cannot have created a draft. Reserve only after it succeeds.
        JsonNode parent = plan.previous == null ? null : versionParent(plan);
        Recheck reserve = () -> {
            // Routing and the optional parent lookup can outlive the preview. Check before reserving either POST.
            plan.unchangedPdf();
            if (!reserveEdition(plan)) {
                throw new IOException("本版已有发布操作，请核对原草稿或公开记录。");
            }
            checkpoint.accept(receipt(plan, Stage.CREATING, 0));
            // Persisting each checkpoint may block while the author edits or replaces the local file.
            plan.unchangedPdf();
        };
        ObjectNode payload = JSON.createObjectNode();
        payload.set("metadata", plan.metadata);
        byte[] body = JSON.writeValueAsBytes(payload);
        JsonNode draft;
        if (plan.previous == null) {
            try {
                draft = api.json("POST", DEPOSITS, body, 201, reserve);
            } catch (ZenodoApi.CreationRejected denied) {
                // Keep this session spent. A new session still needs a fresh, explicit confirmation.
                checkpoint.accept(receipt(plan, Stage.CREATE_REJECTED, 0));
                throw denied;
            }
        } else {
            draft = newVersion(plan, parent, checkpoint, body, reserve);
        }
        long id = identifier(draft.path("id"));
        if (id <= 0) {
            throw new IOException("未收到有效草稿编号，请到 Zenodo 检查已有草稿。");
        }
        // A conflicting response must not bind the journal to someone else's deposit, even for identical PDFs.
        checkSiteLinks(draft);
        rememberDeposit(plan, id);
        if (plan.previous == null) checkpoint.accept(receipt(plan, Stage.DRAFT, id));
        checkDraft(draft, plan, id, plan.previous == null ? 0 : 1);
        String file = api.filePath(draft);
        byte[] pdf = plan.unchangedPdf();
        // Even a newly created, empty draft may have been edited while saving its ID or routing the PUT.
        api.upload(file, pdf, () -> {
            checkUnchangedDraft(plan, id, draft);
            plan.unchangedPdf();
        });
        checkpoint.accept(receipt(plan, Stage.UPLOADED, id));
        String path = DEPOSITS + "/" + id;
        api.publish(path, () -> {
            // Check both the bytes and the attachment list after resolving the publish route.
            // Until both reads succeed there is no ambiguous publication to journal.
            if (!Arrays.equals(pdf, api.download(file, plan.size, plan::unchangedPdf))) {
                throw new IOException("远端 PDF 与预览文件不符。");
            }
            var uploaded = readDraft(plan, id, draft, 1);
            checkFile(uploaded, plan);
            plan.unchangedPdf();
            checkpoint.accept(receipt(plan, Stage.PUBLISHING, id));
            // Saving the reservation can block. Re-read the approved snapshot before the POST.
            // The service can still change between this GET and the write.
            checkUnchangedDraft(plan, id, uploaded);
            plan.unchangedPdf();
        });
        Receipt pending = receipt(plan, Stage.PENDING, id);
        checkpoint.accept(pending);
        Receipt result = verifyPublic(plan, id);
        if (result.stage == Stage.VERIFIED) {
            checkpoint.accept(result);
        }
        return result;
    }

    private JsonNode readDraft(Plan plan, long id, JsonNode expected, int files) throws IOException {
        var current = api.json("GET", DEPOSITS + "/" + id, null, 200, plan::unchangedPdf);
        checkDraftIdentity(current, plan, id, files);
        if (!api.filePath(expected).equals(api.filePath(current))
                || !expected.path("owner").equals(current.path("owner"))
                || (expected.hasNonNull("conceptrecid")
                    && identifier(expected.path("conceptrecid")) != identifier(current.path("conceptrecid")))
                || !expected.path("metadata").equals(current.path("metadata"))) {
            throw new IOException("草稿归属、系列、文件地址或元数据已更改。请在原站点核对。");
        }
        return current;
    }

    private void checkUnchangedDraft(Plan plan, long id, JsonNode draft) throws IOException {
        var files = draft.path("files");
        if (!files.equals(readDraft(plan, id, draft, files.size()).path("files"))) {
            throw new IOException("草稿附件已变化，请在原站点核对。");
        }
    }

    private JsonNode versionParent(Plan plan) throws IOException {
        var prior = plan.previous;
        String path = DEPOSITS + "/" + prior.depositId();
        var parent = api.json("GET", path, null, 200, plan::unchangedPdf);
        String concept = checkIdentifiers(parent, prior.depositId());
        long owner = identifier(parent.path("owner"));
        long series = identifier(parent.path("conceptrecid"));
        var links = parent.path("links");
        if (owner <= 0 || series <= 0 || !parent.path("submitted").isBoolean() || !parent.path("submitted").asBoolean()
                || !matchesState(parent, "done")
                || !prior.doi().equals(optionalDoi(parent, "doi"))
                || !prior.conceptDoi().isEmpty() && !(site.doiPrefix + series).equals(prior.conceptDoi())
                || !concept.isEmpty() && !concept.equals(site.doiPrefix + series)
                || links.hasNonNull("latest") && !Set.of(site.origin + path,
                        site.origin + "/api/records/" + prior.depositId(), site.origin + "/records/" + prior.depositId())
                        .contains(links.path("latest").asText(""))
                || links.hasNonNull("latest_draft")) {
            throw new IOException("请在原站点核对上一版、系列编号与已有草稿。");
        }
        inheritedSize(plan, parent);
        api.filePath(parent);
        return parent;
    }

    private static int inheritedSize(Plan plan, JsonNode record) throws IOException {
        JsonNode file = mainFile(record);
        int size = file.path("filesize").asInt(file.path("size").asInt());
        // Older callers may have only a receipt. Bound their declared download by available memory.
        if (size <= 0 || !matchesFileField(file, "filesize", "size", Integer.toString(size))
                || (plan.previousSize == 0 ? size > PaperPdf.bookByteBudget() : size != plan.previousSize)) {
            throw new IOException("无法核对上一版 PDF 的字节数，请检查原记录和本机归档。");
        }
        return size;
    }

    // The action returns the original record. Follow only a same-site, numeric latest_draft.
    // Never delete inherited files. Only a byte-identical inherited main.pdf may be replaced.
    private JsonNode newVersion(Plan plan, JsonNode parent, Consumer<Receipt> checkpoint, byte[] body, Recheck reserve)
            throws IOException {
        var prior = plan.previous;
        String path = DEPOSITS + "/" + prior.depositId();
        long owner = identifier(parent.path("owner"));
        long series = identifier(parent.path("conceptrecid"));
        var result = api.json("POST", path + "/actions/newversion", null, 201, reserve);
        checkIdentifiers(result, prior.depositId());
        String target = result.at("/links/latest_draft").asText("");
        String prefix = site.origin + DEPOSITS + "/";
        if (!target.startsWith(prefix) || !matchesState(result, "done")
                || identifier(result.path("owner")) != owner || identifier(result.path("conceptrecid")) != series) {
            throw new IOException("Zenodo 原版状态、新版草稿地址、系列或归属异常。");
        }
        long id = identifier(target.substring(prefix.length()));
        if (id <= 0 || id == prior.depositId() || id == series) throw new IOException("新版草稿编号无效。");
        rememberDeposit(plan, id);
        checkpoint.accept(receipt(plan, Stage.DRAFT, id));
        String next = DEPOSITS + "/" + id;
        var draft = api.json("GET", next, null, 200, plan::unchangedPdf);
        checkDraftIdentity(draft, plan, id, 1);
        int size = inheritedSize(plan, draft);
        if (size != inheritedSize(plan, parent) || identifier(draft.path("owner")) != owner
                || identifier(draft.path("conceptrecid")) != series) {
            throw new IOException("新版草稿归属或附件与上次公开记录不符，未覆盖任何附件。");
        }
        // New versions can receive a new publication date. Do not overwrite unrelated edits.
        for (String field : List.of("title", "description", "creators", "keywords", "license", "access_right",
                "contributors", "grants", "references", "notes", "communities", "subjects")) {
            if (!parent.at("/metadata/" + field).equals(draft.at("/metadata/" + field))) {
                throw new IOException("新版草稿的继承元数据已变化，未覆盖远端编辑。");
            }
        }
        String file = api.filePath(draft);
        if (file.equals(api.filePath(parent))) throw new IOException("新版草稿仍指向旧版文件，未覆盖任何附件。");
        byte[] inherited = api.download(file, size, plan::unchangedPdf);
        if (inherited.length != size || !prior.sha256().equals(digest("SHA-256", inherited))) {
            throw new IOException("继承文件与上次公开记录不符，请核对草稿。");
        }
        String md5 = digest("MD5", inherited);
        checkFile(parent, inherited.length, md5);
        checkFile(draft, inherited.length, md5);
        var updated = api.json("PUT", next, body, 200, () -> {
            checkUnchangedDraft(plan, id, draft);
            plan.unchangedPdf();
        });
        if (identifier(updated.path("id")) != id || identifier(updated.path("owner")) != owner
                || identifier(updated.path("conceptrecid")) != series || !draft.path("files").equals(updated.path("files"))
                || !file.equals(api.filePath(updated))) throw new IOException("新版草稿在上传前已被更改。");
        return updated;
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
        String concept = checkEditionIdentifiers(plan, record, depositId);
        // A pre-reserved DOI can already be visible on a draft. Only an actual publication
        // can promote the journal. Some anonymous record projections omit submitted entirely.
        boolean done = matchesState(record, "done");
        if (record.has("submitted") && !record.path("submitted").isBoolean()
                || !done && !matchesState(record, "inprogress")) {
            throw new IOException("Zenodo 公开状态无法确认。");
        }
        if (!done || doi.isBlank() || record.has("submitted") && !record.path("submitted").booleanValue()) {
            return receipt(plan, Stage.PENDING, depositId);
        }
        if (plan.previous != null && !plan.previous.conceptDoi().isEmpty() && !plan.previous.conceptDoi().equals(concept))
            throw new IOException("新版本与原系列 DOI 不一致。");
        if (record.has("title") && !plan.metadata.path("title").equals(record.get("title"))) {
            throw new IOException("Zenodo 公开记录的英文题名与预览不符。");
        }
        DepositMetadata.checkPublic(record.path("metadata"), plan.metadata);
        checkFile(record, plan);
        byte[] published = api.download(path + "/files/main.pdf/content", plan.size);
        if (!plan.sha256.equals(digest("SHA-256", published))) {
            throw new IOException("公开 PDF 与本次发布版本不一致。");
        }
        // A successful remote read cannot verify an edition replaced locally during that read.
        plan.unchangedPdf();
        return new Receipt(site, plan.edition.paperId, plan.edition.version, plan.sha256,
                Stage.VERIFIED, depositId, doi, concept);
    }

    private synchronized boolean reserveEdition(Plan plan) {
        return started.putIfAbsent(plan.edition, 0L) == null;
    }

    /**
     * Restore a known deposit binding locally, including when a journal already has a verified receipt.
     * @param plan current preview matched to the journal's site, paper, version and PDF
     * @param depositId original deposit ID, never the series DOI
     * @throws IOException if the preview belongs to another session or the ID conflicts
     */
    public synchronized void rememberDeposit(Plan plan, long depositId) throws IOException {
        checkSession(plan);
        checkDepositId(plan, depositId);
        long known = started.getOrDefault(plan.edition, 0L);
        if (known != 0 && known != depositId) {
            throw new IOException("本版已关联其他 Zenodo 编号，请在原站点核对，勿重复提交。");
        }
        var binding = new DepositBinding(plan.edition, plan.sha256);
        var previous = deposits.putIfAbsent(depositId, binding);
        if (previous != null && !previous.equals(binding)) {
            throw new IOException("此 Zenodo 编号已关联其他论文、版本或 PDF，请在原站点核对，勿重复提交。");
        }
        started.put(plan.edition, depositId);
    }

    private void checkDepositId(Plan plan, long id) throws IOException {
        if (id <= 0) throw new IOException("需要已知的 Zenodo 记录编号。");
        if (plan.previous != null && (id == plan.previous.depositId()
                || plan.previous.conceptDoi().equals(site.doiPrefix + id))) {
            throw new IOException("新版记录不能使用上一版或系列编号。");
        }
    }

    private String checkEditionIdentifiers(Plan plan, JsonNode record, long id) throws IOException {
        String concept = checkIdentifiers(record, id);
        // Older receipts can omit the series DOI. The old version itself is still never the series.
        if (plan.previous != null && (plan.previous.doi().equals(concept)
                || plan.previous.depositId() == identifier(record.path("conceptrecid")))) {
            throw new IOException("新版的系列编号不能使用上一版的记录编号。");
        }
        return concept;
    }

    // Numeric IDs can occur on both sites. Older projections can omit links, but an explicit
    // foreign origin cannot identify a local draft, even before the first attachment exists.
    private void checkSiteLinks(JsonNode record) throws IOException {
        var links = record.path("links");
        for (String field : List.of("self", "bucket")) {
            if (links.hasNonNull(field) && !links.path(field).asText("").startsWith(site.origin + "/")) {
                throw new IOException("Zenodo 记录或附件地址与当前站点不符，请在原站点核对。");
            }
        }
    }

    // A new version has its own deposit ID and DOI. The series DOI may be shared
    // with its predecessors, but neither it nor a production DOI identifies a sandbox version.
    private String checkIdentifiers(JsonNode record, long id) throws IOException {
        checkSiteLinks(record);
        String expected = site.doiPrefix + id;
        String concept = optionalDoi(record, "conceptdoi");
        var reserved = record.at("/metadata/prereserve_doi");
        if (!reserved.isMissingNode() && !reserved.isNull() && !reserved.isBoolean()
                && (!reserved.isObject() || identifier(reserved.path("recid")) != id
                || !expected.equals(optionalDoi(reserved, "doi")))) {
            throw new IOException("Zenodo 预留 DOI 与本版编号不匹配。");
        }
        if (identifier(record.path("id")) != id || !optionalMatches(record, expected)
                || !optionalMatches(record.path("metadata"), expected)) {
            throw new IOException("Zenodo 记录编号或版本 DOI 不匹配。");
        }
        if (!validSeries(site, id, concept)) {
            throw new IOException("Zenodo 系列 DOI 与站点或版本不符。");
        }
        if (record.hasNonNull("conceptrecid")) {
            long series = identifier(record.path("conceptrecid"));
            if (series <= 0 || series == id || !concept.isEmpty() && !concept.equals(site.doiPrefix + series)) {
                throw new IOException("Zenodo 系列编号与记录或系列 DOI 不一致。");
            }
        }
        return concept;
    }

    private static boolean validSeries(Site site, long depositId, String concept) {
        if (concept == null) return false;
        if (concept.isEmpty()) return true;
        if (!concept.startsWith(site.doiPrefix)) return false;
        long series = identifier(concept.substring(site.doiPrefix.length()));
        return series > 0 && series != depositId;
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
        return identifier(value.textValue());
    }

    private static long identifier(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) return 0;
        try {
            return Long.parseLong(value);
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

    // A published deposit may be open for edits even when submitted is still true.
    // Some projections omit state. An explicit error, null or unknown state cannot establish a match.
    private static boolean matchesState(JsonNode record, String expected) {
        return !record.has("state") || expected.equals(record.path("state").textValue());
    }

    private void checkDraft(JsonNode draft, Plan plan, long id, int files) throws IOException {
        checkDraftIdentity(draft, plan, id, files);
        DepositMetadata.check(draft.path("metadata"), plan.metadata);
    }

    private void checkDraftIdentity(JsonNode draft, Plan plan, long id, int files) throws IOException {
        checkDepositId(plan, id);
        checkEditionIdentifiers(plan, draft, id);
        if (draft.has("title") && !draft.path("title").equals(draft.at("/metadata/title"))) {
            throw new IOException("Zenodo 草稿的英文题名与元数据不符。");
        }
        if (plan.previous != null && !plan.previous.conceptDoi().isEmpty()
                && !plan.previous.conceptDoi().equals(site.doiPrefix + identifier(draft.path("conceptrecid")))) {
            throw new IOException("新版草稿的系列编号已变化。");
        }
        if (identifier(draft.path("owner")) <= 0 || !matchesState(draft, "inprogress")
                || !draft.path("submitted").isBoolean() || draft.path("submitted").asBoolean()
                || !draft.path("files").isArray() || draft.path("files").size() != files) {
            throw new IOException("草稿编号、归属、状态或附件数量不符。");
        }
    }

    private static void checkFile(JsonNode record, Plan plan) throws IOException {
        checkFile(record, plan.size, plan.md5);
    }

    private static JsonNode mainFile(JsonNode record) throws IOException {
        JsonNode files = record.path("files");
        if (!files.isArray() || files.size() != 1) throw new IOException("Zenodo 附件数量与预览不符。");
        JsonNode file = files.path(0);
        if (!matchesFileField(file, "filename", "key", "main.pdf"))
            throw new IOException("Zenodo 附件名与预览不符。");
        return file;
    }

    private static void checkFile(JsonNode record, int size, String md5) throws IOException {
        JsonNode file = mainFile(record);
        if (!matchesFileField(file, "filesize", "size", Integer.toString(size)))
            throw new IOException("Zenodo 附件字节数与预览不符。");
        String checksum = file.path("checksum").asText("").replaceFirst("^md5:", "");
        if (!md5.equalsIgnoreCase(checksum)) throw new IOException("Zenodo 附件校验值与预览不符。");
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
