package com.xenoamess.cyan_potion.laevateinn.window;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.base.GamePerformanceProbe;
import com.xenoamess.cyan_potion.base.GameWindow;
import com.xenoamess.cyan_potion.base.game_window_components.AbstractGameWindowComponent;
import com.xenoamess.cyan_potion.base.game_window_components.controllable_game_window_components.AbstractControllableGameWindowComponent;
import com.xenoamess.cyan_potion.base.io.input.keyboard.KeyboardEvent;
import com.xenoamess.cyan_potion.base.io.input.keyboard.TextEvent;
import com.xenoamess.cyan_potion.base.io.input.mouse.MouseScrollEvent;
import com.xenoamess.cyan_potion.base.render.Texture;
import com.xenoamess.cyan_potion.base.visual.Picture;
import com.xenoamess.cyan_potion.laevateinn.ResearchSession;
import com.xenoamess.cyan_potion.mcp.AutomationBridge;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.IntBuffer;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import org.lwjgl.BufferUtils;
import org.lwjgl.glfw.GLFWWindowCloseCallbackI;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL11.*;

/** Renders the research room inside the engine and dispatches local input on the game thread. */
public final class ResearchScene extends AbstractControllableGameWindowComponent {
    private static final int WIDTH = 1440, HEIGHT = 900;
    private final ConcurrentLinkedQueue<Runnable> inputs = new ConcurrentLinkedQueue<>();
    private final TextEditor editor = new TextEditor(inputs::add);
    private final ResearchSession session;
    private final DesktopReopen reopen;
    private final AutomationBridge bridge;
    private final RoomTray tray;
    private final GLFWWindowCloseCallbackI previousClose, guardedClose;
    private final Texture texture;
    private final Picture picture = new Picture();
    private final IntBuffer pixels = BufferUtils.createIntBuffer(WIDTH * HEIGHT);
    private long uploadedRevision = Long.MIN_VALUE;

    /**
     * Attaches the shared controller and publishes the optional automation endpoint.
     *
     * @param window engine window with its current OpenGL context
     * @throws IOException if the requested automation endpoint cannot be opened
     */
    public ResearchScene(GameWindow window) throws IOException {
        super(window);
        init(0, 0, WIDTH, HEIGHT);
        glfwSetWindowTitle(window.getWindow(), "Mathematical Days with Dr. Lævateinn");
        glfwSetWindowAspectRatio(window.getWindow(), WIDTH, HEIGHT);
        var game = (MathematicalDays.Desktop) getGameManager();
        session = game.session;
        reopen = game.reopen;
        var callbacks = game.getCallbackManager();
        previousClose = callbacks.getWindowCloseCallback();
        var close = new CloseActions(exit -> editor.deferExit(session.researchInProgress(), exit),
                () -> previousClose.invoke(window.getWindow()));
        tray = new RoomTray(window, inputs::add, editor::editing, editor::reveal, close::requestExit);
        guardedClose = handle -> close.windowClose(game.sessionFile != null,
                () -> glfwSetWindowShouldClose(handle, false), () -> inputs.add(tray::park));
        texture = getResourceManager().fetchResource(Texture.class, Texture.STRING_PURE_COLOR,
                "laevateinn-room", "1,1,1,1");
        picture.setBindable(texture);
        picture.setLeftTopPosX(0);
        picture.setLeftTopPosY(0);
        picture.setWidth(WIDTH);
        picture.setHeight(HEIGHT);
        registerOnMouseButtonLeftDownCallback(event -> {
            input("ui_click", JSON.createObjectNode()
                    .put("x", (int) event.getMousePosX()).put("y", (int) event.getMousePosY()));
            return null;
        });
        registerOnMouseButtonLeftUpCallback(event -> {
            int x = (int) event.getMousePosX(), y = (int) event.getMousePosY();
            inputs.add(() -> session.nativeRelease(x, y));
            return null;
        });
        session.nativeAccountInput(window);
        var local = new LocalInput(session::textOpen, session::textScope, this::key, this::textInput,
                session::chatKey, session::chatText, session::chatWheel);
        registerOnMouseButtonRightDownCallback(event -> {
            local.key(GLFW_KEY_ESCAPE, GLFW_PRESS, 0);
            return null;
        });
        local.attach(this);
        session.nativeEditor(editor);
        session.nativeExit(close::requestExit);
        session.nativeCapture(() -> {
            if (!window.isFramebufferDrawable()) throw new IllegalStateException("Window framebuffer unavailable");
            return window.captureBackBuffer(true);
        });
        bridge = game.sessionFile == null ? null : new AutomationBridge(session, game.sessionFile, 0);
        callbacks.setWindowCloseCallback(guardedClose);
    }

    record CloseActions(Predicate<Runnable> deferExit, Runnable exit) {
        void requestExit() {
            if (!deferExit.test(exit)) exit.run();
        }

        void windowClose(boolean automation, Runnable cancelClose, Runnable park) {
            // GLFW sets this flag before calling us. Only an explicit exit may shut the engine down.
            cancelClose.run();
            if (automation) requestExit();
            else park.run();
        }
    }

    record LocalInput(BooleanSupplier textOpen, IntSupplier textScope, Consumer<String> roomKey,
                      Consumer<Runnable> enqueue, BiConsumer<Integer, Integer> edit, Consumer<String> insert,
                      DoubleConsumer scroll) {
        void attach(AbstractGameWindowComponent component) {
            component.registerProcessor(KeyboardEvent.class, event -> {
                key(event.getKey(), event.getAction(), event.getMods());
                return null;
            });
            // GameManager already assembles GLFW character callbacks into ordered TextEvents.
            component.registerProcessor(TextEvent.class, event -> {
                text(event);
                return null;
            });
            component.registerProcessor(MouseScrollEvent.class, event -> {
                wheel(event.getYoffset());
                return null;
            });
        }

        void key(int key, int action, int mods) {
            if (!textOpen.getAsBoolean()) {
                String name = action == GLFW_PRESS ? shortcut(key, mods) : null;
                if (name != null) roomKey.accept(name);
                return;
            }
            // Printable keys, including space, arrive as committed text. Never synthesize them
            // from key codes or repeat a send, clipboard command or dismissal.
            if (action != GLFW_PRESS && action != GLFW_REPEAT) return;
            boolean accepted = switch (key) {
                case GLFW_KEY_LEFT, GLFW_KEY_RIGHT, GLFW_KEY_UP, GLFW_KEY_DOWN, GLFW_KEY_HOME, GLFW_KEY_END,
                     GLFW_KEY_PAGE_UP, GLFW_KEY_PAGE_DOWN, GLFW_KEY_BACKSPACE, GLFW_KEY_DELETE -> true;
                case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER, GLFW_KEY_ESCAPE, GLFW_KEY_TAB, GLFW_KEY_INSERT ->
                        action == GLFW_PRESS && (mods & GLFW_MOD_ALT) == 0;
                case GLFW_KEY_A, GLFW_KEY_C, GLFW_KEY_V, GLFW_KEY_X, GLFW_KEY_Y, GLFW_KEY_Z ->
                        action == GLFW_PRESS && (mods & (GLFW_MOD_CONTROL | GLFW_MOD_SUPER)) != 0
                                && (mods & GLFW_MOD_ALT) == 0;
                default -> false;
            };
            if (!accepted) return;
            boolean historyKey = switch (key) {
                case GLFW_KEY_ESCAPE, GLFW_KEY_UP, GLFW_KEY_DOWN, GLFW_KEY_HOME, GLFW_KEY_END,
                     GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> true;
                default -> false;
            };
            queue(historyKey, () -> edit.accept(key, mods));
        }

        private void queue(boolean allowHistory, Runnable action) {
            // A click or Escape can expose another account field or draft in this same poll.
            int scope = textScope.getAsInt();
            if (scope == 0 && !allowHistory) return;
            enqueue.accept(() -> {
                if (textOpen.getAsBoolean() && scope == textScope.getAsInt()) action.run();
            });
        }

        void text(TextEvent event) {
            if (!textOpen.getAsBoolean()) return;
            queue(false, () -> {
                // Account fields reject the entire invalid line. Stripping separators could
                // otherwise turn two fragments into a valid sign-out confirmation.
                if (textScope.getAsInt() < 0) {
                    insert.accept(event.getContentString());
                    return;
                }
                // Keep the engine's committed text together so one undo restores the old selection.
                var committed = new StringBuilder();
                event.getContentString().codePoints().filter(TextEvent::isUnicodeScalarValue)
                        .filter(point -> !Character.isISOControl(point)).forEachOrdered(committed::appendCodePoint);
                if (!committed.isEmpty()) insert.accept(committed.toString());
            });
        }

        void wheel(double offset) {
            String name = wheelKey(offset);
            if (name == null) return;
            if (textOpen.getAsBoolean()) queue(false, () -> scroll.accept(offset));
            else roomKey.accept(name);
        }
    }

    static String shortcut(int key, int mods) {
        int chord = mods & (GLFW_MOD_CONTROL | GLFW_MOD_ALT | GLFW_MOD_SHIFT | GLFW_MOD_SUPER);
        if (chord == GLFW_MOD_ALT && key >= GLFW_KEY_1 && key <= GLFW_KEY_9) return "ALT+" + (key - GLFW_KEY_0);
        if (chord == GLFW_MOD_CONTROL && key == GLFW_KEY_V) return "CTRL+V";
        if (chord != 0) return null;
        if (key >= GLFW_KEY_F1 && key <= GLFW_KEY_F12) return "F" + (key - GLFW_KEY_F1 + 1);
        return switch (key) {
            case GLFW_KEY_TAB -> "TAB";
            case GLFW_KEY_ESCAPE -> "ESCAPE";
            case GLFW_KEY_SPACE -> "SPACE";
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> "ENTER";
            case GLFW_KEY_UP -> "UP";
            case GLFW_KEY_DOWN -> "DOWN";
            case GLFW_KEY_LEFT -> "LEFT";
            case GLFW_KEY_RIGHT -> "RIGHT";
            default -> null;
        };
    }

    static String wheelKey(double verticalOffset) {
        if (!Double.isFinite(verticalOffset) || verticalOffset == 0) return null;
        return verticalOffset > 0 ? "UP" : "DOWN";
    }

    private void key(String name) {
        input("ui_key", JSON.createObjectNode().put("key", name));
    }

    static boolean acceptsInput(boolean editing, boolean drawable, long displayed, long current) {
        return !editing && drawable && displayed != Long.MIN_VALUE && displayed == current;
    }

    static boolean roomFocused(boolean editing, int windowFocus) {
        return !editing && windowFocus == GLFW_TRUE;
    }

    private boolean acceptsInput() {
        return acceptsInput(editor.editing(), getGameWindow().isFramebufferDrawable(), uploadedRevision, session.revision());
    }

    private void textInput(Runnable edit) {
        if (!acceptsInput()) return;
        // One poll can commit multiple text and editing events. A prior edit advances the
        // revision but the remaining events may still belong to the same input field.
        inputs.add(() -> {
            if (editor.editing() || !getGameWindow().isFramebufferDrawable()) return;
            edit.run();
        });
    }

    private void input(String command, ObjectNode args) {
        // A dialog may close or an earlier action may change screens before the queue drains.
        if (!acceptsInput()) return;
        inputs.add(() -> {
            if (!acceptsInput()) return;
            var result = session.input(command, args);
            if (bridge != null) bridge.record(command, args, result);
            GamePerformanceProbe.mark(GamePerformanceProbe.Milestone.FIRST_INPUT);
        });
    }

    @Override public boolean update() {
        if (!super.update()) return false;
        GameWindow window = getGameWindow();
        Runnable input;
        while (getGameManager().isAlive() && !session.quitting() && (input = inputs.poll()) != null) {
            try {
                input.run();
            } catch (IllegalArgumentException | IllegalStateException | UncheckedIOException failure) {
                // The rejected action may contain manuscript text or a local path.
                System.err.println("研究室未能执行本次操作。");
            }
        }
        if (!getGameManager().isAlive()) return true;
        if (session.quitting()) {
            getGameManager().shutdown();
            return true;
        }
        if (reopen.poll()) tray.reopen();
        tray.update();
        boolean drawable = window.isFramebufferDrawable();
        boolean editing = editor.editing();
        boolean active = drawable && roomFocused(editing, glfwGetWindowAttrib(window.getWindow(), GLFW_FOCUSED));
        if (!active) session.cancelChatDrag();
        if (drawable) {
            if (!editing) session.hover((int) window.getMousePosX(), (int) window.getMousePosY());
        } else {
            uploadedRevision = Long.MIN_VALUE;
            if (bridge != null) bridge.drain();
        }
        // A visible room behind another app can keep its music but must not claim today's bells.
        boolean visible = bridge == null && drawable;
        session.audioVisible(visible, visible && active);
        session.tick();
        return true;
    }

    @Override public boolean draw() {
        if (bridge != null && bridge.drainBeforeDraw()) {
            getGameWindow().afterSceneDraw(frame -> bridge.drainAfterDraw(frame, session.revision()));
        }
        boolean allocated = texture.isInMemory() && texture.getWidth() == WIDTH && texture.getHeight() == HEIGHT;
        if (!allocated || uploadedRevision != session.revision()) {
            long started = GamePerformanceProbe.beginWork();
            try {
                BufferedImage image = session.render();
                if (image.getWidth() != WIDTH || image.getHeight() != HEIGHT) {
                    throw new IllegalStateException("Expected a 1440×900 research room frame");
                }
                copyArgb(image, pixels);
            } finally {
                GamePerformanceProbe.endWork(GamePerformanceProbe.Work.CANVAS_RENDER, started);
            }
            started = GamePerformanceProbe.beginWork();
            try {
                if (!allocated) {
                    texture.bake(WIDTH, HEIGHT, null);
                    // Smooth the document and small Chinese text when the desktop scales the logical canvas.
                    texture.bind(0);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                }
                texture.updateArgbPixels(pixels);
            } finally {
                GamePerformanceProbe.endWork(GamePerformanceProbe.Work.TEXTURE_UPLOAD, started);
            }
            uploadedRevision = session.revision();
        }
        picture.draw(getGameWindow());
        return true;
    }

    static void copyArgb(BufferedImage frame, IntBuffer target) {
        int w = frame.getWidth(), h = frame.getHeight();
        target.clear();
        if (frame.getType() == BufferedImage.TYPE_INT_ARGB
                && frame.getRaster().getDataBuffer() instanceof DataBufferInt data
                && data.getOffset() == 0 && data.getData().length == w * h) {
            target.put(data.getData());
        } else {
            target.put(frame.getRGB(0, 0, w, h, null, 0, w));
        }
        target.flip();
    }

    @Override public void close() {
        try {
            var callbacks = getGameManager().getCallbackManager();
            if (callbacks.getWindowCloseCallback() == guardedClose) callbacks.setWindowCloseCallback(previousClose);
            if (bridge != null) bridge.close();
        } finally {
            editor.close();
            tray.close();
            super.close();
        }
    }
}
