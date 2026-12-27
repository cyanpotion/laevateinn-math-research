package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.preferences.TopicPreferences;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;

/** Native consent binds one draw group to the exact selected registration and live authorization. */
final class StudioDraw {
    private final TopicDraw draw;
    private final Advisor.Choice model;

    private StudioDraw(TopicDraw draw, Advisor.Choice model) {
        this.draw = draw;
        this.model = model;
    }

    static StudioDraw prepare(ResearchSession room, Path profile, int n, String focus, int attempts) throws IOException {
        Notebook notebook = room.notebook;
        Advisor advisor = room.advisor;
        Path collection = room.collection;
        if (advisor.refreshUsagePause()) throw new IOException(advisor.usageHint());
        var models = room.models.snapshot(room, "", 0);
        var choice = models.choice(0);
        Profile selected = advisor.profiles().stream().filter(Profile::selected).filter(Profile::availableForNewTask).findFirst()
                .orElseThrow(() -> new IOException("请先在账号管理中启用已授权的账号。"));
        var identity = selected.identity().filter(account -> account.planEnabled() && !selected.usageLimited())
                .orElseThrow(() -> new IOException("请先核对账号授权和用量。"));
        var owner = selected.id();
        var weights = new TopicPreferences(profile).weights();
        return new StudioDraw(new TopicDraw(notebook.topics(), owner, collection, n, focus, weights,
                notebook.topicShelf(),
                () -> models.valid(room) && usageAvailable(advisor)
                        && advisor.profiles().stream().anyMatch(account -> account.selected() && !account.usageLimited()
                        && owner.equals(account.id()) && account.identity().orElse(null) == identity),
                (request, digest) -> advisor.draw(owner, request, ignored -> { }, choice, digest), attempts), choice);
    }

    // Another window can pause this account after the preview or between deficit searches.
    private static boolean usageAvailable(Advisor advisor) {
        try {
            return !advisor.refreshUsagePause();
        } catch (Advisor.Notice unavailable) {
            return false;
        }
    }

    String description() {
        return model.slug() + " · " + model.effort() + (draw.usesPrivateRules() ? " · 私人规范已核准摘录" : " · 内置公共规范");
    }

    String preview() { return draw.preview(); }

    TopicDraw.Result run(String approved, Consumer<String> progress) throws IOException {
        return draw.run(approved, progress);
    }
}
