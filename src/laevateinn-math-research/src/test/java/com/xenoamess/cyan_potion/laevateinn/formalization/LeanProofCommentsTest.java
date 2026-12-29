package com.xenoamess.cyan_potion.laevateinn.formalization;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class LeanProofCommentsTest {
    private static final String GOAL = "theorem counted : True";
    private static final String END = "theorem last : True";
    private static final String TASK = GOAL + " := by sorry\n" + END + " := by sorry\n";

    private static Map<String, String> review(String proof) throws IOException {
        return LocalProofVerifier.reviewHeaders(TASK.getBytes(UTF_8),
                (GOAL + " := by\n" + proof + "\n" + END + " := by trivial\n").getBytes(UTF_8));
    }

    @Test void independentEnumerationCanAccompanyTheProof() throws IOException {
        var reference = review("  trivial");
        var annotated = """
                  /- L65: independently enumerate.
                  python -I -c "from itertools import product; print(list(product('01', repeat=1)))"
                  /- -- inside nested comment -/
                  Observed: [('0',), ('1',)]
                  -/
                  trivial -- use the actual proof, ignoring /-
                """;
        for (var eol : List.of("\n", "\r\n", "\r")) {
            assertEquals(reference, review(annotated.replace("\n", eol)));
        }
        assertEquals(reference, review("  /- note -/ trivial /- trailing -/ -- /-"));
        assertEquals(reference, review("  -- /-\n  trivial"));
        assertEquals(reference, review("  /- one -//- two -/ trivial"));
    }

    @Test void commentsNeverSatisfyTheProofOrHideFollowingCode() {
        for (String invalid : List.of("  /- trivial -/", "  /- closed -/ -- trivial",
                "  trivial /- unfinished", "  trivial /- /- nested -/",
                "  /- valid proof? -/ sorry", "  /- \n -/ exact sorryAx _ true",
                "  /- note -/ admit -- why", "  /- a -/ native_decide", "  trivial\n  /- a -/ #eval 2",
                "  trivial\n  /-- documentation -/", "  /-! section -/\n  trivial",
                "  /- /- sorry -/ -/ exact /- redacted -/ sorry", "  exact /- ' -/ @sorryAx True true")) {
            assertThrows(IOException.class, () -> review(invalid), invalid);
        }
    }

    @Test void neverSilentlyCanonicalizeAnEmbeddedHeaderComment() {
        String other = TASK.replace("by sorry", "by trivial").replace("counted :", "counted /- a -/ :");
        assertThrows(IOException.class, () -> LocalProofVerifier.reviewHeaders(TASK.getBytes(UTF_8), other.getBytes(UTF_8)));
    }

    @Test void quotedNamesDoNotStartACommentAndDiagnosticsKeepPhysicalLocations() {
        var view = new LeanProofComments();
        assertEquals("  exact «a--b» sorry ", view.code("  exact «a--b» sorry -- end", 1));
        assertEquals("  exact «/-» sorry", view.code("  exact «/-» sorry", 2));
        assertEquals(0, view.unclosedLine());
        assertEquals("  ", view.code("/-", 3));
        view.code("  /- nested -/", 4);
        assertEquals(3, view.unclosedLine());
        view.code("-/", 5);
        assertEquals(0, view.unclosedLine());
    }
}
