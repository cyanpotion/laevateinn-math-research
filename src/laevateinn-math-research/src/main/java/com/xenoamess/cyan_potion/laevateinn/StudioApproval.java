package com.xenoamess.cyan_potion.laevateinn;

import java.util.function.Consumer;

/** Desktop-only confirmation of a fixed payload. The callback may itself open a new approval. */
final class StudioApproval implements ResearchSession.Prompt {
    private final Consumer<Runnable> onGameThread;
    private ResearchSession.Prompt input;
    private StudioApprovalPanel panel;
    private Runnable submit;

    StudioApproval(Consumer<Runnable> onGameThread) {
        this.onGameThread = onGameThread;
    }

    void bind(ResearchSession.Prompt editor) { input = editor; }

    @Override public void request(String title, String initial, Consumer<String> accept) {
        input.request(title, initial, accept);
    }

    @Override public void proof(String title, String initial, Consumer<String> accept) {
        input.proof(title, initial, accept);
    }

    @Override public void review(String heading, String title, String payload, boolean rebind, Consumer<String> accept) {
        if (showing()) throw new IllegalStateException();
        panel = new StudioApprovalPanel(heading, title, payload, rebind);
        submit = () -> accept.accept(payload);
    }

    boolean showing() { return panel != null; }

    void paint(StudioCanvas c) { panel.paint(c, onGameThread); }

    void clear() {
        if (panel != null) panel.cancel();
        panel = null;
        submit = null;
    }

    void press(ResearchSession room, String id) {
        if (!showing()) throw new IllegalStateException();
        switch (id) {
            case "approval_back" -> panel.turn(-1);
            case "approval_next" -> panel.turn(1);
            case "approval_cancel" -> {
                clear();
                room.message = "已取消本次授权，未发送。";
            }
            case "approval_confirm" -> {
                if (!panel.presented()) return;
                Runnable confirmed = submit;
                clear();
                confirmed.run();
            }
            default -> throw new IllegalStateException();
        }
    }
}
