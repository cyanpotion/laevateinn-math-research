package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.claims.ClaimDesk;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofPrelude;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Derive a frozen inventory solely from a reviewed edition and the local Challenge. */
final class ProofStageInventory {
    static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES).build();
    static final String CLAIMS = "research/claims.json";
    private static final int MAX = 2 * 1024 * 1024;
    private static final Pattern HEAD = Pattern.compile("(?:public )?(theorem ([a-zA-Z_][a-zA-Z_0-9'.]*+).*?)\\h*:=\\h*by sorry");
    private ProofStageInventory() {}

    static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static String key(Context c) {
        return hash((c.id() + "\n" + c.revision()).getBytes(UTF_8));
    }

    static Formalization.Inventory read(Context c, ClaimDesk.Review review, String session, boolean register)
            throws IOException {
        var store = c.notebook().store();
        var bytes = store.readEvidence(c.id(), "lean/Challenge.lean", 4 * 1024 * 1024).orElseThrow(IOException::new);
        if (bytes.length > 100 * 1024 || !review.challengeSha256().equals(hash(bytes))) throw new IOException();
        var headers = new LinkedHashMap<String, String>();
        byte[] body = ProofPrelude.body(bytes);
        for (String line : UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString().lines().toList()) {
            line = line.strip();
            if (line.isEmpty() || line.startsWith("--")) continue;
            if (headers.isEmpty() && List.of("module", "import Init", "import Std", "public section",
                    "public import Init", "public import Std").contains(line)) continue;
            var match = HEAD.matcher(line);
            if (!match.matches() || headers.put(match.group(2), hash(match.group(1).strip().getBytes(UTF_8))) != null)
                throw new IOException();
        }
        var claimsByTarget = new HashMap<String, Formalization.Claim>();
        var ids = new HashSet<String>();
        var rows = new ArrayList<KnowledgeIndex.Claim>();
        for (var row : review.rows()) {
            String head = headers.get(row.target());
            if (head == null || !ids.add(row.id()) || claimsByTarget.containsKey(row.target())
                    || row.statement().isBlank() || row.evidence().isBlank() || row.premises().isBlank())
                throw new IOException();
            claimsByTarget.put(row.target(), new Formalization.Claim(row.id(), row.target(), head, true));
            var premises = row.premises().equals("无") ? List.<String>of() : List.of(row.premises().split("；", -1));
            // Preserve only manuscript coordinates, never a private path typed in the proof-location field.
            rows.add(new KnowledgeIndex.Claim(row.id(), row.target(), "", row.statement(), premises,
                    KnowledgeIndex.Status.UNCHECKED, "", List.of(), row.lines().stream().map(n -> "L" + n).toList(),
                    new KnowledgeIndex.Evidence("lean/Challenge.lean", "本版声明人工核对", review.challengeSha256()), List.of()));
        }
        if (headers.isEmpty() || headers.size() != claimsByTarget.size()) throw new IOException();
        // Keep the player's order in the register. The native audit must follow the declarations
        // in Challenge and Solution, including when the player reorganizes the same approved rows.
        var claims = headers.keySet().stream().map(claimsByTarget::get).toList();
        String source = hash(store.readVersion(c.id(), c.edition()).getBytes(UTF_8));
        var manifest = new KnowledgeIndex.Manuscript(c.id(), c.edition(), source, rows);
        String registration = registration(c, manifest, review, register);
        return new Formalization.Inventory(c.revision(), session, registration, Map.of("main.tex", source),
                true, List.of(), claims);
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
        var prior = store.readEvidence(c.id(), CLAIMS, MAX);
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
        if (data.length > MAX) throw new IOException();
        // Another edition may have the same rows and Challenge. Check the exact approval under the paper lock.
        store.saveEvidenceIf(c.id(), CLAIMS, prior, data, () -> {
            c.ensureCurrent();
            return currentApproval(c, approval);
        });
        if (!Arrays.equals(data, store.readEvidence(c.id(), CLAIMS, MAX).orElseThrow(IOException::new)))
            throw new IOException();
        c.ensureCurrent();
        ProfileFiles.write(profile, "proof-registrations", marker, hash(data).getBytes(UTF_8));
        return hash(data);
    }

    private static boolean currentApproval(Context c, ClaimDesk.Review approval) throws IOException {
        return ClaimDesk.reviewed(c.notebook(), c.id(), c.edition(), c.profile()).filter(approval::equals).isPresent();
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
