package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Derive a frozen inventory solely from a reviewed edition and the local Challenge. */
final class ProofStageInventory {
    static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES).build();
    static final String CLAIMS = "research/claims.json";
    private ProofStageInventory() {}

    private static List<String> premises(String text) {
        return text.equals("无") ? List.of() : List.of(text.split("；", -1));
    }

    // Keep the exact premise text and order used to pin claims in existing manuscripts.
    static boolean invalidPremises(String text) {
        if (text.indexOf('；') < 0) return text.isBlank();
        var seen = new HashSet<String>();
        for (String part : premises(text)) {
            if (part.isBlank() || !seen.add(part)) return true;
        }
        return false;
    }

    static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static String key(Context c) {
        return key(c.id(), c.revision());
    }

    static String key(String id, String revision) {
        return hash((id + "\n" + revision).getBytes(UTF_8));
    }

    static Formalization.Inventory read(Context c, ClaimDesk.Review review, String session, boolean register)
            throws IOException {
        var store = c.notebook().store();
        var bytes = store.readEvidence(c.id(), "lean/Challenge.lean")
                .orElseThrow(IOException::new);
        if (!review.challengeSha256().equals(hash(bytes))) throw new IOException();
        var headers = LocalProofVerifier.challengeHeaders(bytes);
        var claimsByTarget = new HashMap<String, Formalization.Claim>();
        var ids = new HashSet<String>();
        for (var row : review.rows()) {
            String head = headers.get(row.target());
            if (head == null || !ids.add(row.id()) || claimsByTarget.containsKey(row.target())
                    || row.statement().isBlank() || row.evidence().isBlank() || row.premises().isBlank())
                throw new IOException();
            claimsByTarget.put(row.target(), new Formalization.Claim(row.id(), row.target(), head, true));
        }
        if (headers.isEmpty() || headers.size() != claimsByTarget.size()) throw new IOException();
        // Keep the player's order in the register. The native audit must follow the declarations
        // in Challenge and Solution, including when the player reorganizes the same approved rows.
        var claims = headers.keySet().stream().map(claimsByTarget::get).toList();
        String source = hash(store.readVersion(c.id(), c.edition()).getBytes(UTF_8));
        var manifest = manifest(c.id(), c.edition(), source, review);
        String registration = registration(c, manifest, review, register);
        return new Formalization.Inventory(c.revision(), session, registration, Map.of("main.tex", source),
                true, List.of(), claims);
    }

    private static KnowledgeIndex.Manuscript manifest(String id, int edition, String source, ClaimDesk.Review review) {
        var rows = new ArrayList<KnowledgeIndex.Claim>();
        for (var row : review.rows()) {
            // Preserve only manuscript coordinates, never a private path typed in the proof-location field.
            rows.add(new KnowledgeIndex.Claim(row.id(), row.target(), "", row.statement(), premises(row.premises()),
                    KnowledgeIndex.Status.UNCHECKED, "", List.of(), row.lines().stream().map(n -> "L" + n).toList(),
                    new KnowledgeIndex.Evidence("lean/Challenge.lean",
                            ClaimDesk.automatic(review) ? "本版声明由模型提交" : "本版声明人工核对", review.challengeSha256()), List.of()));
        }
        return new KnowledgeIndex.Manuscript(id, edition, source, rows);
    }

    // The review digest omits dependency edges. Reconstruct the entire generated register,
    // including every pin and use site, before comparing it with a frozen inventory.
    static boolean generated(String id, int edition, String source, ClaimDesk.Review review,
                             Formalization.Inventory inventory) throws IOException {
        return inventory.manuscriptSha256().equals(Map.of("main.tex", source))
                && inventory.claimsSha256().equals(hash(JSON.writeValueAsBytes(
                        link(manifest(id, edition, source, review), review))));
    }

    // Build pins before resolving references. Players can list a corollary before its lemma.
    private static KnowledgeIndex.Manuscript link(KnowledgeIndex.Manuscript base, ClaimDesk.Review approval)
            throws IOException {
        if (approval.rows().stream().allMatch(row -> row.dependencies().isEmpty())) return base;
        var pins = new HashMap<String, KnowledgeIndex.Pin>();
        for (var claim : base.claims()) pins.put(claim.id(), claim.pin(base.paperId(), base.edition()));
        var rows = new ArrayList<>(base.claims());
        for (int i = 0; i < rows.size(); i++) {
            var dependencies = approval.rows().get(i).dependencies();
            if (dependencies.isEmpty()) continue;
            var row = rows.get(i);
            var uses = new ArrayList<KnowledgeIndex.Use>();
            for (var id : dependencies) {
                var pin = pins.get(id);
                if (pin == null) throw new IOException("核定的依赖编号不在本版清单中。");
                // A player-declared dependency does not certify the source or discharge its premises.
                uses.add(new KnowledgeIndex.Use(pin, KnowledgeIndex.Purpose.RESULT,
                        String.join(",", row.locations()), Map.of(), ""));
            }
            rows.set(i, new KnowledgeIndex.Claim(row.id(), row.target(), row.field(), row.statement(), row.premises(),
                    row.status(), row.method(), row.aliases(), row.locations(), row.evidence(), uses));
        }
        return new KnowledgeIndex.Manuscript(base.paperId(), base.edition(), base.sourceSha256(), rows);
    }

    private static String registration(Context c, KnowledgeIndex.Manuscript base, ClaimDesk.Review approval,
                                       boolean register) throws IOException {
        var reviewed = link(base, approval);
        var store = c.notebook().store();
        var prior = store.readEvidence(c.id(), CLAIMS);
        var profile = c.profile().toAbsolutePath().normalize();
        var marker = hash(c.id().getBytes(UTF_8)) + ".sha";
        if (prior.isPresent()) {
            if (!currentApproval(c, approval)) throw new IOException();
            byte[] original = prior.get();
            var existing = JSON.readValue(original, KnowledgeIndex.Manuscript.class);
            if (existing == null) throw new IOException();
            if (reviewed.equals(existing)) return hash(original);
            // Never replace an independent registration, including one with added claims or dependency pins.
            var owned = ProfileFiles.read(profile, "proof-registrations", marker, 64);
            if (owned.isEmpty() || !Arrays.equals(owned.get(), hash(original).getBytes(UTF_8))) {
                if (sameClaims(reviewed, existing)) return hash(original);
                throw new IOException();
            }
            // Older automatic registrations had no links. Replay their exact inventory hash without
            // rewriting the archived file. A fresh proof check registers the explicit links.
            if (!register && base.equals(existing)) return hash(original);
        }
        if (!register) throw new IOException();
        byte[] data = JSON.writeValueAsBytes(reviewed);
        // Another edition may have the same rows and Challenge. Check the exact approval under the paper lock.
        store.saveEvidenceIf(c.id(), CLAIMS, prior, data, () -> {
            c.ensureCurrent();
            return currentApproval(c, approval);
        });
        if (!Arrays.equals(data, store.readEvidence(c.id(), CLAIMS).orElseThrow(IOException::new)))
            throw new IOException();
        c.ensureCurrent();
        ProfileFiles.write(profile, "proof-registrations", marker, hash(data).getBytes(UTF_8));
        return hash(data);
    }

    private static boolean currentApproval(Context c, ClaimDesk.Review approval) throws IOException {
        return ProofStage.review(c).filter(approval::equals).isPresent();
    }

    private static boolean sameClaims(KnowledgeIndex.Manuscript expected, KnowledgeIndex.Manuscript actual) {
        if (!expected.paperId().equals(actual.paperId()) || expected.edition() != actual.edition()
                || !expected.sourceSha256().equals(actual.sourceSha256())) return false;
        var rows = new HashMap<String, KnowledgeIndex.Claim>();
        for (var row : actual.claims()) if (rows.put(row.id(), row) != null) return false;
        for (var row : expected.claims()) {
            var other = rows.remove(row.id());
            if (other == null || !row.statement().equals(other.statement()) || !row.target().equals(other.target())
                    || !row.premises().equals(other.premises())) return false;
        }
        return rows.isEmpty();
    }
}
