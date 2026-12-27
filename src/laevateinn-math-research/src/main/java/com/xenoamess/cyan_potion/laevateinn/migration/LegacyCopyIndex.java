package com.xenoamess.cyan_potion.laevateinn.migration;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Candidate;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Issue;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Item;
import com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Kind;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Only original relative labels are stored. A source label never becomes a destination path. */
record LegacyCopyIndex(int format, String use, String directory, String paperId, String title, String stage,
                       String leanVersion, List<Entry> entries) {
    static final String FILE = "history.json";
    static final int MAX_INDEX = 8 << 20;
    private static final String HISTORY = "只读历史材料，未重放、未核验，不构成可执行项目、声明或研究回执。";
    private static final String INVALID = "所选旧稿、依赖或版本信息无法核对，请重新预检。";
    private static final Set<Issue> REVIEWED = Set.of(Issue.UNREGISTERED, Issue.DUPLICATE_TITLE,
            Issue.PRIVATE_OMITTED, Issue.UNRECOGNIZED_OMITTED, Issue.MISSING_LEAN_LOCK, Issue.UNPINNED_LEAN,
            Issue.PDF_ONLY, Issue.NO_MAIN);
    private static final Pattern PRIVATE = Pattern.compile(
            "(?iu)(?:^|[._ -])(?:private|identity|profile|settings|config|hooks|orcid|authors?|credentials?|secrets?|"
                    + "tokens?|keys?|passwords?|auth|oauth|accounts?|session|cookies?|api[-_]?key|"
                    + "journal|submissions?|receipts?|letters?|signed|address|email|contacts?|personal|署名|身份|个人|私密|凭据)"
                    + "(?:[._ -]|$)");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT).build();

    record Entry(String file, Item original) {}

    LegacyCopyIndex {
        entries = List.copyOf(entries);
    }

    static LegacyCopyIndex from(Candidate candidate) throws IOException {
        if (!candidate.present() || !REVIEWED.containsAll(candidate.issues())) throw new IOException(INVALID);
        var items = candidate.items().stream().sorted(Comparator.comparing(Item::path)).toList();
        var rows = new java.util.ArrayList<Entry>();
        for (var item : items) rows.add(new Entry(storageName(rows.size()), item));
        var index = new LegacyCopyIndex(1, HISTORY, candidate.directory(), candidate.paperId(),
                LegacyCopy.title(candidate), candidate.stage(), candidate.leanVersion(), rows);
        index.validate();
        return index;
    }

    private static String storageName(int index) {
        return String.format(Locale.ROOT, "item-%05d.bin", index + 1);
    }

    static LegacyCopyIndex parse(byte[] bytes) throws IOException {
        var index = JSON.readValue(bytes, LegacyCopyIndex.class);
        index.validate();
        if (!MessageDigest.isEqual(index.bytes(), bytes)) throw new IOException(INVALID);
        return index;
    }

    private static void name(String value) throws IOException {
        if (!LegacyRegistry.safe(value) || ProfileRecords.named(Path.of(value)) || PRIVATE.matcher(value).find()) {
            throw new IOException(INVALID);
        }
    }

    private void validate() throws IOException {
        var limits = LegacyPreview.DEFAULT;
        name(directory);
        if (!paperId.isEmpty() && !LegacyRegistry.safe(paperId)) throw new IOException(INVALID);
        if (format != 1 || !HISTORY.equals(use) || title.isBlank() || title.length() > 512 || stage.length() > 128
                || leanVersion.length() > 128 || entries.isEmpty() || entries.size() > limits.entries()
                || (title + stage + leanVersion).codePoints().anyMatch(Character::isISOControl)) throw new IOException(INVALID);
        OutboundMaterial.check(String.join("\n", directory, paperId, title, stage, leanVersion), true);
        var seen = new HashSet<String>();
        long total = 0;
        int main = 0, sources = 0, pdf = 0;
        String previous = "";
        for (int i = 0; i < entries.size(); i++) {
            Entry row = entries.get(i);
            var item = row.original;
            String relative = item.path();
            var parts = relative.split("/", -1);
            if (!row.file.equals(storageName(i)) || parts.length > limits.depth()
                    || relative.compareTo(previous) <= 0 || !seen.add(Normalizer.normalize(relative,
                    Normalizer.Form.NFC).toLowerCase(Locale.ROOT))) throw new IOException(INVALID);
            for (var part : parts) name(part);
            previous = relative;
            if (!item.sha256().matches("[a-f0-9]{64}") || item.bytes() < 0 || item.bytes() > limits.fileBytes()
                    || relative.toLowerCase(Locale.ROOT).endsWith(".pdf") && item.bytes() > (32 << 20)
                    || (total += item.bytes()) > limits.totalBytes()) throw new IOException(INVALID);
            if (item.kind() == Kind.MAIN) {
                if (item.bytes() < 1 || item.bytes() > (4 << 20)) throw new IOException(INVALID);
                main++;
            } else if (item.kind() == Kind.PDF) {
                if (item.bytes() < 1) throw new IOException(INVALID);
                pdf++;
            } else if (item.kind() == Kind.SOURCE) sources++;
        }
        if (main > 1 || pdf > 1 || main == 0 && (pdf != 1 || sources != 0)) throw new IOException(INVALID);
    }

    byte[] bytes() throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(this);
        if (bytes.length > MAX_INDEX) throw new IOException(INVALID);
        return bytes;
    }

    static String sha(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    @Override public String toString() { return "Legacy history[" + entries.size() + "]"; }
}
