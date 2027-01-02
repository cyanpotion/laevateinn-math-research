package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.DrawSources;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.FailureDiagnostic;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw.DrawProblem;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One fresh read-only, search-enabled Codex thread per reserved topic search. */
final class StudioCodexDraw implements TopicDraw.PinnedSearch {
    private static final String SEARCH = """
            必须先用 web_search 搜索，再逐一实际打开每个候选题所依据的公开原文网页，核对正文和证据位置。
            请在最终作答前完成网页打开操作。搜索摘要或仅在正文中写出网址不能作为实读证据。
            收到单题补查请求时只核查指定原题，重新打开支持结论的原文，不得换题或另抽候选。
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
            if (output instanceof StudioDrawRequest trace) agent.observeTurn(trace::nativeTurn);
            try {
                agent.verifyBeforeSend(() -> verify(digest, instructions));
            } catch (IllegalStateException closed) {
                throw new IOException("本轮抽卡授权已失效。");
            }
            activity(Phase.CONNECTING);
            var preview = new Preview();
            var reply = agent.executeMeteredRound(message, ResearchAgent.UNTIL_COMPLETION, preview);
            usage(reply.inputTokens(), reply.outputTokens());
            // Keep a public draft visible even if this turn lacks verified search receipts.
            preview.complete(reply.text());
            // Only the native tool receipts count. A URL in the candidate JSON proves nothing.
            if (reply.searchSources().isEmpty()
                    || reply.searchSources().stream().anyMatch(url -> ResponsesClient.publicPage(url).isEmpty())) {
                throw new SearchFailure(DrawProblem.SEARCH_UNVERIFIED);
            }
            if (output instanceof DrawSources trace) trace.drawSources(reply.searchSources(), List.of());
            activity(Phase.COMPLETED);
            return reply.text();
        } catch (ResearchAgent.RoundFailure failure) {
            // A local rejection after a successful native turn can retain its verified counts.
            if (failure.inputTokens() >= 0 && failure.outputTokens() >= 0) {
                usage(failure.inputTokens(), failure.outputTokens());
            }
            throw new SearchFailure(problem(failure.diagnostic()));
        }
    }

    private void usage(long input, long outputTokens) {
        if (output instanceof ResponseActivity listener) {
            listener.drawUsage(new ResponseActivity.DrawUsage(input, outputTokens));
        }
    }

    // Display only the protocol category. No failure can release a reservation or authorize another search.
    static DrawProblem problem(FailureDiagnostic diagnostic) {
        return switch (diagnostic) {
            case FailureDiagnostic.Local local -> switch (local) {
                case DEADLINE -> DrawProblem.TIMEOUT;
                case CANCELLED, OTHER -> DrawProblem.UNKNOWN;
            };
            case FailureDiagnostic.Exchange rpc -> switch (rpc.reason()) {
                case CLOSED, DISCONNECTED, PROCESS_EXITED, WRITE_FAILED -> DrawProblem.CODEX_RPC;
                case DEADLINE -> DrawProblem.CODEX_RPC_TIMEOUT;
                case MISMATCH, OVERFLOW, MALFORMED -> DrawProblem.INVALID_STREAM;
                case REJECTED -> switch (rpc.rpcError()) {
                    case INPUT_TOO_LONG, INVALID_PARAMS -> DrawProblem.CODEX_BAD_REQUEST;
                    case SERVER_SHUTTING_DOWN, UNKNOWN -> DrawProblem.CODEX_RPC;
                    case OVERLOADED, INTERNAL_ERROR -> DrawProblem.CODEX_SERVICE;
                    case TURN_TRANSITION -> DrawProblem.INCOMPLETE;
                    default -> DrawProblem.CODEX_REJECTED;
                };
            };
            case FailureDiagnostic.Turn turn -> switch (turn.connection()) {
                case STREAM_DISCONNECTED -> DrawProblem.INTERRUPTED_STREAM;
                case HTTP_CONNECTION, STREAM_CONNECTION -> DrawProblem.CONNECTION;
                case ATTEMPTS_EXHAUSTED -> DrawProblem.CODEX_SERVICE;
                case NONE -> switch (turn.kind()) {
                    case NO_FINAL_ANSWER -> DrawProblem.NO_ANSWER;
                    case TEMPORARY -> DrawProblem.CODEX_SERVICE;
                    case AUTHORIZATION, MODEL, RATE_LIMIT, USAGE_LIMIT, RESTRICTED, UNEXPECTED_TOOL -> DrawProblem.CODEX_RESTRICTED;
                    case INTERRUPTED -> DrawProblem.INCOMPLETE;
                    case CONTEXT_WINDOW_EXCEEDED -> DrawProblem.CONTEXT_WINDOW_EXCEEDED;
                    case SESSION_BUDGET -> DrawProblem.CODEX_SESSION_BUDGET;
                    case API_KEY_SPEND_LIMIT -> DrawProblem.CODEX_API_KEY_SPEND_LIMIT;
                    case PROJECT_SPEND_LIMIT -> DrawProblem.CODEX_PROJECT_SPEND_LIMIT;
                    case ORGANIZATION_SPEND_LIMIT -> DrawProblem.CODEX_ORGANIZATION_SPEND_LIMIT;
                    case GATEWAY_SPEND_LIMIT -> DrawProblem.CODEX_GATEWAY_SPEND_LIMIT;
                    case BAD_REQUEST -> DrawProblem.CODEX_BAD_REQUEST;
                    case ROLLBACK_FAILED -> DrawProblem.CODEX_ROLLBACK_FAILED;
                    case SANDBOX_ERROR -> DrawProblem.CODEX_SANDBOX_ERROR;
                    case NOT_STEERABLE -> DrawProblem.CODEX_NOT_STEERABLE;
                    case FAILED -> DrawProblem.CODEX_TURN_FAILED;
                    case NONE -> DrawProblem.UNKNOWN;
                };
            };
        };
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

    private final class Preview implements CodexAppServer.DrawPreview {
        private final StringBuilder draft = new StringBuilder();

        @Override public void activity(Phase phase) {
            if (phase == Phase.RETRYING) draft.setLength(0);
            // Only public text and the verified final reply can establish these two stages.
            if (phase != Phase.GENERATING && phase != Phase.COMPLETED) StudioCodexDraw.this.activity(phase);
        }

        @Override public void accept(String text) {
            draft.append(text);
            if (!text.isBlank()) StudioCodexDraw.this.activity(Phase.GENERATING);
            output.accept(text);
        }

        void complete(String answer) {
            // A final item can arrive with no deltas or only a streamed prefix. Commentary and
            // search events never consume any of the final answer's prefix.
            if (answer.contentEquals(draft)) return;
            if (answer.startsWith(draft.toString())) accept(answer.substring(draft.length()));
            else accept("\n" + answer);
        }

        @Override public void searchQuery(String query) {
            if (output instanceof ResponseActivity listener) listener.searchQuery(query);
        }

        @Override public void openedPage(String url) {
            if (output instanceof ResponseActivity listener) listener.openedPage(url);
        }

        @Override public void drawCommentary(String text) {
            if (output instanceof ResponseActivity listener) listener.drawCommentary(text);
        }

        @Override public void drawSummary(String text) {
            if (output instanceof ResponseActivity listener) listener.drawSummary(text);
        }
    }

    private static final class SearchFailure extends IOException implements TopicDraw.SearchNotice {
        private static final long serialVersionUID = 1L;
        private final DrawProblem problem;
        SearchFailure(DrawProblem problem) { this.problem = problem; }
        @Override public DrawProblem drawProblem() { return problem; }
    }
}
