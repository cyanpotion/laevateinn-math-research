package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;

/** Reuse concerns the current paper's registered originals only. It never creates a web receipt. */
final class RegisteredEvidence {
    static final String REFRESH = "本版资料不足以沿用，请查证新增或变更的文献、引用用途和估计依据后再交稿。";

    private RegisteredEvidence() {}

    static boolean canReuse(Context context, boolean initialAudit) throws IOException {
        int step = context.run().step();
        if (step != 3 && !(step == 6 && initialAudit) || context.run().gaps().contains(REFRESH)) return false;
        return available(context, null);
    }

    // Recheck after delivery. A new claim about an old work needs its own support. Changes
    // elsewhere in the proof do not invalidate identical cited sentences and bibliography rows.
    static boolean available(Context c, String proposed) throws IOException {
        if (c.edition() < 1) return false;
        c.ensureCurrent();
        try {
            var article = c.notebook().draft(c.id(), c.edition());
            if (article.isEmpty()) return false;
            String body = article.get().body();
            var current = ReferenceStageInventory.forRevision(body);
            if (current.origins().isEmpty()) return false;
            if (proposed != null && !proposed.equals(body)) {
                var next = ReferenceStageInventory.forRevision(proposed);
                if (!bibliography(current, body).equals(bibliography(next, proposed))
                        || !claims(current).equals(claims(next))) return false;
            }
            for (String origin : current.origins()) {
                if (SourceDesk.probe(c.notebook(), c.id(), c.edition(), c.profile(), origin)
                        != SourceDesk.Availability.READY) return false;
            }
        } catch (InterruptedIOException cancelled) {
            throw cancelled;
        } catch (IOException | SecurityException unavailable) {
            return false;
        }
        c.ensureCurrent();
        return true;
    }

    private static List<String> bibliography(ReferenceStageInventory index, String body) {
        String[] lines = body.split("\\R");
        return index.works().stream().map(work -> lines[index.sites().get(work.id()).line() - 1].strip()).toList();
    }

    private static List<String> claims(ReferenceStageInventory index) {
        return index.uses().stream().map(ReferenceStageInventory.Occurrence::text).toList();
    }
}
