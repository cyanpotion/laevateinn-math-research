package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

/** Keep routing IDs in the inbox. Only use titles already loaded for this collection on the game thread. */
final class StudioQuestionSource {
    private StudioQuestionSource() {}

    static String title(ResearchSession room, PaperStore store, String source, int thread) {
        if (store == null) {
            if (thread < 0) return "";
            return room.chat.dialogue.threads().stream()
                    .filter(item -> item.id() == thread && !item.temporary() && !item.draftOnly())
                    .map(StudioDialogue.ThreadInfo::title).filter(StudioDialogue::safe).findFirst().orElse("");
        }
        if (room.notebook == null || room.notebook.store() != store) return "";
        var paper = room.paper != null && room.paper.id().equals(source) ? room.paper
                : room.papers.stream().filter(p -> p.id().equals(source)).findFirst().orElse(null);
        if (paper == null) return "";
        String title = room.displayTitle(paper).strip();
        return title.equals(source) || !StudioDialogue.safe(title) ? "" : title;
    }

    static String label(StudioLanguage language, StudioQuestionScope scope, int edition, String title) {
        var texts = language.texts();
        String context = switch (scope) {
            case CHAT -> texts.get("questions.source.chat");
            case RESEARCH -> texts.get("questions.source.research");
            case DISCUSSION -> texts.get("questions.source.discussion");
            case SUBMISSION -> texts.get("questions.source.submission");
            case PREPRINT -> texts.get("questions.source.preprint");
        };
        if (edition > 0) context += " · " + texts.format("deskLog.edition", "edition", edition);
        return title.isBlank() ? context : context + " · " + title;
    }
}
