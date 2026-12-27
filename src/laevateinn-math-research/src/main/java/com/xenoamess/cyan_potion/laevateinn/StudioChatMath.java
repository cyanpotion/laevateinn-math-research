package com.xenoamess.cyan_potion.laevateinn;

/** A small display alphabet, not a TeX interpreter. A failed match leaves the entire source visible. */
final class StudioChatMath {
    private static final String SUPER = "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻", SUB = "₀₁₂₃₄₅₆₇₈₉₊₋";
    private static final String BLACKBOARD = "ℂℍℕℙℚℝℤ";
    private static final String SIGNS = "+-−±∓";

    private StudioChatMath() { }

    static String display(String text) {
        String source = text.strip();
        if (source.isEmpty() || source.length() > 2048) return null;
        var out = new StringBuilder();
        var closes = new StringBuilder();
        boolean value = false, sign = false;
        int scripts = 0;
        for (int i = 0; i < source.length();) {
            char c = source.charAt(i++);
            if (c == ' ') {
                out.append(c);
                continue;
            }
            if (c == '^' || c == '_') {
                int bit = c == '^' ? 1 : 2;
                if (!value || (scripts & bit) != 0) return null;
                scripts |= bit;
                i = script(source, i, out, c == '^' ? SUPER : SUB);
                if (i < 0) return null;
                continue;
            }
            scripts = 0;
            if (c == '\\') {
                int start = i;
                while (i < source.length() && letter(source.charAt(i))) i++;
                if (start == i && i < source.length() && "{}".indexOf(source.charAt(i)) >= 0) {
                    c = source.charAt(i++);
                } else if (source.substring(start, i).equals("mathbb") && i + 2 < source.length()
                        && source.charAt(i) == '{' && source.charAt(i + 2) == '}') {
                    int index = "CHNPQRZ".indexOf(source.charAt(i + 1));
                    if (index < 0) return null;
                    c = BLACKBOARD.charAt(index);
                    i += 3;
                } else {
                    c = symbol(source.substring(start, i));
                    if (c == 0) return null;
                }
            } else if (c == '{' || c == '}' || letter(c) && i < source.length() && letter(source.charAt(i))) {
                return null;
            }
            int open = "([{".indexOf(c);
            if (open >= 0) {
                closes.append(")]}".charAt(open));
                value = false;
            } else if (")]}".indexOf(c) >= 0) {
                if (!value || closes.isEmpty() || closes.charAt(closes.length() - 1) != c) return null;
                closes.setLength(closes.length() - 1);
            } else if (digit(c)) {
                int start = i - 1;
                while (i < source.length() && digit(source.charAt(i))) i++;
                if (i < source.length() && source.charAt(i) == '.') {
                    if (++i >= source.length() || !digit(source.charAt(i))) return null;
                    while (i < source.length() && digit(source.charAt(i))) i++;
                }
                out.append(source, start, i);
                value = true;
                sign = false;
                continue;
            } else if (letter(c) || c >= 'Α' && c <= 'ω' && Character.isLetter(c)
                    || "∞∅ϵϕϑ".indexOf(c) >= 0 || BLACKBOARD.indexOf(c) >= 0) {
                value = true;
            } else if (SIGNS.indexOf(c) >= 0) {
                if (sign) return null;
                value = false;
            } else if (value && "=<>*/,:×÷⋅≠≈≡≤≥∈∉∪∩⊂⊃⊆⊇→↔⇒⇔↦∧∨".indexOf(c) >= 0) {
                value = false;
            } else {
                return null;
            }
            sign = SIGNS.indexOf(c) >= 0;
            out.append(c);
        }
        return value && closes.isEmpty() ? out.toString() : null;
    }

    private static boolean letter(char c) { return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'; }
    private static boolean digit(char c) { return c >= '0' && c <= '9'; }

    // Unbraced scripts have exactly one digit. Never guess which digits belong to an exponent.
    private static int script(String source, int i, StringBuilder out, String alphabet) {
        if (i >= source.length()) return -1;
        if (source.charAt(i) != '{') {
            if (!digit(source.charAt(i)) || i + 1 < source.length() && digit(source.charAt(i + 1))) return -1;
            out.append(alphabet.charAt(source.charAt(i) - '0'));
            return i + 1;
        }
        i++;
        if (i < source.length() && "+-−".indexOf(source.charAt(i)) >= 0) {
            out.append(alphabet.charAt(source.charAt(i++) == '+' ? 10 : 11));
        }
        int first = i;
        while (i < source.length() && digit(source.charAt(i))) out.append(alphabet.charAt(source.charAt(i++) - '0'));
        return i > first && i < source.length() && source.charAt(i) == '}' ? i + 1 : -1;
    }

    private static char symbol(String name) {
        return switch (name) {
            case "times" -> '×'; case "cdot" -> '⋅'; case "div" -> '÷'; case "pm" -> '±'; case "mp" -> '∓';
            case "le", "leq" -> '≤'; case "ge", "geq" -> '≥'; case "ne", "neq" -> '≠';
            case "approx" -> '≈'; case "equiv" -> '≡'; case "infty" -> '∞';
            case "in" -> '∈'; case "notin" -> '∉'; case "emptyset", "varnothing" -> '∅';
            case "subset" -> '⊂'; case "subseteq" -> '⊆'; case "supset" -> '⊃'; case "supseteq" -> '⊇';
            case "cup" -> '∪'; case "cap" -> '∩'; case "land", "wedge" -> '∧'; case "lor", "vee" -> '∨';
            case "to", "rightarrow" -> '→'; case "leftrightarrow" -> '↔'; case "mapsto" -> '↦';
            case "Rightarrow" -> '⇒'; case "Leftrightarrow" -> '⇔';
            case "alpha" -> 'α'; case "beta" -> 'β'; case "gamma" -> 'γ'; case "delta" -> 'δ';
            case "epsilon" -> 'ϵ'; case "varepsilon" -> 'ε'; case "zeta" -> 'ζ'; case "eta" -> 'η';
            case "theta" -> 'θ'; case "vartheta" -> 'ϑ'; case "iota" -> 'ι'; case "kappa" -> 'κ';
            case "lambda" -> 'λ'; case "mu" -> 'μ'; case "nu" -> 'ν'; case "xi" -> 'ξ';
            case "pi" -> 'π'; case "rho" -> 'ρ'; case "sigma" -> 'σ'; case "tau" -> 'τ';
            case "upsilon" -> 'υ'; case "phi" -> 'ϕ'; case "varphi" -> 'φ'; case "chi" -> 'χ';
            case "psi" -> 'ψ'; case "omega" -> 'ω'; case "Gamma" -> 'Γ'; case "Delta" -> 'Δ';
            case "Theta" -> 'Θ'; case "Lambda" -> 'Λ'; case "Xi" -> 'Ξ'; case "Pi" -> 'Π';
            case "Sigma" -> 'Σ'; case "Upsilon" -> 'Υ'; case "Phi" -> 'Φ'; case "Psi" -> 'Ψ'; case "Omega" -> 'Ω';
            default -> 0;
        };
    }
}
