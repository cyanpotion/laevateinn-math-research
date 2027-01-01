package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.base.GameManager;
import com.xenoamess.cyan_potion.base.audio.AudioManager;
import com.xenoamess.cyan_potion.base.render.OffscreenJava2D;
import com.xenoamess.cyan_potion.laevateinn.ResearchSession;
import com.xenoamess.cyan_potion.laevateinn.StudioPrologue;
import com.xenoamess.cyan_potion.mcp.AutomationBridge;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;

/** Desktop entry point and opt-in headless automation host. */
public final class MathematicalDays {
    private MathematicalDays() { }

    /**
     * Starts the research room on the calling thread. Only an explicit session path enables automation.
     *
     * @param args optional --home, --profile, --session paths and --headless flag.
     *             A session requires separate home and profile folders inside its parent directory.
     *             An interactive launcher using a custom profile can opt in to --reopen.
     *             Windows launchers may append -base64 to each path option and pass Base64 of UTF-8.
     * @throws Exception if startup, saving or session publication fails
     */
    public static void main(String[] args) throws Exception {
        Options options = Options.parse(args);
        Path home = options.home().toAbsolutePath().normalize();
        Path profile = options.profile().toAbsolutePath().normalize();
        if (options.session() != null) AutomationBridge.validateSessionFile(options.session());
        try (var _ = DesktopPaths.open(home, profile, options.session());
             var reopen = DesktopReopen.open(home, profile, options.desktopSession())) {
            if (reopen.secondary()) return;
            OffscreenJava2D.configureWindowsPipeline();
            try (var session = options.openSession()) {
                if (options.session() == null) session.startLeanReleaseCheck();
                if (options.headless()) {
                    session.useSystemLanguage();
                    try (var bridge = new AutomationBridge(session, options.session(), 0)) {
                        while (!session.quitting() && !Thread.currentThread().isInterrupted()) {
                            bridge.drain();
                            if (!session.quitting()) session.tick();
                            Thread.sleep(16);
                        }
                    }
                } else {
                    var manager = new Desktop(session, options.session(), reopen);
                    manager.getDataCenter().setAsyncJamepad(true);
                    manager.startup();
                }
            }
        }
    }

    // StudioMusic uses Java Sound independently. OpenAL cleans up a failed device before throwing.
    static void startOptionalAudio(Runnable start) {
        try {
            start.run();
        } catch (IllegalStateException unavailable) {
            System.getLogger(MathematicalDays.class.getName()).log(System.Logger.Level.WARNING,
                    "OpenAL unavailable. Continuing with the room's Java Sound player.", unavailable);
        }
    }

    // The engine creates ResearchScene reflectively with just the window as its constructor argument.
    static final class Desktop extends GameManager {
        final ResearchSession session;
        final Path sessionFile;
        final DesktopReopen reopen;

        private final AudioManager audio = new AudioManager(this) {
            @Override public synchronized void init() { startOptionalAudio(super::init); }
        };

        @Override public AudioManager getAudioManager() { return audio; }

        Desktop(ResearchSession session, Path sessionFile, DesktopReopen reopen) {
            super(Map.of("SettingFilePath", "settings/LaevateinnSettings.x8l"));
            this.session = session;
            this.sessionFile = sessionFile;
            this.reopen = reopen;
        }
    }

    record Options(Path home, Path profile, Path session, boolean headless, String desktopSession, boolean steamCloud) {
        ResearchSession openSession() throws IOException {
            // Both windowed and headless automation start in the room. New local players see the introduction.
            Path game = home.toAbsolutePath().normalize();
            Path player = profile.toAbsolutePath().normalize();
            if (steamCloud) return StudioPrologue.openDesktop(game, player, player.resolveSibling("LaevateinnPapers"));
            return session == null ? StudioPrologue.openDesktop(game, player)
                    : new ResearchSession(game, player, !headless);
        }

        static Options parse(String... args) {
            Path home = null;
            Path profile = null;
            Path session = null;
            boolean headless = false;
            boolean reopen = false;
            boolean steamCloud = false;
            for (int i = 0; i < args.length; i++) {
                String option = args[i];
                boolean encoded = option.equals("--home-base64") || option.equals("--profile-base64")
                        || option.equals("--session-base64");
                if (encoded) option = option.substring(0, option.length() - "-base64".length());
                switch (option) {
                    case "--headless" -> headless = true;
                    case "--reopen" -> reopen = true;
                    case "--steam-cloud" -> steamCloud = true;
                    case "--home", "--profile", "--session" -> {
                        if (++i == args.length || args[i].isBlank() || args[i].startsWith("--")) {
                            throw new IllegalArgumentException(option + " requires a path");
                        }
                        String value = encoded ? decodePath(args[i]) : args[i];
                        if (value.isBlank()) throw new IllegalArgumentException(option + " requires a path");
                        Path path = Path.of(value);
                        if (option.equals("--home")) home = path;
                        else if (option.equals("--profile")) profile = path;
                        else session = path;
                    }
                    default -> throw new IllegalArgumentException("Unknown option " + option);
                }
            }
            if (steamCloud) {
                if (profile != null || session != null || reopen) {
                    throw new IllegalArgumentException("--steam-cloud requires the Steam desktop profile");
                }
                profile = DesktopPaths.steamProfile();
            }
            if (headless && session == null) throw new IllegalArgumentException("--headless requires --session");
            if (reopen && (home == null || profile == null || session != null)) {
                throw new IllegalArgumentException("--reopen requires interactive --home and --profile");
            }
            if (session != null) {
                if (home == null || profile == null) {
                    throw new IllegalArgumentException("--session requires isolated --home and --profile paths");
                }
                DesktopPaths.checkOptions(home, profile, session);
            }
            if (home == null) home = DesktopPaths.DEFAULT_HOME;
            if (profile == null) profile = DesktopPaths.defaultProfile();
            // Without explicit opt-in a custom profile must never inherit a launcher session.
            String desktopSession = null;
            if (reopen || args.length == (steamCloud ? 3 : 2) && args[0].equals("--home-base64")) {
                String id = System.getProperty("laevateinn.desktop.session", "");
                if (id.matches("[0-9]{1,10}") && Long.parseLong(id) <= Integer.MAX_VALUE) desktopSession = id;
            }
            if (reopen && desktopSession == null) {
                throw new IllegalArgumentException("--reopen requires a numeric laevateinn.desktop.session");
            }
            return new Options(home, profile, session, headless, desktopSession, steamCloud);
        }

        private static String decodePath(String value) {
            try {
                byte[] bytes = Base64.getDecoder().decode(value);
                return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            } catch (CharacterCodingException | IllegalArgumentException malformed) {
                throw new IllegalArgumentException("Expected a Base64-encoded UTF-8 path");
            }
        }
    }
}
