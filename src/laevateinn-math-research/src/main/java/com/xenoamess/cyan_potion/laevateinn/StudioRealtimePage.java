package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioRealtime.State;
import com.xenoamess.cyan_potion.laevateinn.StudioRealtime.View;
import com.xenoamess.cyan_potion.laevateinn.advisor.RealtimeAccount;

import java.awt.Color;
import java.awt.GradientPaint;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import static org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_ALT;

/** Desktop-only modal. Neither the mic grant nor the preview survives leaving this page. */
final class StudioRealtimePage implements AutoCloseable {
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x89531e),
            MUTED = new Color(0x51645b), RULE = new Color(0xcfb985), ALERT = new Color(0x963f2a),
            PAPER = new Color(0xfff9e9), FOIL = new Color(0xffdd95);
    private final ResearchSession session;
    private RealtimeClient client;
    private RealtimeCaptions captions;
    private long revision;
    private Review review;
    private String warning;
    private StudioSecretField key;
    private RealtimeAccount grant;
    private Supplier<RealtimeAccount> environment;
    private boolean fromEnvironment;
    private String callModel;

    StudioRealtimePage(ResearchSession session) {
        this.session = session;
    }

    boolean showing() { return client != null; }

    void open() {
        if (!showing()) open(new StudioRealtime(session), RealtimeAccount::capture);
    }

    void open(RealtimeClient next, Supplier<RealtimeAccount> environment) {
        if (showing()) throw new IllegalStateException();
        client = next;
        this.environment = environment;
        captions = new RealtimeCaptions();
        session.voice.stop();
        client.refreshDevices();
    }

    @Override public void close() {
        if (!showing()) return;
        discardReview();
        client.close();
        client = null;
        environment = null;
        callModel = null;
        captions = null;
    }

    boolean tick() {
        if (!showing()) return false;
        // A background job can open a higher-priority prompt without a window focus change.
        if (session.deviceLogin.showing() || session.formOpen() || session.questions.showing()
                || session.approval.showing() || session.handoff.showing() || session.drawVisible()) {
            return loseFocus();
        }
        if (revision == client.revision()) return false;
        revision = client.revision();
        return true;
    }

    boolean loseFocus() {
        if (!showing()) return false;
        boolean pending = review != null;
        if (pending) discardReview();
        switch (client.view().state()) {
            case STARTING -> client.stop();
            case ACTIVE -> client.pause();
            default -> { return pending; }
        }
        return true;
    }

    void key(String key) {
        if ("ESCAPE".equals(key)) {
            if (review != null) discardReview();
            else close();
        } else if (review == null) captions.key(key);
    }

    void scroll(double offset) {
        if (review == null) captions.key(offset > 0 ? "UP" : "DOWN");
    }

    private static boolean editable(State state) {
        return switch (state) {
            case SCANNING, STARTING, ACTIVE, STOPPING, UNSUPPORTED -> false;
            default -> true;
        };
    }

    private static String action(View view) {
        if (!editable(view.state()) || view.input() < 0 || view.output() < 0) return "";
        return switch (view.state()) {
            case PAUSED -> "resume";
            case DISCONNECTED, FAILED, INPUT_ERROR, OUTPUT_ERROR -> "reconnect";
            default -> "start";
        };
    }

    private record Review(State state, int input, String microphone, int output, String speakers) {
        @Override public String toString() { return "Voice call review"; }

        static Review read(View view) {
            return new Review(view.state(), view.input(), view.inputs().get(view.input()),
                    view.output(), view.outputs().get(view.output()));
        }

        boolean matches(View view) {
            return state == view.state() && input == view.input() && output == view.output()
                    && microphone.equals(view.inputs().get(input)) && speakers.equals(view.outputs().get(output));
        }
    }

    boolean enteringKey() { return key != null; }
    int scope() { return key == null ? 0 : key.scope; }

    void type(String text) {
        if (key == null) return;
        key.type(text);
        warning = null;
    }

    void key(int code, int mods) {
        if (key == null) return;
        if (code == GLFW_KEY_ESCAPE && (mods & GLFW_MOD_ALT) == 0) discardReview();
        else {
            key.key(code, mods);
            warning = null;
        }
    }

    private void discardReview() {
        if (key != null) key.close();
        if (grant != null) grant.close();
        key = null;
        grant = null;
        review = null;
        warning = null;
    }

    private void acceptKey(boolean useEnvironment) {
        if (useEnvironment) {
            grant = environment.get();
            if (grant == null) warning = "realtime.noEnvironment";
        } else if (key.error() == StudioSecretField.Error.NONE) {
            char[] input = key.copy();
            try {
                grant = RealtimeAccount.captureChars(input);
            } finally {
                Arrays.fill(input, '\0');
            }
            if (grant == null) warning = "realtime.invalidKey";
        }
        if (grant != null) {
            fromEnvironment = useEnvironment;
            key.close();
            key = null;
        }
    }

    private void confirm(View view) {
        if (review.state() == State.PAUSED) {
            discardReview();
            client.resume();
            return;
        }
        if (grant == null || !grant.current()) {
            discardReview();
            warning = "realtime.state.REVOKED";
            return;
        }
        // Hand over exactly the credential selected for this confirmation. The client wipes it.
        var approved = grant;
        grant = null;
        callModel = approved.model();
        discardReview();
        if ("reconnect".equals(action(view))) client.reconnect(approved);
        else client.start(approved);
    }

    void press(String id) {
        if ("realtime_close".equals(id)) {
            close();
            return;
        }
        var view = client.view();
        warning = null;
        if (review != null) {
            if ("realtime_cancel".equals(id)) discardReview();
            else if (!review.matches(view)) {
                discardReview();
                warning = "realtime.changed";
            } else if (key != null) {
                switch (id) {
                    case "realtime_key" -> key.end();
                    case "realtime_use_key" -> acceptKey(false);
                    case "realtime_env" -> acceptKey(true);
                }
            } else if ("realtime_allow".equals(id)) confirm(view);
            return;
        }
        switch (id) {
            case "realtime_latest" -> captions.key("END");
            case "realtime_pause" -> { if (view.state() == State.ACTIVE) client.pause(); }
            case "realtime_stop" -> client.stop();
            case "realtime_refresh" -> { if (editable(view.state())) client.refreshDevices(); }
            case "realtime_input_prev", "realtime_input_next" -> {
                if (editable(view.state()) && !view.inputs().isEmpty())
                    client.selectInput(next(id, view.input(), view.inputs().size()));
            }
            case "realtime_output_prev", "realtime_output_next" -> {
                if (editable(view.state()) && !view.outputs().isEmpty())
                    client.selectOutput(next(id, view.output(), view.outputs().size()));
            }
            case "realtime_start", "realtime_resume", "realtime_reconnect" -> {
                if (!id.equals("realtime_" + action(view))) return;
                review = Review.read(view);
                if (view.state() != State.PAUSED) key = new StudioSecretField();
            }
        }
    }

    private static int next(String id, int current, int count) {
        if (current < 0) return id.endsWith("_prev") ? count - 1 : 0;
        return Math.floorMod(current + (id.endsWith("_prev") ? -1 : 1), count);
    }

    void paint(StudioCanvas c) {
        View view = client.view();
        revision = view.revision();
        State state = view.state();
        if (review != null && !review.matches(view)) {
            boolean changed = review.state() == state;
            discardReview();
            if (changed) warning = "realtime.changed";
        }
        boolean edit = review == null && editable(state);
        boolean inCall = state == State.ACTIVE || state == State.PAUSED || state == State.STARTING;
        sheet(c, state, inCall);
        c.title(c.tr("realtime.devices"), 72, 174, 25, INK);
        if (edit) c.button("realtime_refresh", c.tr("realtime.refresh"), 640, 140, 196, 42, false, true);
        device(c, "input", 195, view.inputs(), view.input(), edit);
        device(c, "output", 250, view.outputs(), view.output(), edit);
        notice(c, state);
        if (review != null) {
            if (key != null) credential(c);
            else consent(c);
            c.button("realtime_cancel", c.tr("realtime.cancel"), 624, 790, 212, 52, false, true);
            return;
        }
        captions.paint(c, view.captions());
        if (inCall) c.button("realtime_stop", c.tr("realtime.stop"), 72, 790, 212, 52, false, true);
        if (state == State.ACTIVE) c.button("realtime_pause", c.tr("realtime.pause"), 624, 790, 212, 52, true, true);
        else {
            String action = action(view);
            if (!action.isEmpty()) c.button("realtime_" + action, c.tr("realtime." + action),
                    624, 790, 212, 52, true, true);
        }
        if (!inCall) c.lines(c.tr("realtime.focus"), 72, 811, 506, 17, 2, MUTED);
    }

    private static void sheet(StudioCanvas c, State state, boolean inCall) {
        var g = c.g;
        g.setColor(new Color(4, 22, 16, 110));
        g.fillRoundRect(38, 38, 846, 843, 41, 41);
        g.setPaint(new GradientPaint(45, 150, new Color(0xfffcf3), 840, 864, new Color(0xf5e9d1)));
        g.fillRoundRect(32, 28, 846, 844, 38, 38);
        g.setPaint(new GradientPaint(64, 30, new Color(0x103631), 850, 138, new Color(0x27534a)));
        g.fillRoundRect(32, 28, 846, 98, 38, 38);
        g.fillRect(32, 77, 846, 49);
        g.setColor(RULE);
        g.drawLine(32, 126, 877, 126);
        g.drawRoundRect(32, 28, 846, 844, 38, 38);
        (state == State.ACTIVE ? StudioMood.LISTENING : StudioMood.CALM).paint(g, 66, 45, 64);
        c.title(c.tr("realtime.title"), 149, 75, 31, PAPER);
        c.text(c.tr("realtime.subtitle"), 149, 105, 17, FOIL);
        String mic = switch (state) {
            case ACTIVE -> "realtime.micOn";
            case STARTING -> "realtime.micStarting";
            default -> "realtime.micOff";
        };
        g.setColor(state == State.ACTIVE ? new Color(0x8aedc4) : FOIL);
        g.fillOval(401, 70, 14, 14);
        c.boundedText(c.tr(mic), 430, 84, 20, 204, PAPER);
        c.button("realtime_close", c.tr(inCall ? "realtime.endClose" : "realtime.close"),
                654, 53, 182, 48, false, true);
    }

    private static void device(StudioCanvas c, String key, int y, List<String> devices, int index, boolean edit) {
        c.text(c.tr("realtime." + key), 72, y + 30, 19, GOLD);
        c.g.setColor(new Color(0xede9da));
        c.g.fillRoundRect(216, y, 484, 44, 12, 12);
        String selection = index < 0 ? c.tr("realtime.unavailable")
                : (index + 1) + "/" + devices.size() + "    " + devices.get(index);
        c.boundedText(selection, 229, y + 29, 18, 458, index < 0 ? MUTED : INK);
        if (edit && devices.size() > (index < 0 ? 0 : 1)) {
            c.button("realtime_" + key + "_prev", "‹", 712, y, 56, 44, false, true);
            c.button("realtime_" + key + "_next", "›", 780, y, 56, 44, false, true);
        } else {
            c.disabledButton("‹", 712, y, 56, 44);
            c.disabledButton("›", 780, y, 56, 44);
        }
    }

    private void notice(StudioCanvas c, State state) {
        boolean alert = warning != null && key == null || review == null && switch (state) {
            case IDLE, ACTIVE, STARTING, PAUSED, STOPPING, SCANNING, CLOSED -> false;
            default -> true;
        };
        c.g.setColor(new Color(alert ? 0xf9e7d8 : 0xdce9df));
        c.g.fillRoundRect(70, 310, 768, 68, 14, 14);
        String text = c.tr(review != null ? "realtime.reviewHint"
                : warning != null ? warning : "realtime.state." + state.name());
        c.lines(text, 89, c.width(text, 18) < 720 ? 351 : 338, 730, 18, 2, alert ? ALERT : INK);
    }

    private void credential(StudioCanvas c) {
        c.title(c.tr("realtime.keyTitle"), 72, 418, 25, INK);
        c.lines(c.tr("realtime.keyIntro"), 72, 456, 764, 18, 2, INK);
        String error = warning != null ? warning : switch (key.error()) {
            case NONE -> null;
            case PASTE -> "realtime.pasteFailed";
            case INVALID, TOO_LONG -> "realtime.invalidKey";
        };
        key.paint(c, "realtime_key", 505, c.tr("realtime.keyPlaceholder"), error != null);
        c.boundedText(c.tr(error == null ? "realtime.keyHint" : error), 96, 600, 17,
                730, error == null ? MUTED : ALERT);
        c.button("realtime_env", c.tr("realtime.useEnvironment"), 72, 636, 253, 46, false, true);
        c.text("LAEVATEINN_REALTIME_API_KEY", 345, 666, 18, GOLD);
        c.lines(c.tr("realtime.keyLifetime"), 72, 726, 764, 18, 2, MUTED);
        c.button("realtime_use_key", c.tr("realtime.useKey"), 352, 790, 240, 52, true, true);
    }

    private void consent(StudioCanvas c) {
        boolean resume = review.state() == State.PAUSED;
        c.title(c.tr("realtime.review"), 72, 418, 25, INK);
        String source = resume ? "realtime.existingKey"
                : fromEnvironment ? "realtime.environmentKey" : "realtime.manualKey";
        c.boundedText(c.tr(source), 72, 460, 20, 764, GOLD);
        String model = resume ? callModel : grant.model();
        if (model != null) c.boundedText(c.tr("realtime.model") + "    " + model, 72, 494, 19, 764, GOLD);
        c.g.setColor(RULE);
        c.g.drawLine(72, 513, 836, 513);
        c.lines(c.tr("realtime.media"), 72, 551, 764, 19, 3, INK);
        c.lines(c.tr("realtime.usage"), 72, 629, 764, 19, 3, INK);
        c.lines(c.tr(resume ? "realtime.sameSession" : "realtime.newSession"), 72, 723, 764, 19, 2, MUTED);
        // Each approval step uses a different target to avoid granting access on a double click.
        c.button("realtime_allow", c.tr(resume ? "realtime.allowResume" : "realtime.allow"),
                72, 790, 260, 52, true, true);
    }
}
