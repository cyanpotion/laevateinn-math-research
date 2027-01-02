package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.provider.ResearchRoutes;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** Build the approved provider set once, before showing the research authorization. */
final class StudioProviders {
    private StudioProviders() { }

    record Manuscript(ResearchSession room, PaperStore store, String id, UUID owner)
            implements CodexResearchProvider.State {
        @Override public String toString() { return "Manuscript[local]"; }

        @Override public Path directory() throws IOException {
            return ProjectCodex.state(store.open(id).directory());
        }

        @Override public void followUp(UUID firstRequest, UUID request, UUID thread, UUID turn) {
            try {
                ProjectCodex.followUp(store.open(id).directory(), owner, firstRequest, request, thread, turn);
            } catch (IOException | RuntimeException unavailable) {
                notice("未能登记这次续聊与原生会话的对应关系，请按研究对话核对。");
            }
        }

        private void notice(String message) {
            room.accountUpdate(() -> {
                if (room.notebook.store() == store) room.conversation.view(room, id).notice = message;
            });
        }

        @Override public void archive(UUID firstRequest) {
            // A failed local copy must not turn a delivered request into a second model call.
            // The original stays under .local/threads. Export retries any unfinished transfer.
            boolean interrupted = Thread.interrupted();
            try {
                ProjectCodex.sync(store.open(id).directory(), owner, firstRequest);
            } catch (IOException | RuntimeException unavailable) {
                notice("本篇 Codex 记录尚未同步，导出时会再次核对。");
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    static ResearchRoutes research(ResearchSession room, UUID owner, Path profile, String paper,
                                   StudioExecution.Mode mode) throws StudioConsent.Unavailable {
        return switch (room.execution.requireAvailable(mode)) {
            case DIRECT -> new ResearchRoutes(List.of(new ResponsesResearchProvider(room.advisor, owner, profile,
                    room.questions.direct(room, owner, room.questions.receive(room, owner, paper, room.notebook.store())))));
            case CODEX -> {
                if (!room.codex.installed()) {
                    throw new StudioConsent.Unavailable("本篇需要原版 Codex。请到研究设置检查安装，未发送。");
                }
                // A queued paper may not exist until its first dispatch. Bind the collection now,
                // and resolve the paper by ID on the worker, never via the currently selected tab.
                var archive = new Manuscript(room, room.notebook.store(), paper, owner);
                yield new ResearchRoutes(List.of(new CodexResearchProvider(room.advisor, owner, room.codex,
                        archive, room.network, true)));
            }
        };
    }
}
