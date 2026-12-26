package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Native confirmation for one transmission. The local index remembers only scope and registration IDs. */
final class StudioConsent {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern SCOPE = Pattern.compile("[A-Za-z0-9_-]{1,96}");
    private final Path file;
    private long ticket;

    StudioConsent(Path profile) {
        file = profile.toAbsolutePath().normalize().resolve("send-accounts.json");
    }

    void request(ResearchSession s, String scope, String dialogTitle, String payload, ResearchSession.Edit onApproved)
            throws IOException {
        request(s.advisor::profiles, s::edit, text -> s.message = text, scope, dialogTitle, payload, onApproved);
    }

    @FunctionalInterface
    interface Dialog {
        void show(String title, String initial, ResearchSession.Edit accepted);
    }

    void request(Supplier<List<Profile>> accounts, Dialog dialog, Consumer<String> status, String scope,
                 String dialogTitle, String payload, ResearchSession.Edit onApproved) throws IOException {
        long preview = ++ticket;
        if (scope == null || !SCOPE.matcher(scope).matches()) throw new IOException("发送范围无效。");
        Profile selected = current(accounts);
        if (selected == null) {
            status.accept("请先选择已授权且未暂停的 ChatGPT 账号。");
            return;
        }
        UUID owner = selected.id();
        String alias = selected.alias();
        String previous = read().path(scope).textValue();
        dialog.show("账号「" + alias + "」 · " + dialogTitle, payload, approved -> {
            if (ticket != preview) return;
            long confirmation = ++ticket;
            if (!unchanged(accounts, owner, status)) return;
            boolean topics = scope.equals("topics");
            if (approved.isBlank() || topics && !payload.equals(approved)) {
                status.accept("内容为空或选题清单已改动，请重新预览。未发送。");
                return;
            }
            ResearchSession.Edit submit = value -> {
                if (ticket != confirmation) return;
                ticket++;
                if (!unchanged(accounts, owner, status)) return;
                if (!remember(scope, previous, owner)) {
                    status.accept("此范围的账号关联已变化，请重新预览。未发送。");
                    return;
                }
                if (unchanged(accounts, owner, status)) onApproved.accept(value);
            };
            if (previous == null || previous.equals(owner.toString())) {
                submit.accept(approved);
                return;
            }
            String range = topics ? "选题记录" : "这篇论文";
            String notice = range + "上次使用了其他账号。\n\n确认后将改用「" + alias
                    + "」发送上一步核对的内容及所列公共规范，并更新本机账号关联。"
                    + "之后每次发送仍需确认。\n\n取消将保留原关联，不发送本次资料。";
            dialog.show("确认改用新账号发送", notice, answer -> {
                if (ticket != confirmation) return;
                if (notice.equals(answer)) {
                    submit.accept(approved);
                } else {
                    ticket++;
                    status.accept("确认说明已修改，未发送。");
                }
            });
        });
    }

    private static Profile current(Supplier<List<Profile>> accounts) {
        return accounts.get().stream().filter(p -> p.selected() && !p.usageLimited()
                && p.identity().isPresent() && p.identity().get().planEnabled()).findFirst().orElse(null);
    }

    private static boolean unchanged(Supplier<List<Profile>> accounts, UUID expected, Consumer<String> status) {
        Profile current = current(accounts);
        if (current != null && expected.equals(current.id())) return true;
        status.accept("当前账号或授权状态已变化，请重新预览。未发送。");
        return false;
    }

    private ObjectNode read() throws IOException {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return JSON.createObjectNode();
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !(JSON.readTree(file.toFile()) instanceof ObjectNode index)) throw new IOException();
            for (var item : index.properties()) {
                String id = item.getValue().textValue();
                if (!SCOPE.matcher(item.getKey()).matches() || id == null || !UUID.fromString(id).toString().equals(id)) {
                    throw new IOException();
                }
            }
            return index;
        } catch (IOException | IllegalArgumentException error) {
            throw new IOException("无法核对本机账号关联，未发送。");
        }
    }

    private boolean remember(String scope, String expected, UUID owner) throws IOException {
        ObjectNode index = read();
        if (!Objects.equals(index.path(scope).textValue(), expected)) return false;
        if (owner.toString().equals(expected)) return true;
        Path staged = Files.createTempFile(file.getParent(), "send-accounts-", ".tmp");
        try {
            JSON.writeValue(staged.toFile(), index.put(scope, owner.toString()));
            Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
