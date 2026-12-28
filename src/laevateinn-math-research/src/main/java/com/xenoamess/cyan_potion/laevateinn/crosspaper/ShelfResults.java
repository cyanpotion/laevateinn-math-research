package com.xenoamess.cyan_potion.laevateinn.crosspaper;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.knowledge.KnowledgeIndex;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Ephemeral, numbered links into a single authorized search. No query or source text is retained. */
public final class ShelfResults {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MAX_CHARACTERS = 24_000;
    private final Notebook book;
    private final String report;
    private final List<Hit> hits;
    private final boolean multiplePapers;

    @FunctionalInterface
    interface Source { String read(Notebook book) throws IOException; }
    private record Link(String label, Hit target) {}

    // Assemble one node per exact claim before publishing the search, even in cyclic proofs.
    static final class Hit {
        private final int slot;
        private final String label;
        private final Source source;
        private final List<Link> links = new ArrayList<>();

        Hit(int slot, String label, Source source) {
            this.slot = slot;
            this.label = label;
            this.source = source;
        }

        String label() { return label; }

        void link(String label, Hit target) { links.add(new Link(label, target)); }
    }

    ShelfResults(Notebook book, String report, List<Hit> hits) {
        this.book = book;
        this.report = report;
        this.hits = List.copyOf(hits);
        multiplePapers = this.hits.stream().mapToInt(hit -> hit.slot).distinct().limit(2).count() == 2;
    }

    public String report() { return report; }

    public List<String> labels() { return hits.stream().map(Hit::label).toList(); }

    /** Selection indices belong to this notebook instance, even if the next shelf looks identical. */
    public boolean belongsTo(Notebook active) { return book == active; }

    /** Distinct visible paper slots, regardless of duplicate titles and repeated editions. */
    public boolean multiplePapers() { return multiplePapers; }

    /** Original hit indices on other papers, valid only for this search. */
    public List<Integer> otherPapers(int index) {
        int slot = hits.get(index).slot;
        return IntStream.range(0, hits.size()).filter(i -> hits.get(i).slot != slot).boxed().toList();
    }

    /** A row is selected by its original index, never by a possibly shortened title or masked claim ID. */
    public String read(int index) throws IOException {
        return position(index).read();
    }

    /** A bookmark retains only the search-local locator, never a copy of the displayed manuscript. */
    public Position position(int index) throws IOException {
        SearchDesk.checkCancelled();
        if (index < 0 || index >= hits.size()) throw new IOException();
        return new Position(hits.get(index));
    }

    /** Only links in the original, explicitly approved search can be followed. */
    public final class Position {
        private final Hit hit;

        private Position(Hit hit) { this.hit = hit; }

        /** Check whether the desktop can offer navigation without building its menu on every frame. */
        public boolean hasDependencies() { return !hit.links.isEmpty(); }

        /** Ordered menu labels. Forward and reverse proof edges have distinct prefixes. */
        public List<String> dependencies() { return hit.links.stream().map(Link::label).toList(); }

        /** Recheck the current row before following a menu item. The destination is verified on read. */
        public Position follow(int index) throws IOException {
            SearchDesk.checkCancelled();
            if (index < 0 || index >= hit.links.size()) throw new IOException();
            // The use is stored on the consumer. Recheck the departure row as well as the destination.
            hit.source.read(book);
            SearchDesk.checkCancelled();
            return new Position(hit.links.get(index).target());
        }

        /** Reopen the pinned record, including when returning from another card. */
        public String read() throws IOException {
            SearchDesk.checkCancelled();
            String content = hit.source.read(book);
            SearchDesk.checkCancelled();
            return hit.label() + "\n\n" + content;
        }
    }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static Source text(Paper paper, int edition, String stamp, int page, int first, int last) {
        return book -> {
            var store = book.store();
            if (!store.open(paper.id()).equals(paper)) throw new IOException();
            String source = store.readVersion(paper.id(), edition, 2 * 1024 * 1024);
            if (page == 0) {
                if (!stamp.equals(digest(source.getBytes(UTF_8)))) throw new IOException();
            } else {
                if (!source.startsWith("% Read-only PDF import.")) throw new IOException();
                byte[] pdf = store.readPdf(paper.id(), edition, 8 * 1024 * 1024);
                if (!stamp.equals(digest(pdf))) throw new IOException();
                source = TextSearch.readPage(pdf, page);
            }
            var rows = source.lines().skip(first - 1L).limit(last - first + 1L).iterator();
            var out = new StringBuilder(page == 0 ? "存档源码" : "导入 PDF 的文字层");
            for (int line = first; line <= last; line++) {
                SearchDesk.checkCancelled();
                if (!rows.hasNext()) throw new IOException();
                out.append('\n').append(line).append("　").append(rows.next());
                // Only stop early once even an all-supplementary excerpt must be truncated.
                if (out.length() > 2 * MAX_CHARACTERS) break;
            }
            return bounded(out.toString());
        };
    }

    static Source claim(Paper paper, KnowledgeIndex.Entry entry, String rules) throws IOException {
        // The proof pin alone omits the original locator and aliases. Bind the whole registered row.
        var key = entry.pin().key();
        String stamp = digest(JSON.writeValueAsBytes(entry));
        return book -> {
            if (!book.store().open(key.paperId()).equals(paper)) throw new IOException();
            var index = KnowledgeIndex.rebuild(book.store(), book.rules(), Set.of(key.paperId()));
            var row = index.find(key).orElseThrow(IOException::new);
            if (!rules.equals(index.rulesDigest()) || !stamp.equals(digest(JSON.writeValueAsBytes(row)))) {
                throw new IOException();
            }
            var claim = row.claim();
            return bounded("登记的结论原句\n" + claim.statement()
                    + "\n\n适用前提\n" + (claim.premises().isEmpty() ? "未登记" : String.join("\n", claim.premises()))
                    + "\n\n证明方法\n" + (claim.method().isBlank() ? "未登记" : claim.method())
                    + "\n\n原稿定位\n" + String.join("\n", claim.locations()));
        };
    }

    private static String bounded(String text) {
        if (text.codePointCount(0, text.length()) <= MAX_CHARACTERS) return text;
        return text.substring(0, text.offsetByCodePoints(0, MAX_CHARACTERS)) + "\n…内容较长，请打开存档核对全文。";
    }
}
