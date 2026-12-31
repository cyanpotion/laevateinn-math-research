package com.xenoamess.cyan_potion.laevateinn.codex;

/** Bundled Codex clips a tool result above four bytes per token plus its 20% allowance. */
public final class CodexToolBudget {
    public static final int TEXT_BYTES = CodexModelCatalog.TOOL_TOKENS * 4 * 6 / 5;

    private CodexToolBudget() { }
}
