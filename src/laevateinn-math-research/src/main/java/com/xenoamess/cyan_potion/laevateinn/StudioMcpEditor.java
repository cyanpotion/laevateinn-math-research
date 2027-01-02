package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices.Entry;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** The first three rows have translated names. Each remaining stdio row is one literal argument. */
record StudioMcpEditor(boolean stdio, Entry original) {
    String template(StudioLanguage language) {
        String name = original == null ? "" : original.name();
        String endpoint = original == null ? "" : stdio ? original.command() : original.url();
        String hosts = original == null ? "" : String.join(", ", original.urlHosts().stream().sorted().toList());
        String rows = key(language, "name") + name + "\n"
                + key(language, stdio ? "command" : "url") + endpoint + "\n"
                + key(language, "hosts") + hosts;
        if (!stdio) return rows;
        return rows + "\n" + (original == null ? "" : String.join("\n", original.args()));
    }

    Entry parse(StudioLanguage language, String text) {
        var rows = text.lines().toList();
        if (rows.size() < 3 || !stdio && rows.size() != 3) throw new IllegalArgumentException();
        String name = field(language, "name", rows.get(0));
        String endpoint = field(language, stdio ? "command" : "url", rows.get(1));
        if (!name.matches("[A-Za-z0-9_-]+") || endpoint.isEmpty()) throw new IllegalArgumentException();
        var hosts = Arrays.stream(field(language, "hosts", rows.get(2)).split("[,，\\s]+"))
                .filter(host -> !host.isEmpty()).map(host -> host.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        var args = List.copyOf(rows.subList(3, rows.size()));
        String url = stdio ? "" : endpoint, command = stdio ? endpoint : "";
        // Saving a new destination never starts a local program or transfers an existing tool grant.
        boolean unchanged = original != null && original.name().equals(name) && original.url().equals(url)
                && original.command().equals(command) && original.args().equals(args);
        return new Entry(name, url, unchanged && original.enabled(), unchanged ? original.tools() : Set.of(),
                hosts, command, args);
    }

    private static String key(StudioLanguage language, String field) {
        return language.texts().get("ui.mcp." + field) + "=";
    }

    private static String field(StudioLanguage language, String key, String line) {
        String prefix = key(language, key);
        if (!line.startsWith(prefix)) throw new IllegalArgumentException();
        return line.substring(prefix.length()).strip();
    }
}
