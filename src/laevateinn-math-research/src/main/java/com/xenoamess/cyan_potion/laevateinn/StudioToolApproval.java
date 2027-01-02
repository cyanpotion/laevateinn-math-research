package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexApprovals.Decision;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexApprovals.Prompt;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Status;

import java.awt.Color;
import java.util.function.Consumer;

/** A local review of one native request. No answer field, chat transcript or reusable grant. */
final class StudioToolApproval {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x915514),
            ALERT = new Color(0x963F2A), PAPER = new Color(0xFFFFFA), RULE = new Color(0xCCB487);
    private static final int ROWS = 14;
    private final Prompt prompt;
    private final Consumer<Runnable> onGameThread;
    private final StudioPreviewLayout preview = new StudioPreviewLayout();
    private Decision choice;
    private int presented = -1;

    StudioToolApproval(Prompt prompt, Consumer<Runnable> onGameThread) {
        this.prompt = prompt;
        this.onGameThread = onGameThread;
    }

    void clearPreview() {
        presented = -1;
        preview.cancel();
    }

    /** Reserve a single choice before dispatching the blocking, guarded write. */
    Runnable choose(String id, int page) {
        if (choice != null || prompt.status() != Status.OPEN) return null;
        choice = switch (id) {
            case "questions_tool_allow" -> presented == page && prompt.approvable() ? Decision.APPROVE_ONCE : null;
            case "questions_tool_decline" -> Decision.DECLINE;
            case "questions_tool_cancel" -> Decision.CANCEL;
            default -> null;
        };
        if (choice == null) return null;
        clearPreview();
        return () -> prompt.respond(choice);
    }

    int paint(StudioCanvas c, int page, boolean enabled, boolean dispatching) {
        var status = prompt.status();
        boolean pending = status == Status.OPEN && choice == null && enabled;
        boolean turn = "turn".equals(prompt.scope());
        String kind = switch (prompt.kind()) {
            case COMMAND -> "nativeApproval.command";
            case HUMAN_COMMAND -> "nativeApproval.humanCommand";
            case NETWORK -> "nativeApproval.network";
            case WRITE_STDIN -> "nativeApproval.stdin";
            case FILE_CHANGE -> "nativeApproval.files";
            case PERMISSIONS -> "nativeApproval.permissions";
        };
        c.boundedTitle(c.tr(kind), 174, 182, 26, 755, INK);
        c.text(c.tr("nativeApproval.local"), 980, 179, 18, GOLD);
        c.g.setColor(PAPER);
        c.g.fillRoundRect(169, 207, 778, 414, 14, 14);
        c.g.setColor(RULE);
        c.g.drawRoundRect(169, 207, 778, 414, 14, 14);
        c.title(c.tr("nativeApproval.scope"), 980, 240, 22, GOLD);
        c.lines(c.tr(turn ? "nativeApproval.turn" : "nativeApproval.once"), 980, 277, 278, 19, 5, INK);
        c.title(c.tr("nativeApproval.risk"), 980, 433, 22, ALERT);
        String risk = switch (prompt.kind()) {
            case COMMAND, HUMAN_COMMAND -> "nativeApproval.check";
            case WRITE_STDIN -> "nativeApproval.checkInput";
            case NETWORK -> "nativeApproval.checkHost";
            case FILE_CHANGE -> "nativeApproval.checkPatch";
            case PERMISSIONS -> "nativeApproval.checkRights";
        };
        c.lines(c.tr(risk), 980, 470, 278, 19, 8, INK);
        c.button("questions_later", c.tr("questions.later"), 172, 759, 144, 52, false, true);
        if (!pending) {
            clearPreview();
            String receipt = switch (status) {
                case OPEN -> enabled ? "nativeApproval.sending" : "nativeApproval.expired";
                case SENDING -> "nativeApproval.sending";
                case SENT -> "nativeApproval.allowed";
                case DISMISSED -> choice == Decision.CANCEL ? "nativeApproval.cancelled" : "nativeApproval.declined";
                case EXPIRED -> "nativeApproval.expired";
                case UNCERTAIN -> "nativeApproval.failed";
            };
            c.lines(c.tr(receipt), 201, 274, 714, 22, 7, status == Status.UNCERTAIN ? ALERT : INK);
            if (!dispatching && status != Status.OPEN && status != Status.SENDING)
                c.button("questions_close", c.tr("questions.dismiss"), 1060, 759, 202, 52, false, true);
            return 1;
        }

        String details = prompt.details();
        if (!details.isBlank()) preview.prepare(c.metrics(18), "", details, onGameThread);
        var rows = preview.rows();
        int pages = Math.max(1, Math.ceilDiv(rows.size(), ROWS));
        page = Math.min(page, pages - 1);
        for (int i = page * ROWS; i < Math.min(rows.size(), (page + 1) * ROWS); i++) {
            c.text(rows.get(i), 191, 239 + i % ROWS * 27, 18, INK);
        }
        if (rows.isEmpty()) {
            boolean hidden = details.isBlank() || preview.failed();
            c.lines(c.tr(hidden ? "nativeApproval.hidden" : "ui.approvalPanel.theFullPreviewIsCurrently"),
                    201, 274, 714, 21, 6, hidden ? ALERT : GOLD);
        }
        if (page > 0) c.button("questions_prev", "‹", 169, 637, 52, 41, false, true);
        if (pages > 1) c.text((page + 1) + " / " + pages, 248, 665, 18, INK);
        if (page + 1 < pages) c.button("questions_next", "›", 412, 637, 52, 41, false, true);

        boolean available = prompt.approvable() && !rows.isEmpty();
        presented = available && page + 1 == pages ? page : -1;
        String hint = !prompt.approvable() || preview.failed() ? "nativeApproval.refuseOnly"
                : presented < 0 ? "nativeApproval.review" : "nativeApproval.unique";
        c.boundedText(c.tr(hint), 174, 722, 19, 1088, GOLD);
        c.button("questions_tool_cancel", c.tr("nativeApproval.cancel"), 665, 759, 156, 52, false, true);
        c.button("questions_tool_decline", c.tr("nativeApproval.decline"), 841, 759, 156, 52, false, true);
        if (presented >= 0) {
            c.button("questions_tool_allow", c.tr(turn ? "nativeApproval.grantTurn" : "nativeApproval.grantOnce"),
                    1017, 759, 245, 52, true, true);
        }
        return pages;
    }
}
