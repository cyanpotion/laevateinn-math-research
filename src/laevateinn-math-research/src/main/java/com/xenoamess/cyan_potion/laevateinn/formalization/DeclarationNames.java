package com.xenoamess.cyan_potion.laevateinn.formalization;

import java.util.Set;
import java.util.regex.Pattern;

/** The source grammar also permits leading underscores and non-initial primes in each segment. */
public final class DeclarationNames {
    // A dot cannot belong to a segment. Possessive repetition keeps long namespace paths off the call stack.
    static final Pattern SOURCE = Pattern.compile("[a-zA-Z_][a-zA-Z_0-9']*+(?:\\.[a-zA-Z_][a-zA-Z_0-9']*+)*+");
    private static final Pattern SYMBOL = Pattern.compile("[A-Za-z][A-Za-z0-9_]*+(?:\\.[A-Za-z][A-Za-z0-9_]*+)*+");
    private static final Set<String> RESERVED = Set.of("axiom", "sorry", "admit", "sorryAx", "native_decide",
            "run_tac", "run_cmd", "elab", "macro", "syntax", "unsafe", "implemented_by", "initialize",
            "builtin_initialize", "set_option", "def", "example", "import", "partial", "theorem", "lemma",
            "attribute", "opaque", "instance", "structure", "inductive", "by", "where", "do", "let",
            "module", "namespace", "section", "open", "end", "private", "public", "extern", "IO", "Lean", "System");

    private DeclarationNames() {}

    /** Checks syntax alone. The caller owns any restrictions on reserved declarations. */
    public static boolean source(String name) {
        return name != null && SOURCE.matcher(name).matches();
    }

    /** Existing restricted ASCII spelling for native exporter symbols. */
    public static boolean symbol(String name) {
        return name != null && SYMBOL.matcher(name).matches();
    }

    static boolean draft(String name) {
        if (!symbol(name)) return false;
        int start = 0;
        for (int end; (end = name.indexOf('.', start)) >= 0; start = end + 1) {
            if (RESERVED.contains(name.substring(start, end))) return false;
        }
        return !RESERVED.contains(name.substring(start));
    }
}
