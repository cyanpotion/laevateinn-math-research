package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Inventory;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** A read-only index over the current cards, including unclaimed candidates. */
final class StudioDeck {
    static final int PAGE_SIZE = 6;
    enum Tab {
        ALL("全部"), POOL("已入池"), PENDING("待核"), F("F 废牌"), TRASH("垃圾桶");
        final String label;
        Tab(String label) { this.label = label; }
    }
    record Row(Card card, String status, boolean selected) {}
    private final Map<Tab, Integer> totals = new EnumMap<>(Tab.class);
    private final Map<String, Tab> categories = new HashMap<>();
    private Inventory inventory;
    private List<Card> cards = List.of();
    private String selection;
    private StudioTopicFilter filter;
    private Tab tab;
    private int page;

    void open(Inventory inventory, String selectedId, StudioTopicFilter filter) {
        selection = selectedId;
        this.filter = filter;
        tab = Tab.ALL;
        page = 0;
        refresh(inventory);
    }

    void refresh(Inventory pool) {
        inventory = pool;
        var all = new ArrayList<>(pool.cards().reversed());
        categories.clear();
        for (var card : all) categories.put(card.id(), card.trashed() ? Tab.TRASH : Tab.POOL);
        // Inventory omits reclaimed cards and earlier copies of the same unclaimed candidate.
        for (var card : pool.discards()) {
            categories.put(card.id(), card.pendingReview() ? Tab.PENDING : Tab.F);
            all.add(card);
        }
        if (tab == Tab.PENDING && !hasPending()) tab = Tab.ALL;
        var filtered = filter.filter(all, pool.batches());
        totals.clear();
        totals.put(Tab.ALL, filtered.size());
        for (var card : filtered) totals.merge(categories.get(card.id()), 1, Integer::sum);
        cards = tab == Tab.ALL ? filtered : filtered.stream().filter(c -> category(c) == tab).toList();
        move(0);
    }

    boolean hasPending() { return categories.containsValue(Tab.PENDING); }

    void nextTab() {
        var tabs = Tab.values();
        Tab next = tabs[(tab.ordinal() + 1) % tabs.length];
        select(next == Tab.PENDING && !hasPending() ? Tab.F : next);
    }

    void select(Tab next) {
        tab = next;
        page = 0;
        refresh(inventory);
    }

    void filter(StudioTopicFilter next) {
        filter = next;
        select(tab);
    }

    void move(int delta) { page = Math.clamp((long) page + delta, 0, pages() - 1); }
    int count() { return cards.size(); }
    int page() { return page; }
    int pages() { return Math.max(1, Math.ceilDiv(cards.size(), PAGE_SIZE)); }
    int total(Tab group) { return totals.getOrDefault(group, 0); }
    Tab tab() { return tab; }
    Tab category(Card card) { return categories.get(card.id()); }
    boolean filtered() { return filter.active(); }
    String template() { return filter.template(); }
    void mark(Card card) { selection = card.id(); }

    /** Include all pages of this filtered tab, but only cards in the player's pool. */
    Stream<Card> poolMatches() {
        return switch (tab) {
            case ALL -> cards.stream().filter(c -> category(c) == Tab.POOL);
            case POOL -> cards.stream();
            case PENDING, F, TRASH -> Stream.empty();
        };
    }

    List<Row> rows() {
        int first = page * PAGE_SIZE;
        return cards.subList(first, first + Math.min(PAGE_SIZE, cards.size() - first)).stream()
                .map(c -> new Row(c, status(c), c.id().equals(selection))).toList();
    }

    private String status(Card card) {
        return switch (category(card)) {
            case POOL -> card.started() ? "已开题" : switch (card.grade()) {
                case "冻结" -> "已冻结";
                case "F" -> "已捞回";
                default -> "未开题";
            };
            case PENDING -> "待核";
            case F -> "未入池";
            case TRASH -> "垃圾桶";
            case ALL -> throw new IllegalStateException();
        };
    }
}
