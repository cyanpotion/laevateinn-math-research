package com.xenoamess.cyan_potion.laevateinn;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;

/** Desktop-only confirmation of a fixed payload. The callback may itself open a new approval. */
final class StudioApproval implements ResearchSession.Prompt {
    private static final String COMMAND_RISK = "风险　主笔命令以当前用户权限读写文件，可向外站发送资料。换号后可见本篇已有文件。\n";

    static String researchLimits(int firstStep, boolean unlimited) {
        String transfer = firstStep == 4
                ? "换号时，即使不附带原账号的证明草稿，新账号仍可查看工作目录中的已有文件。\n" : "";
        String rounds = unlimited ? """
                每步轮次不限。莱雯婷会带上进度继续修订和核验，直至通过。每次请求都可能消耗订阅用量。
                第 5、6 步修稿后，必要时自动回第 4 步补验，通过后返回原步骤。
                """ : firstStep == 7 ? "第 7 步达到本组轮次上限会停下。\n" : """
                本次委托中，第 4、6 步未通过且可修复时，本组轮次用尽后自动续组，直至通过。
                第 5 步已保存独立审稿表，还需同版复审或处理意见时，也会自动续组。
                独审已完成网页操作但缺少检索或来源时，自动续组重新检索，仍消耗本篇额度。
                第 5、6 步正式改稿后，必要时自动回第 4 步补验，通过后返回原步骤。若本轮用完组内次数，也会为补验续组。
                其他步骤达到本组轮次上限会停下。续组不增加预算，也不扩大授权范围。
                """;
        return COMMAND_RISK + transfer + """
                每篇论文的工作目录会保留到后续轮次，重启后也不会清空。请勿在其中存放密钥或私人资料。
                独立审稿和盲核无 Shell，本机正式验收仍在离线隔离环境中进行。
                """ + rounds + """
                预算不足、权限变化、撞题、遇到无法继续的阻碍或你暂停时会停下。
                暂停时保留进度。重启后遇到未结请求会先核对回执。""";
    }

    private final Consumer<Runnable> onGameThread;
    private ResearchSession.Prompt input;
    private StudioApprovalPanel panel;
    private Runnable submit;
    private Runnable cancel;
    private final Path profile;
    private boolean acknowledged;

    StudioApproval(Consumer<Runnable> onGameThread, Path profile) {
        this.onGameThread = onGameThread;
        this.profile = profile;
    }

    boolean usageKnown() {
        return acknowledged || (acknowledged = StudioUsageNotice.known(profile));
    }

    void usage(Runnable action) { usage(action, null); }

    void usage(Runnable action, Runnable cancelled) {
        if (showing()) throw new IllegalStateException();
        if (usageKnown()) {
            action.run();
            return;
        }
        panel = StudioApprovalPanel.usage();
        cancel = cancelled;
        submit = () -> {
            acknowledged = true;
            try {
                StudioUsageNotice.remember(profile);
            } catch (IOException | SecurityException unavailable) {
                // A read-only profile will be reminded again on restart.
            }
            action.run();
        };
    }

    void bind(ResearchSession.Prompt editor) { input = editor; }

    @Override public void request(String title, String initial, Consumer<String> accept) {
        input.request(title, initial, accept);
    }

    @Override public void review(String heading, String title, String payload, boolean rebind, Consumer<String> accept) {
        if (StudioApprovalPanel.PORTAL_ACTION.equals(heading)) {
            decision(heading, title, payload, rebind, accept);
        } else if (rebind) {
            decision(heading, title, payload, true, value -> usage(() -> accept.accept(value)));
        } else {
            usage(() -> accept.accept(payload));
        }
    }

    private void decision(String heading, String title, String payload, boolean rebind, Consumer<String> accept) {
        if (showing()) throw new IllegalStateException();
        String body = payload;
        if (heading.equals("委托自动研究") || heading.equals("批量委托")) {
            // Pin the disclosure above even a multi-page alias. Preserve the exact approved text.
            int at = payload.indexOf(COMMAND_RISK);
            if (at >= 0) {
                title = COMMAND_RISK + title;
                body = payload.substring(0, at) + payload.substring(at + COMMAND_RISK.length());
            }
        }
        panel = new StudioApprovalPanel(heading, title, body, rebind);
        submit = () -> accept.accept(payload);
    }

    boolean showing() { return panel != null; }

    void paint(StudioCanvas c) { panel.paint(c, onGameThread); }

    void clear() {
        if (panel != null) panel.cancel();
        panel = null;
        submit = null;
        Runnable cleanup = cancel;
        cancel = null;
        if (cleanup != null) cleanup.run();
    }

    void press(ResearchSession room, String id) {
        if (!showing()) throw new IllegalStateException();
        switch (id) {
            case "approval_back" -> panel.turn(-1);
            case "approval_next" -> panel.turn(1);
            case "approval_cancel" -> {
                clear();
                room.message = "已取消，未发送。";
            }
            case "approval_confirm" -> {
                if (!panel.presented()) return;
                Runnable confirmed = submit;
                cancel = null;
                clear();
                confirmed.run();
            }
            default -> throw new IllegalStateException();
        }
    }
}
