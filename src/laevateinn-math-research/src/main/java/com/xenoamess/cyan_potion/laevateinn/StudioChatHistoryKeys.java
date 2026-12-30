package com.xenoamess.cyan_potion.laevateinn;

import java.util.List;

import static org.lwjgl.glfw.GLFW.*;

/** Browsing the list leaves the active conversation and its draft untouched. */
final class StudioChatHistoryKeys {
    static final int PAGE_SIZE = 8;
    private int focus;
    private int position;

    void reset() { focus = 0; }

    int focused(StudioDialogue dialogue) {
        var rows = dialogue.threads();
        if (rows.isEmpty()) return 0;
        return rows.get(index(rows, dialogue.current())).id();
    }

    boolean canDelete(StudioDialogue dialogue) {
        int current = dialogue.current();
        return focused(dialogue) == current && !dialogue.running(current);
    }

    boolean move(StudioDialogue dialogue, int key) {
        var rows = dialogue.threads();
        if (rows.isEmpty()) return false;
        int last = rows.size() - 1;
        int current = index(rows, dialogue.current());
        int next = switch (key) {
            case GLFW_KEY_UP -> Math.max(0, current - 1);
            case GLFW_KEY_DOWN -> Math.min(last, current + 1);
            case GLFW_KEY_PAGE_UP -> Math.max(0, current - PAGE_SIZE);
            case GLFW_KEY_PAGE_DOWN -> Math.min(last, current + PAGE_SIZE);
            case GLFW_KEY_HOME -> 0;
            case GLFW_KEY_END -> last;
            default -> -1;
        };
        if (next < 0) return false;
        position = next;
        focus = rows.get(next).id();
        return true;
    }

    int index(List<StudioDialogue.ThreadInfo> rows, int current) {
        // Reuse the row while browsing. A removal or insertion can move its stable ID.
        int target = focus == 0 ? current : focus;
        if (position < rows.size() && rows.get(position).id() == target) return position;
        int active = 0;
        for (int i = 0; i < rows.size(); i++) {
            int id = rows.get(i).id();
            if (id == target) {
                position = i;
                return i;
            }
            if (id == current) active = i;
        }
        position = active;
        return active;
    }
}
