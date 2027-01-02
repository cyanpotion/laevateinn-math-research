package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** A supplement belongs to this exact request. No implicit resends or website actions. */
final class StudioPublicationTurn implements ResponseActivity {
    @FunctionalInterface interface Connect { Channel open(ResearchSession s) throws IOException; }
    @FunctionalInterface interface Steer { void send(String text) throws IOException; }
    @FunctionalInterface interface Note { void append(String kind, String text) throws IOException; }
    @FunctionalInterface interface Exchange {
        String answer(StudioSubmissionThread.Model model, Consumer<String> progress)
                throws IOException, InterruptedException;
    }
    record Channel(String label, StudioSubmissionThread.Model model, BooleanSupplier running, Steer steer, boolean direct) {
        Channel(String label, StudioSubmissionThread.Model model, BooleanSupplier running, Steer steer) {
            this(label, model, running, steer, false);
        }

        static Channel connect(ResearchSession s) throws IOException {
            var model = StudioSubmissionModel.prepare(s);
            return new Channel(model.label(), model::send, model::canSteer, model::steer, model.direct());
        }

        String preview(StudioLanguage language, boolean preprint) {
            var texts = language.texts();
            String scope = texts.get(preprint ? "ui.publication.preprintScope" : "ui.publication.journalScope");
            return label + "\n" + scope + (direct ? "\n" + texts.get("ui.publication.queueOnly") : "");
        }
    }

    // The usage notice only appears once. Show the route and the disclosure in the editor every time.
    static String editorTitle(ResearchSession s, boolean preprint) {
        var mode = s.activePaperMode == null ? s.execution.mode(StudioExecution.Feature.RESEARCH) : s.activePaperMode;
        var texts = s.language.texts();
        String heading = texts.get(preprint ? "ui.room.preprintDialogue" : "ui.room.submissionDialogue");
        String route = texts.get(mode == StudioExecution.Mode.DIRECT
                ? "caption.chat.responsesDirectConnection" : "caption.chat.originalCodex");
        String scope = texts.get(preprint ? "ui.publication.preprintScope" : "ui.publication.journalScope");
        return heading + "  ·  " + route + "  ·  " + scope + "\n" + texts.get("ui.publication.private")
                + (mode == StudioExecution.Mode.DIRECT ? "\n" + texts.get("ui.publication.queueOnly") : "");
    }

    private final ResearchSession s;
    private final Channel channel;
    private final BooleanSupplier active;
    private final Note note;
    private final Consumer<String> followUp;
    private final StringBuilder text = new StringBuilder();
    private volatile boolean finished, unconfirmed;
    private boolean sending;
    // A late edit is only a draft for a fresh preview until the steering worker claims it.
    private volatile String unsent;
    private volatile String steerNotice;
    private String queued = "";
    private String partial = "";

    StudioPublicationTurn(ResearchSession s, Channel channel, BooleanSupplier active, Note note,
                          Consumer<String> followUp) {
        this.s = s;
        this.channel = channel;
        this.active = active;
        this.note = note;
        this.followUp = followUp;
    }

    void start(String status, Exchange exchange) {
        var store = s.notebook.store();
        var paper = s.paper;
        int edition = s.edition;
        s.async(status, () -> {
            String message;
            boolean completed = false, interrupted = false;
            try {
                message = exchange.answer(this::send, this);
                completed = true;
            } catch (InterruptedException cancelled) {
                interrupted = true;
                // Finish on the UI thread even on cancellation. A late correction may
                // still arrive before that thread has consumed this completion.
                Thread.currentThread().interrupt();
                message = unconfirmed ? "插话未确认，本轮已停止。请核对历史后继续。" : "请求已中止。";
            } catch (IOException | RuntimeException unavailable) {
                if (!unconfirmed && newerEdition(store, paper, edition)) {
                    // A late correction cannot be previewed against the superseded manuscript.
                    return () -> {
                        if (active.getAsBoolean())
                            s.message = "本篇已有新版。请从书架重新打开最新版并重新核对。本轮未操作网站。";
                    };
                }
                message = unconfirmed ? "插话未确认，未采用本轮建议。请核对历史后继续。"
                        : channel.direct() ? s.language.texts().get("ui.publication.directFailed")
                        : "未完成本轮对话。请核对记录、账号和网络，没有执行网站操作。";
            }
            boolean success = completed, cancelled = interrupted;
            String result = message;
            return () -> {
                if (!active.getAsBoolean()) return;
                s.message = steerNotice == null ? result : steerNotice;
                String next = queued;
                if (unsent != null) next += (next.isEmpty() ? "" : "\n\n") + unsent;
                if (!next.isEmpty()) {
                    // A confirmed late edit was never attempted. After cancellation it can
                    // enter the normal fresh preview, but queued drafts still need review.
                    boolean lateEdit = cancelled && queued.isBlank() && unsent != null;
                    if (unconfirmed || (!success && !lateEdit)) {
                        s.edit("未发的后续问题  ·  核对后再发", next, followUp::accept);
                    } else followUp.accept(next);
                }
            };
        });
        s.publicationTurn = this;
    }

    private static boolean newerEdition(PaperStore store, PaperStore.Paper paper, int edition) {
        if (paper == null || edition < 1 || paper.versions().size() != edition) return false;
        try {
            return store.open(paper.id()).versions().size() > edition;
        } catch (IOException | RuntimeException unreadable) {
            return false;
        }
    }

    private String send(String instructions, String prompt, Consumer<String> progress)
            throws IOException, InterruptedException {
        String result;
        try {
            result = channel.model.ask(instructions, prompt, progress);
        } finally {
            // Seal the answer only after an in-flight supplement has its durable receipt.
            synchronized (this) { finished = true; }
        }
        if (unconfirmed) throw new IOException("插话未确认，未采用本轮建议。");
        return result;
    }

    String partial() { return partial; }

    @Override public void accept(String part) {
        s.accountUpdate(() -> {
            if (s.publicationTurn == this && active.getAsBoolean()) partial = text.append(part).toString();
        });
    }

    @Override public void activity(Phase phase) {
        if (phase == Phase.RETRYING) s.accountUpdate(() -> {
            if (s.publicationTurn != this) return;
            text.setLength(0);
            partial = "";
            s.progress = s.language.texts().get(channel.direct()
                    ? "ui.publication.directRetry" : "caption.publicationTurn.codexIsCurrentlyUpdatingThe");
        });
    }

    boolean canSteer() {
        return !channel.direct() && s.publicationTurn == this && active.getAsBoolean() && !sending && !finished
                && !unconfirmed && channel.running.getAsBoolean();
    }

    void editQueue() {
        if (!active.getAsBoolean()) return;
        s.edit("下一轮消息  ·  确认后排队。清空后确认可撤回，不会操作网站。", queued, this::queue);
    }

    private void queue(String value) {
        if (value == null || !active.getAsBoolean()) return;
        if (!value.isBlank() && !StudioSubmissionModel.safe(value)) {
            notice("未排队，请移除凭据和本机路径。");
            return;
        }
        if (s.publicationTurn != this) {
            if (s.progress.isEmpty() && !value.isBlank()) followUp.accept(value);
            return;
        }
        queued = value.isBlank() ? "" : value;
        notice(value.isBlank() ? "已撤回下一轮消息。" : "已排队，当前回复完成后继续核对。");
    }

    boolean queued() { return !queued.isBlank(); }

    void edit() {
        if (!canSteer()) return;
        s.edit("插话  ·  确认只发给本轮 Codex，不授权网页操作或发布。请勿填写凭据。", "", value -> {
            if (value == null || value.isBlank() || !active.getAsBoolean()) return;
            if (!StudioSubmissionModel.safe(value)) {
                notice("插话未发送，请移除登录凭据和本机路径。");
                return;
            }
            if (!canSteer()) {
                // If the author was still typing when the answer arrived, show a new preview.
                if (s.progress.isEmpty()) followUp.accept(value);
                else if (s.publicationTurn == this) {
                    unsent = value;
                    notice("本轮正在收尾，稍后请核对下一轮预览。");
                } else notice("本轮已结束，插话未发送。请在下一轮补充。");
                return;
            }
            unsent = value;
            sending = true;
            s.progress = "正在向本轮 Codex 发送插话…";
            Thread.startVirtualThread(() -> {
                String status = supplement(value);
                s.accountUpdate(() -> {
                    sending = false;
                    if (s.publicationTurn == this && active.getAsBoolean()) s.progress = status;
                });
            });
        });
        s.form.conversation(value -> queue(queued.isBlank() ? value : queued + "\n\n" + value));
    }

    private void notice(String text) {
        if (s.publicationTurn == this) s.progress = text;
        else s.message = text;
    }

    private synchronized String supplement(String value) {
        if (finished) return "本轮已结束，稍后请核对下一轮预览。";
        // From here a delivery attempt may be ambiguous. Never queue it a second time.
        unsent = null;
        try {
            note.append("STEERING", value);
            unconfirmed = true;
            try {
                channel.steer.send(value);
            } catch (IOException | RuntimeException rejected) {
                if (rejected instanceof CodexExchangeException rpc && !rpc.rpcError().notice().isEmpty()) {
                    // Keep the original text in history and require an explicit new preview.
                    steerNotice = rpc.rpcError().notice();
                    unsent = value;
                    note.append("STEER_FAILED", steerNotice);
                    return steerNotice;
                }
                note.append("STEER_FAILED", "未确认送达，不会自动重发。");
                return "插话未确认，未自动重发。";
            }
            note.append("STEERED", "本轮已收到插话。");
            unconfirmed = false;
            return "本轮已收到插话，正在继续…";
        } catch (IOException | RuntimeException conflict) {
            unconfirmed = true;
            return "未能保存插话记录。请核对本篇历史。";
        }
    }
}
