package com.xenoamess.cyan_potion.laevateinn.window;

import com.xenoamess.cyan_potion.base.GameManager;
import com.xenoamess.cyan_potion.base.render.OffscreenJava2D;
import com.xenoamess.cyan_potion.laevateinn.ResearchSession;
import com.xenoamess.cyan_potion.mcp.AutomationBridge;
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
     *             Windows launchers may append -base64 to each path option and pass Base64 of UTF-8.
     * @throws Exception if startup, saving or session publication fails
     */
    public static void main(String[] args) throws Exception {
        Options options = Options.parse(args);
        Path home = options.home().toAbsolutePath().normalize();
        Path profile = options.profile().toAbsolutePath().normalize();
        if (options.session() != null) AutomationBridge.validateSessionFile(options.session());
        OffscreenJava2D.configureWindowsPipeline();
        try (var _ = DesktopPaths.open(home, profile, options.session());
             var session = new ResearchSession(home, profile, !options.headless())) {
            if (options.headless()) {
                try (var bridge = new AutomationBridge(session, options.session(), 0)) {
                    while (!session.quitting() && !Thread.currentThread().isInterrupted()) {
                        bridge.drain();
                        if (!session.quitting()) session.tick();
                        Thread.sleep(16);
                    }
                }
            } else {
                var manager = new Desktop(session, options.session());
                manager.getDataCenter().setAsyncJamepad(true);
                manager.startup();
            }
        }
    }

    // The engine creates ResearchScene reflectively with just the window as its constructor argument.
    static final class Desktop extends GameManager {
        final ResearchSession session;
        final Path sessionFile;

        Desktop(ResearchSession session, Path sessionFile) {
            super(Map.of("SettingFilePath", "settings/LaevateinnSettings.x8l"));
            this.session = session;
            this.sessionFile = sessionFile;
        }
    }

    record Options(Path home, Path profile, Path session, boolean headless) {
        static Options parse(String... args) {
            Path home = null;
            Path profile = null;
            Path session = null;
            boolean headless = false;
            for (int i = 0; i < args.length; i++) {
                String option = args[i];
                boolean encoded = option.equals("--home-base64") || option.equals("--profile-base64")
                        || option.equals("--session-base64");
                if (encoded) option = option.substring(0, option.length() - "-base64".length());
                switch (option) {
                    case "--headless" -> headless = true;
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
            if (headless && session == null) throw new IllegalArgumentException("--headless requires --session");
            if (session != null) {
                if (home == null || profile == null) {
                    throw new IllegalArgumentException("--session requires isolated --home and --profile paths");
                }
                DesktopPaths.checkOptions(home, profile, session);
            }
            if (home == null) home = DesktopPaths.DEFAULT_HOME;
            if (profile == null) profile = DesktopPaths.defaultProfile();
            return new Options(home, profile, session, headless);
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
