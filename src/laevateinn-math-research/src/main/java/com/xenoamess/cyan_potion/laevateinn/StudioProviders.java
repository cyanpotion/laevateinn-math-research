package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** Build the approved provider set once, before showing the research authorization. */
final class StudioProviders {
    private StudioProviders() { }

    static ResearchRoutes research(ResearchSession room, UUID owner, Path profile, String paper,
                                   StudioExecution.Mode mode) throws StudioConsent.Unavailable {
        return switch (room.execution.requireAvailable(mode)) {
            case DIRECT -> new ResearchRoutes(List.of(new ResponsesResearchProvider(room.advisor, owner, profile)));
            case CODEX -> {
                if (!room.codex.installed()) {
                    throw new StudioConsent.Unavailable("本篇需要原版 Codex。请到研究设置检查安装，未发送。");
                }
                yield new ResearchRoutes(List.of(new CodexResearchProvider(room.advisor, owner, room.codex,
                        profile.resolve("research-runs").resolve(paper), room.network, true)));
            }
        };
    }
}
