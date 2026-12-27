package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** Build the approved provider set once, before showing the research authorization. */
final class StudioProviders {
    private StudioProviders() { }

    static ResearchRoutes research(ResearchSession room, UUID owner, Path profile, String paper) {
        var responses = new ResponsesResearchProvider(room.advisor, owner);
        if (!room.codex.installed()) return new ResearchRoutes(List.of(responses));
        var codex = new CodexResearchProvider(room.advisor, owner, room.codex,
                profile.resolve("research-runs").resolve(paper), room.network);
        return new ResearchRoutes(List.of(codex, responses));
    }
}
