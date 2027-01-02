package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Card;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseQuestions;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;

import java.io.IOException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** One approved submission exchange. Its history is the reviewed input, never a parked chat or paper thread. */
final class StudioSubmissionModel {
    private static final String CHANGED = "首选账号、授权、模型或网络设置已变化，请重新核对本次投稿对话。";
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)[\\p{Cs}\\p{Cf}\\p{Cc}&&[^\\t\\r\\n]]|-----BEGIN [A-Z0-9 ]*PRIVATE KEY"
            + "|(?<![a-z0-9])(?:sk-|gh[pousr]_|github_pat_|xox[baprs]-)[a-z0-9_-]{6,}"
            + "|(?<![\\w-])eyJ[\\w-]++\\.[\\w-]++\\.[\\w-]++|(?<![a-z])bearer\\s+\\S"
            + "|(?:token|password|passwd|secret|cookie|authorization|credential|(?:private|api)[ _-]?key|"
            + "session[ _-]?id|口令|密码|令牌|密钥|私钥|凭据|验证码)[\"']?\\s*+[:=是为]"
            + "|[?&#;](?:sig(?:nature)?|auth|code|session|sid|key|x-(?:amz|goog)-(?:signature|credential))="
            + "|https?://(?:[^\\s/?#@]++@|localhost\\b|127\\.|\\[::1])"
            + "|file:/|(?<![a-z])[a-z]:[/\\\\]|\\\\\\\\[^\\s\\\\]+[/\\\\]|(?:~|\\.\\.)[/\\\\]"
            + "|/(?:home|users|root|tmp|mnt|var|etc|private|volumes)/|\\.laevateinn\\b|AUTHOR_PROFILE\\.md"
            + "|(?:^|[\\s(=\"'])/[\\p{L}._-]+/|(?:^|[\\s(=\"'])\\./"
            + "|<<<(?:END_)?DRAFT>>>|<\\|(?:system|developer|im_start|im_end)\\|>"
            + "|(?:paper[_ -]?id|论文编号|本篇获准资料|冻结原始材料|玩家补充指令)[\"']?\\s*+[:=]");

    private static final JsonFactory JSON = JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build();

    private final ResearchSession room;
    private final Manuscript manuscript;
    private final StudioQuestionScope questionScope;
    private final Profile account;
    private final long grant;
    private final Advisor.Choice choice;
    private final Model model;
    private final String route;
    private final StudioExecution settings;
    private final StudioExecution.Mode mode;
    private final UUID request = UUID.randomUUID();
    private final AtomicBoolean sent = new AtomicBoolean();
    private final AtomicBoolean steering = new AtomicBoolean();
    private volatile ResearchAgent active;

    // A turn can outlive both a version change and a journal registration in another window.
    private record Manuscript(Notebook book, String id, int edition, String registration) {
        static Manuscript capture(ResearchSession room) throws IOException {
            var book = room.notebook;
            var paper = room.paper;
            int edition = room.edition;
            if (paper == null) return new Manuscript(book, null, edition, null);
            if (edition < 1 || book.store().open(paper.id()).versions().size() != edition)
                throw new IOException("请重新打开本篇最新版核对投稿信息。");
            return new Manuscript(book, paper.id(), edition, StudioSubmissions.defaults(room.profile, paper.id()).stamp());
        }

        @Override public String toString() { return "Manuscript[submission]"; }
    }

    private StudioSubmissionModel(ResearchSession room, Manuscript manuscript, Profile account, long grant, Advisor.Choice choice,
                                  Model model, String route, StudioExecution settings, StudioExecution.Mode mode) {
        this.room = room;
        this.manuscript = manuscript;
        questionScope = room.preprintOpen() ? StudioQuestionScope.PREPRINT : StudioQuestionScope.SUBMISSION;
        this.account = account;
        this.grant = grant;
        this.choice = choice;
        this.model = model;
        this.route = route;
        this.settings = settings;
        this.mode = mode;
    }

    /** Authors, affiliations, contact addresses and manuscript numbers may be explicitly approved here. */
    static boolean safe(String text) {
        if (text == null || text.isBlank()) return false;
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replace("\\textbackslash{}", "\\").replace("\\_", "_");
        return !PRIVATE.matcher(normalized).find();
    }

    // Validate each decoded value, including fields that do not appear in the conversation.
    // Two backslashes on the wire can mean one TeX command. A real UNC path still has two after decoding.
    static boolean safeAnswer(String value, Predicate<String> allowed) {
        if (value == null || !value.stripLeading().startsWith("{")) return allowed.test(value);
        try (var parser = JSON.createParser(value)) {
            JsonToken token;
            while ((token = parser.nextToken()) != null) {
                if (token != JsonToken.FIELD_NAME && token != JsonToken.VALUE_STRING) continue;
                String decoded = parser.getText();
                if (!decoded.isBlank() && !allowed.test(decoded)) return false;
            }
            return allowed.test(escapedJson(value));
        } catch (IOException malformed) {
            return allowed.test(value);
        }
    }

    // Only for serialized data whose individual fields have already been checked.
    static String escapedJson(String value) {
        return value.replace("\\\\", "\\u005c").replace("..", "\\u002e\\u002e");
    }

    static StudioSubmissionModel prepare(ResearchSession room) throws IOException {
        if (room.accounts.saving()) throw new IOException("正在保存账号设置，请稍候。");
        var manuscript = Manuscript.capture(room);
        // Keep the paper's original channel. A preview never binds or migrates an imported paper.
        var settings = new StudioExecution(room.profile);
        if (!room.execution.current() || !settings.current()) throw new IOException(CHANGED);
        var preferred = settings.mode(StudioExecution.Feature.RESEARCH);
        var mode = manuscript.id() == null ? preferred : manuscript.book().harness(manuscript.id())
                .map(binding -> StudioExecution.Mode.valueOf(binding.name())).orElse(preferred);
        if (manuscript.id() != null && room.activePaperMode != null && room.activePaperMode != mode)
            throw new IOException(CHANGED);
        var advisor = room.advisor;
        synchronized (advisor) {
            if (advisor.refreshUsagePause()) throw new IOException("用量已暂停，请在账号管理中核对。");
            long grant = advisor.selectedGrantRevision();
            var account = StudioConsent.previewAccount(advisor.profiles());
            var choice = advisor.resolveChoice(null);
            var model = advisor.modelInfo(account.id(), choice.slug()).orElseThrow(() -> new IOException(CHANGED));
            if (account.hasPrivateAlias() || !safe(account.alias())
                    || !StudioDialogue.safe(choice.slug()) || !StudioDialogue.safe(choice.effort()))
                throw new IOException("请在账号管理中核对别名和模型。");
            if (grant != advisor.selectedGrantRevision()) throw new IOException(CHANGED);
            var saved = new NetworkProxy(room.profile);
            if (saved.damaged() || room.network.damaged() || !saved.setting().equals(room.network.setting()))
                throw new IOException("网络设置已变化或损坏，请在研究设置中核对。");
            return new StudioSubmissionModel(room, manuscript, account, grant, choice, model, saved.setting(), settings, mode);
        }
    }

    boolean direct() { return mode == StudioExecution.Mode.DIRECT; }

    String label() {
        boolean english = room.language.english();
        String owner = english ? "Account “" + account.alias() + "”" : "账号「" + account.alias() + "」";
        String channel = direct() ? (english ? "Responses direct" : "Responses 直连") : (english ? "Codex" : "原版 Codex");
        return owner + " · " + choice.slug() + " · " + choice.effort() + " · " + channel;
    }

    private void verify() throws IOException {
        var now = prepare(room);
        if (!manuscript.equals(now.manuscript) || questionScope != now.questionScope)
            throw new IOException("论文、版次或投稿登记已变化，请重新核对本次投稿对话。");
        if (mode != now.mode || !settings.current()
                || grant != now.grant || !StudioAccountActions.sameProfile(account, now.account)
                || !choice.equals(now.choice) || !model.equals(now.model) || !route.equals(now.route))
            throw new IOException(CHANGED);
    }

    private void checkTurn() {
        try {
            verify();
        } catch (IOException changed) {
            throw new CancellationException();
        }
    }

    /** A UI hint only. The worker rechecks the native turn and the original approval before dispatch. */
    boolean canSteer() {
        var agent = active;
        return agent != null && agent.running() && !steering.get();
    }

    void steer(String text) throws IOException {
        if (!allowed(text)) throw new IOException("请核对插话内容，移除凭据、本机路径或内部标记。");
        var agent = active;
        if (agent == null || !agent.running() || !steering.compareAndSet(false, true))
            throw new IOException("当前没有可插话的对话。");
        try {
            if (!agent.canAwaitTurn()) throw new IOException("无法核实当前轮次或授权，插话未发送。");
            // The agent holds completion until the matching turn/steer receipt and both approval checks.
            agent.steer(request, text);
        } finally {
            steering.set(false);
        }
    }

    String send(String instructions, String prompt, Consumer<String> delta) throws IOException, InterruptedException {
        return send(instructions, prompt, delta, (owner, state, request, selected, search) -> {
            Path executable = room.codex.verified();
            verify();
            return room.advisor.codex(owner, executable, state, request, selected, false);
        });
    }

    String send(String instructions, String prompt, Consumer<String> delta, StudioChatTransport.Codex codex)
            throws IOException, InterruptedException {
        if (!sent.compareAndSet(false, true)) throw new IOException("本次确认已使用，请重新预览。");
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (!allowed(instructions) || !allowed(prompt) || delta == null)
            throw new IOException("请核对投稿消息，移除凭据、本机路径或内部标记后重新预览。");
        verify();
        var preview = new Preview(delta);
        var message = new Message(instructions, prompt);
        String answer = direct() ? sendDirect(message, preview) : sendCodex(message, preview, codex);
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (!safeAnswer(answer, this::allowed)) throw new IOException("回复可能含凭据、本机路径或内部标记，未采用。");
        try {
            preview.flush();
        } catch (RuntimeException rejected) {
            throw new IOException("无法安全显示本轮回复，未采用。");
        }
        verify();
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        return answer;
    }

    private boolean allowed(String text) {
        return questionScope == StudioQuestionScope.PREPRINT ? StudioPreprintThread.allowed(text) : safe(text);
    }

    private Consumer<Card> questions() {
        return room.questions.submission(room, account.id(),
                manuscript.id() == null ? (room.language.english() ? "Submission" : "投稿") : manuscript.id(),
                manuscript.id() == null ? null : manuscript.book().store(), questionScope, manuscript.edition());
    }

    private String sendDirect(Message message, Preview preview) throws IOException, InterruptedException {
        try {
            return room.advisor.publication(account.id(), message, choice, preview, this::checkTurn);
        } catch (IOException | RuntimeException failure) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            throw new IOException("未完成本轮对话。请核对记录、账号和网络，没有执行网站操作。");
        }
    }

    private String sendCodex(Message message, Preview preview, StudioChatTransport.Codex codex)
            throws IOException, InterruptedException {
        var archive = manuscript.id() == null ? null
                : new StudioProviders.Manuscript(room, manuscript.book().store(), manuscript.id(), account.id());
        Path state = archive == null ? room.profile.resolve("submission-codex") : archive.directory();
        try (var agent = codex.open(account.id(), state, request, choice, false)) {
            agent.receiveQuestions(questions());
            agent.useChatContext(model.contextWindow(), model.autoCompactTokenLimit());
            synchronized (room.network) {
                if (room.network.damaged() || !room.network.setting().equals(route)) throw new IOException(CHANGED);
                agent.useNetwork(room.network);
            }
            active = agent;
            return agent.executePublicationTurn(message, ResearchAgent.UNTIL_COMPLETION,
                    preview, this::checkTurn).text();
        } catch (ResearchAgent.RoundFailure failure) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (failure.usageLimited()) throw new IOException("账号已达到用量上限，请在账号管理中核对。");
            if (failure.rateLimited()) throw new IOException("Codex 请求频繁，请稍后再试。");
            throw new IOException("未能核实完整的 Codex 回复。请核对授权、模型和网络，游戏未另起一轮。");
        } catch (IOException | RuntimeException failure) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            throw new IOException("请核对随包原版 Codex、账号授权和网络。游戏未改用其他通道。");
        } finally {
            active = null;
            if (archive != null) archive.archive(request);
        }
    }

    /** Check complete phrases so a credential split across deltas never passes as separate words. */
    private final class Preview implements ResponseActivity {
        private final Consumer<String> output;
        private final StringBuilder pending = new StringBuilder();
        private boolean started, structured;

        Preview(Consumer<String> output) { this.output = output; }

        @Override public ResponseQuestions.Channel questions() {
            return direct() ? new ResponseQuestions.Channel(StudioSubmissionModel.this.questions(),
                    StudioSubmissionModel.this::allowed, StudioSubmissionModel.this::checkTurn,
                    room.language.texts().get("questions.directUnsupported")) : null;
        }

        @Override public UUID clientRequestId() { return request; }

        @Override public UUID beforeReconnect(UUID current, boolean accepted) {
            checkTurn();
            return current;
        }

        @Override public void accept(String part) {
            for (int i = 0; i < part.length(); i++) {
                char c = part.charAt(i);
                if (!started && !Character.isWhitespace(c)) {
                    started = true;
                    structured = c == '{';
                }
                pending.append(c);
                if ("。！？\n".indexOf(c) >= 0 || Character.isWhitespace(c) && pending.length() > 1
                        && ".!?".indexOf(pending.charAt(pending.length() - 2)) >= 0) flush();
            }
        }

        @Override public void activity(Phase phase) {
            if (phase == Phase.RETRYING) {
                if (direct()) checkPhrase(pending.toString());
                pending.setLength(0);
                started = structured = false;
            }
            if (output instanceof ResponseActivity listener) listener.activity(phase);
        }

        void flush() {
            if (pending.isEmpty()) return;
            String text = pending.toString();
            checkPhrase(text);
            output.accept(text);
            pending.setLength(0);
        }

        private void checkPhrase(String text) {
            // Phrases can end inside a JSON string. Keep the original bytes for the streaming decoder.
            if (!text.isBlank() && !allowed(text) && !(structured && allowed(text.replace("\\\\", "\\"))))
                throw new CancellationException();
        }
    }
}
