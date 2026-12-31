package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/** A live coordinator grant. Only the local source can turn a group ID into document snapshots. */
final class InstructionAttachments {
    static final String NAME = "read_research_attachment";
    private final ResearchTools.InstructionSource files;
    private final BooleanSupplier active;
    private final AttachmentPages pages = new AttachmentPages(this::verify, null);
    private record Directory(UUID group, int index, String title, String digest, int offset) { }
    private final ConcurrentHashMap<String, Directory> directories = new ConcurrentHashMap<>();

    InstructionAttachments(ResearchTools.InstructionSource files, BooleanSupplier active) {
        this.files = Objects.requireNonNull(files);
        this.active = Objects.requireNonNull(active);
    }

    private void verify() {
        try {
            if (active.getAsBoolean()) return;
        } catch (RuntimeException unavailable) {
            // No local authorization details may reach either transport.
        }
        throw new CancellationException("Research attachment permission unavailable");
    }

    private static UUID group(JsonNode value) {
        if (!value.isTextual()) return null;
        try {
            var id = UUID.fromString(value.textValue());
            return id.toString().equalsIgnoreCase(value.textValue()) ? id : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    ResearchTools.Output read(JsonNode args) throws InterruptedException {
        verify();
        UUID group = group(args.path("group"));
        var number = args.path("document");
        if (group == null || args.size() != 5 || !number.isIntegralNumber() || !number.canConvertToInt()
                || number.intValue() < 0 || !args.path("pages").isArray() || !args.path("format").isTextual()
                || !(args.path("cursor").isNull() || args.path("cursor").isTextual()))
            return new ResearchTools.Output("请填写本篇已提交的附件组 UUID、附件序号、页码数组、格式和续读位置。");
        List<ChatDocument> documents;
        try {
            documents = List.copyOf(files.load(group));
        } catch (InterruptedIOException interrupted) {
            throw new InterruptedException();
        } catch (CancellationException cancelled) {
            throw new CancellationException("Research attachment read cancelled");
        } catch (IOException | RuntimeException unavailable) {
            documents = List.of();
        }
        if (Thread.interrupted()) throw new InterruptedException();
        verify();
        if (documents.isEmpty()) return new ResearchTools.Output("当前无法读取该组附件，请核对本篇已提交的附件组。");
        var result = number.intValue() == 0 ? directory(args, documents, group) : pages.read(args, documents, group);
        verify();
        return result;
    }

    private ResearchTools.Output directory(JsonNode args, List<ChatDocument> documents, UUID group)
            throws InterruptedException {
        if (!args.path("pages").isEmpty() || !"auto".equals(args.path("format").textValue()))
            return new ResearchTools.Output("查看目录请用 document=0、pages=[]、format=auto、cursor=null。");
        int index = 0;
        int offset = 0;
        String cursor = args.path("cursor").textValue();
        if (cursor != null) {
            var position = directories.get(cursor);
            if (position == null || !group.equals(position.group()) || position.index() >= documents.size()
                    || !position.title().equals(documents.get(position.index()).title())
                    || !position.digest().equals(documents.get(position.index()).digest())
                    || !directories.remove(cursor, position))
                return new ResearchTools.Output("续读位置无效，请使用本轮返回的完整 next 参数。");
            index = position.index();
            offset = position.offset();
        }
        var batch = new ChatReadBatch();
        while (index < documents.size() && batch.hasRoom()) {
            if (Thread.interrupted()) throw new InterruptedException();
            var doc = documents.get(index);
            var entry = AttachmentPages.describe(index + 1, doc);
            offset = batch.fitText(entry, doc.title(), offset);
            entry.set("title", entry.remove("text"));
            batch.add(entry);
            if (offset != 0) break;
            index++;
        }
        if (index < documents.size()) {
            String token = UUID.randomUUID().toString();
            var next = documents.get(index);
            directories.put(token, new Directory(group, index, next.title(), next.digest(), offset));
            var notice = JsonNodeFactory.instance.objectNode().put("notice", "请用 next 续读附件目录。");
            notice.putObject("next").put("group", group.toString()).put("document", 0)
                    .put("format", "auto").put("cursor", token).putArray("pages");
            batch.add(notice);
        }
        return new ResearchTools.Output(batch.json());
    }
}
