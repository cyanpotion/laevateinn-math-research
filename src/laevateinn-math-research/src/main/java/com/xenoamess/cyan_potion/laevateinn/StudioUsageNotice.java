package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;

/** Acknowledgement of the usage notice only. Never a credential or a grant to share a paper. */
final class StudioUsageNotice {
    private static final String FILE = "openai-usage.txt";
    private static final byte[] SEEN = { '1' };

    private StudioUsageNotice() {}

    static boolean known(Path profile) {
        try {
            return Arrays.equals(SEEN, ProfileFiles.read(profile, "studio", FILE, 8).orElse(null));
        } catch (IOException | SecurityException unreadable) {
            return false;
        }
    }

    static void remember(Path profile) throws IOException {
        ProfileFiles.write(profile, "studio", FILE, SEEN.clone());
    }
}
