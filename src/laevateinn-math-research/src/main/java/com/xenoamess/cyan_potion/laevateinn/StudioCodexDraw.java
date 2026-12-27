package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One fresh read-only, search-enabled Codex thread per reserved topic search. */
final class StudioCodexDraw implements TopicDraw.PinnedSearch {
    private static final String SEARCH = """
            必须先用 web_search 搜索，再逐一实际打开每个候选题所依据的公开原文网页，核对正文和证据位置。
            请在最终作答前完成网页打开操作。搜索摘要或仅在正文中写出网址不能作为实读证据。
            """;

    @FunctionalInterface
    interface Binding {
        ResearchAgent open() throws IOException;
    }

    private final Advisor advisor;
    private final NetworkProxy network;
    private final BooleanSupplier authorized;
    private final Consumer<String> output;
    private final Binding binding;

    StudioCodexDraw(Advisor advisor, NetworkProxy network, BooleanSupplier authorized, Consumer<String> output,
                    Binding binding) {
        this.advisor = advisor;
        this.network = network;
        this.authorized = authorized;
        this.output = output;
        this.binding = binding;
    }

    @Override public String draw(String request, String digest) throws IOException, InterruptedException {
        String instructions = advisor.drawInstructions(digest);
        var message = new Message(SEARCH + instructions, request);
        try (var agent = binding.open()) {
            agent.useNetwork(network);
            try {
                agent.verifyBeforeSend(() -> verify(digest, instructions));
            } catch (IllegalStateException closed) {
                throw new IOException("本轮抽卡授权已失效。");
            }
            activity(Phase.CONNECTING);
            var preview = new Preview();
            var reply = agent.executeMeteredRound(message, Duration.ofMinutes(30), preview);
            // Only the native tool receipts count. A URL in the candidate JSON proves nothing.
            if (reply.searchSources().isEmpty()
                    || reply.searchSources().stream().anyMatch(url -> ResponsesClient.publicPage(url).isEmpty())) {
                throw new MissingEvidence();
            }
            if (!preview.visible) preview.accept(reply.text());
            activity(Phase.COMPLETED);
            return reply.text();
        }
    }

    // Token refresh and native startup can outlive the approval. Check both outgoing messages.
    private void verify(String digest, String instructions) {
        try {
            if (authorized.getAsBoolean() && instructions.equals(advisor.drawInstructions(digest))) return;
        } catch (IOException changed) {
            // The selected source or its approved text can no longer be verified.
        }
        throw new CancellationException();
    }

    private void activity(Phase phase) {
        if (output instanceof ResponseActivity listener) listener.activity(phase);
    }

    private final class Preview implements ResponseActivity {
        private boolean visible;

        @Override public void activity(Phase phase) {
            // Only public text and the verified final reply can establish these two stages.
            if (phase != Phase.GENERATING && phase != Phase.COMPLETED) StudioCodexDraw.this.activity(phase);
        }

        @Override public void accept(String text) {
            if (!text.isBlank()) {
                visible = true;
                StudioCodexDraw.this.activity(Phase.GENERATING);
            }
            output.accept(text);
        }
    }

    private static final class MissingEvidence extends IOException implements TopicDraw.SearchNotice {
        private static final long serialVersionUID = 1L;
        @Override public TopicDraw.DrawProblem drawProblem() { return TopicDraw.DrawProblem.SEARCH_UNVERIFIED; }
    }
}
