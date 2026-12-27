package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.preferences.TopicPreferences;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;

/** Native consent binds one draw group to the exact selected registration and live authorization. */
final class StudioDraw {
    private final TopicDraw draw;

    private StudioDraw(TopicDraw draw) {
        this.draw = draw;
    }

    static StudioDraw prepare(Notebook notebook, Advisor advisor, Path profile, Path collection, int n, String focus, int attempts)
            throws IOException {
        Profile selected = advisor.profiles().stream().filter(Profile::selected).findFirst()
                .orElseThrow(() -> new IOException("请先选择已授权的账号。"));
        var identity = selected.identity().filter(account -> account.planEnabled() && !selected.usageLimited())
                .orElseThrow(() -> new IOException("请先核对账号授权和用量。"));
        var owner = selected.id();
        var weights = new TopicPreferences(profile).weights();
        return new StudioDraw(new TopicDraw(notebook.topics(), owner, collection, n, focus, weights,
                () -> notebook.store().list().stream().map(Paper::title).toList(),
                () -> advisor.profiles().stream().anyMatch(account -> account.selected() && !account.usageLimited()
                        && owner.equals(account.id()) && account.identity().orElse(null) == identity),
                request -> advisor.draw(owner, request, ignored -> { }), attempts));
    }

    String preview() { return draw.preview(); }

    TopicDraw.Result run(String approved, Consumer<String> progress) throws IOException {
        return draw.run(approved, progress);
    }
}
