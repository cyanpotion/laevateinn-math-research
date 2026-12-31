package com.xenoamess.cyan_potion.laevateinn.preprints;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ProjectZip;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material.PDF;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Private working preview, deliberately separate from a Zenodo publication or a remote draft. */
public final class LocalPreprint {
    private final Notebook book;
    private final String id;
    private final int edition;
    private final Path profile;
    private final Map<String, String> hashes;
    private final String review;

    private LocalPreprint(Notebook book, String id, int edition, Path profile, Map<String, byte[]> files) {
        this.book = book;
        this.id = id;
        this.edition = edition;
        this.profile = profile;
        this.hashes = new LinkedHashMap<>();
        files.forEach((name, bytes) -> hashes.put(name, hash(bytes)));
        this.review = new String(files.get("review.txt"), UTF_8);
    }

    /** Always rebuild from this paper's newest saved edition, including plain-text note PDFs. */
    public static LocalPreprint preview(Notebook book, String id, int edition, Path profile) throws IOException {
        return new LocalPreprint(book, id, edition, profile, prepare(book, id, edition, profile));
    }

    private static Map<String, byte[]> prepare(Notebook book, String id, int edition, Path profile) throws IOException {
        var paper = book.store().open(id);
        if (edition < 1 || paper.versions().size() != edition) throw new IOException();
        var files = new LinkedHashMap<String, byte[]>();
        var snapshot = ReproductionBundle.preview(book.store(), id, edition, Set.of(PDF));
        byte[] pdf = snapshot.bytes(PDF);
        files.put("main.pdf", pdf);
        String description;
        try {
            var supplement = ResearchSupplement.build(book, id, edition);
            files.put("research.zip", supplement.zip());
            description = supplement.description();
        } catch (IOException unavailable) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            description = "未附 research.zip，请核对本版源码、证明文件和隐私检查。";
        }
        String review = PreprintDesk.localReview(book, id, edition, profile)
                + "\nmain.pdf  SHA-256  " + hash(pdf) + "\n" + snapshot.disclosure() + "\n"
                + description + "\n";
        files.put("review.txt", review.getBytes(UTF_8));
        if (!paper.versions().equals(book.store().open(id).versions())) throw new IOException();
        return files;
    }

    /** Native preview only. Contains the manuscript and any public fields the player has drafted. */
    public String review() { return review; }

    /** A changed manuscript, attachment, review or public field invalidates the preview. */
    public void export(Path target) throws IOException {
        if (target.startsWith(book.collection()) || target.startsWith(profile)) throw new IOException();
        var current = prepare(book, id, edition, profile);
        if (!hashes.keySet().equals(current.keySet())) throw new IOException();
        // ProjectZip compares each member to its preview digest before publishing the new local name.
        ProjectZip.write(target, hashes, (name, output) -> output.write(current.get(name)));
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
