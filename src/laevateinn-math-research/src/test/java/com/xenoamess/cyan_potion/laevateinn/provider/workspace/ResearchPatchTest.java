package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ResearchPatchTest {
    private static final String BEGIN = "*** Begin Patch\n";
    private static final String END = "*** End Patch";
    private static final String UPDATE = "*** Update File: lean/Proof.lean\n";

    private static String update(String body) {
        return BEGIN + UPDATE + body + "\n" + END;
    }

    @Test void addsOneUtf8FileAndNeverOverwritesAnExistingFile() throws Exception {
        String patch = BEGIN + "*** Add File: 证明/Example 1.lean\n+甲𝔸🙂\n+\n++one\n+" + END + "\n" + END + "\n";
        assertEquals("证明/Example 1.lean", ResearchPatch.path(patch));
        assertEquals("甲𝔸🙂\n\n+one\n" + END + "\n", ResearchPatch.apply(patch.replace("\n", "\r\n"), null));
        assertThrows(IOException.class, () -> ResearchPatch.apply(patch, ""));
        assertThrows(IOException.class, () -> ResearchPatch.apply(update("@@\n+one"), null));
        assertEquals("one\n", ResearchPatch.apply(update("@@\n+one"), ""));
    }

    @Test void updatesOrderedHunksWithoutChangingWhitespaceOrLineEndings() throws Exception {
        String patch = update("@@\n A\n-  α\n+  β\n+  γ\n \n@@ section\n-old\n+new\n tail");
        String source = "A\n  α\n\nold\nsection\nold\ntail";
        String expected = "A\n  β\n  γ\n\nold\nsection\nnew\ntail";
        assertEquals("lean/Proof.lean", ResearchPatch.path(patch));
        for (String eol : List.of("\n", "\r\n")) {
            for (String last : List.of("", eol)) {
                assertEquals(expected.replace("\n", eol) + last,
                        ResearchPatch.apply(patch, source.replace("\n", eol) + last));
            }
        }
    }

    @Test void insertsAtAnExplicitAnchorOrAtTheEndAndCanDisambiguateTheLastMatch() throws Exception {
        assertEquals("a\nmiddle\nb\n", ResearchPatch.apply(update("@@ a\n+middle"), "a\nb\n"));
        assertEquals("a\nb\n", ResearchPatch.apply(update("@@\n+b\n*** End of File"), "a\n"));
        assertEquals("a\nb\n", ResearchPatch.apply(update("@@\n-a\n+b\n*** End of File"), "a\na\n"));
        assertEquals("ba\nb\n", ResearchPatch.apply(update("@@\n-a\n+b"), "ba\na\n"));
        assertEquals("a\n", ResearchPatch.apply(update("@@\n-b"), "a\nb\n"));
        assertEquals("a\n", ResearchPatch.apply(update("@@\n-b"), "a\nb"));
        assertEquals("a\n", ResearchPatch.apply(update("@@\n a\n-b"), "a\nb"));
    }

    @Test void rejectsMissingAmbiguousOverlappingAndOutOfOrderContext() {
        for (String body : List.of("@@\n-a\n+b", "@@\n a\n-a\n+b", "@@ a\n+b",
                "@@\n+no context", "@@\n- a\n+b", "@@\n-x\n+b", "@@\n-a\n+b\n*** End of File",
                "@@ absent\n-tail\n+b", "@@\n-tail\n+x\n@@\n-x\n+y", "@@\n-tail\n+x\n@@\n-head\n+y",
                "@@\n head\n-a\n+x\n@@\n-head\n+y")) {
            assertThrows(IOException.class, () -> ResearchPatch.apply(update(body), "head\na\na\na\ntail\n"));
        }
        assertThrows(IOException.class, () -> ResearchPatch.apply(update("@@\n-a\n+x\n*** End of File"), "ba\n"));
        assertThrows(IOException.class, () -> ResearchPatch.apply(update("@@\n-a\n+b"), "a\r\nb\n"));
    }

    @Test void oneEnvelopeCanMixAddsUpdatesAndAppendsWithIndependentContext() throws Exception {
        String batch = BEGIN + "*** Add File: note\n+*** Update File: text\n"
                + UPDATE + "@@\n+tail\n*** End of File\n"
                + "*** Update File: second\n@@\n-a\n+b\n@@\n-z\n+w\n" + END;
        var files = ResearchPatch.parseAll(batch.replace("\n", "\r\n"));
        assertEquals(List.of("note", "lean/Proof.lean", "second"),
                files.stream().map(ResearchPatch.Patch::path).toList());
        assertEquals("*** Update File: text\n", files.getFirst().apply(null));
        assertEquals("head\r\ntail\r\n", files.get(1).apply("head\r\n"));
        assertEquals("b\nw", files.getLast().apply("a\nz"));
    }

    @Test void aliasesAndFileDirectoryConflictsAreRejectedInEitherOrder() {
        for (var names : List.of(List.of("a", "a"), List.of("lean/A.lean", "lean\\a.lean"),
                List.of("α/é", "α/e\u0301"), List.of("lean", "Lean/A.lean"))) {
            for (var pair : List.of(names, names.reversed())) {
                String patch = BEGIN + "*** Add File: " + pair.getFirst() + "\n+first\n"
                        + "*** Update File: " + pair.getLast() + "\n@@\n-a\n+b\n" + END;
                assertThrows(IOException.class, () -> ResearchPatch.parseAll(patch));
            }
        }
        for (String section : List.of("*** Delete File: note\n+text", "*** Move to: other", "*** Update File: bad",
                "*** Add File: ../other\n+a", "*** Add File: bad\n@@\n+x", "*** Begin Patch")) {
            assertThrows(IOException.class, () -> ResearchPatch.parseAll(update("@@\n-a\n+b\n" + section)));
        }
    }

    @Test void deleteAndMoveAreExplicitBatchOperationsAndMoveHunksApplyToTheSource() throws Exception {
        String patch = BEGIN + "*** Delete File: old\n"
                + "*** Update File: 原始图.pdf\n*** Move to: figures/main.pdf\n"
                + UPDATE + "*** Move to: src/Done.lean\n@@\n-sorry\n+trivial\n"
                + "*** Add File: src/note\n+*** Delete File: literal\n" + END;
        var files = ResearchPatch.parseAll(patch.replace("\n", "\r\n"));
        assertEquals(4, files.size());
        assertTrue(files.getFirst().delete());
        assertThrows(IOException.class, () -> files.getFirst().apply("old"));
        assertTrue(files.get(1).move());
        assertTrue(files.get(1).hunks().isEmpty());
        assertEquals("figures/main.pdf", files.get(1).destination());
        assertEquals("src/Done.lean", files.get(2).destination());
        assertTrue(files.get(2).move());
        assertFalse(files.get(2).hunks().isEmpty());
        assertEquals("intro\r\ntrivial", files.get(2).apply("intro\r\nsorry"));
        assertThrows(IOException.class, () -> files.get(2).apply("sorry\nsorry"));
        assertEquals("*** Delete File: literal\n", files.getLast().apply(null));
    }

    @Test void copyingRequiresAnExplicitDisjointDestinationAndNoImplicitEdits() throws Exception {
        String copy = BEGIN + "*** Copy Directory: previous/lean\n*** Copy to: ";
        var files = ResearchPatch.parseAll(copy + "notes\n*** Copy File: figure.pdf\n*** Copy to: fig/a.pdf\n" + END);
        assertEquals(ResearchPatch.Operation.COPY_DIRECTORY, files.getFirst().operation());
        assertEquals("notes", files.getFirst().destination());
        assertEquals(ResearchPatch.Operation.COPY_FILE, files.getLast().operation());
        assertFalse(files.getLast().move());
        for (String bad : List.of("previous", "previous/Lean/Sub", "../tmp", "x\n@@\n-a\n+b", "x\n*** Delete File: x/sub"))
            assertThrows(IOException.class, () -> ResearchPatch.parseAll(copy + bad + "\n" + END));
        assertThrows(IOException.class, () -> ResearchPatch.parseAll(BEGIN + "*** Copy File: a\n" + END));
    }

    @Test void aMoveReservesBothPathsAndCannotReplaceTheSourceOrAnAncestor() {
        for (String bad : List.of("lean\\PROOF.lean", "lean", "lean/proof.lean/inside", "out/../file", "/abs",
                "x\n*** Delete File: X", "x\n*** Add File: x/part\n+text", "x\n*** Move to: y",
                "x\n*** Update File: next\n*** Move to: x", "x\n*** Delete File: lean/Proof.lean")) {
            assertThrows(IOException.class, () -> ResearchPatch.parseAll(update("*** Move to: " + bad)), bad);
        }
        for (String bad : List.of("*** Delete File: x\n*** Move to: y", "*** Delete File: x\n@@\n-x",
                "*** Delete File: ../x", "*** Add File: x\n*** Move to: y", "*** Move to: x")) {
            assertThrows(IOException.class, () -> ResearchPatch.parseAll(BEGIN + bad + "\n" + END), bad);
        }
    }

    @Test void singleFileHelpersRejectMalformedEnvelopesMultipleFilesAndDestructiveOperationsBeforeAnyRead() {
        String valid = update("@@\n-a\n+b");
        for (String patch : List.of("", valid.substring(BEGIN.length()), valid + "\nextra", valid + "\n" + valid,
                BEGIN + "*** Delete File: secret\n" + END, BEGIN + "*** Add File: secret\n-no\n" + END,
                update("*** Move to: secret\n@@\n-a\n+b"), update("@@\n-a\n+b\n*** Add File: secret\n+x"),
                update("@@\n-a\n+b\n*** Update File: secret\n@@\n-c\n+d"), update("@@\n-a\n+b\n*** Delete File: secret"),
                update("@@\n-a\n+b\n*** End of File\n@@\n-x\n+y"), update("@@"), update("@@\n context"),
                update("@@\n-a\n+a"), update("@@\ninvalid"), update("@@\n-a\n+b\n"), update("@@\n-a\n+b\0"),
                update("@@\n-a\n+\uD800"), update("@@\n-a\n+b\rc"))) {
            var rejected = assertThrows(IOException.class, () -> ResearchPatch.path(patch));
            assertFalse(rejected.getMessage().contains("secret"));
            assertThrows(IOException.class, () -> ResearchPatch.apply(patch, "a\n"));
        }
        assertThrows(IOException.class, () -> ResearchPatch.path(null));
        assertThrows(IOException.class, () -> ResearchPatch.apply(valid, "\uDC00"));
    }

    @Test void rejectsAbsoluteAndNonCanonicalNames() {
        for (String name : List.of("", " ", "/a", "../a", "x/../../a", "x\\..\\a", "./a", "a/", "x//a",
                "X:\\a", "\\\\host\\share\\a", "a:stream", "a\tb", "a.", "x /a", "a\u202eb", "a\u2028b",
                "a\n+data\n*** Add File: b")) {
            String patch = BEGIN + "*** Add File: " + name + "\n+data\n" + END;
            assertThrows(IOException.class, () -> ResearchPatch.path(patch));
        }
    }

    @Test void cancellationRejectsThePatchWithoutClearingTheSignal() {
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedIOException.class, () -> ResearchPatch.apply(update("@@\n-a\n+b"), "a\n"));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test void aLargeSingleFilePatchCanFixThousandsOfSimilarDeclarations() throws Exception {
        var source = new StringBuilder();
        var patch = new StringBuilder(BEGIN + UPDATE);
        for (int i = 1; i <= 20_000; i++) {
            String header = "theorem t" + i + " : True := by\n";
            source.append(header).append("  sorry\n");
            patch.append("@@\n ").append(header).append("-  sorry\n+  trivial\n");
        }
        patch.append(END);
        String original = source.toString();
        assertEquals(original.replace("sorry", "trivial"), ResearchPatch.apply(patch.toString(), original));
        assertThrows(IOException.class, () -> ResearchPatch.apply(patch.toString(),
                original + "theorem t20000 : True := by\n  sorry\n"));
    }

    @Test void indexedHunksRetainExactAnchorSpacesAndDetectAmbiguousBlocks() throws Exception {
        String patch = update("@@ label  \n-a\n+b\n@@\n tail\n-z\n+w");
        String source = "a\nlabel  \na\ntail\nz\n";
        assertEquals("a\nlabel  \nb\ntail\nw\n", ResearchPatch.apply(patch, source));
        assertThrows(IOException.class, () -> ResearchPatch.apply(patch, source.replace("label  ", "label")));
        assertThrows(IOException.class, () -> ResearchPatch.apply(patch, source + "tail\nz\n"));
    }

    @Test void acceptsUtf8PatchesAndResultsBeyondTheFormerFileLimit() throws Exception {
        String added = "界".repeat(3_000_000);
        String patch = BEGIN + "*** Add File: source.lean\n+" + added + "\n" + END;
        String text = ResearchPatch.apply(patch, null);
        assertEquals(added + "\n", text);
        assertEquals(text + "尾\n", ResearchPatch.apply(update("@@\n+尾\n*** End of File"), text));
    }
}
