package com.xenoamess.cyan_potion.laevateinn;

import java.util.List;

import static org.lwjgl.glfw.GLFW.*;

/** Browsing the list leaves the active conversation and its draft untouched. */
final class StudioChatHistoryKeys {
    private int focus;

    void reset() { focus = 0; }

    int focused(StudioDialogue dialogue) {
        var rows = dialogue.threads();
        if (rows.isEmpty()) return 0;
        return rows.get(index(rows, dialogue.current())).id();
    }

    boolean move(StudioDialogue dialogue, int key) {
        var rows = dialogue.threads();
        if (rows.isEmpty()) return false;
        int last = rows.size() - 1;
        int next = switch (key) {
            case GLFW_KEY_UP -> Math.max(0, index(rows, dialogue.current()) - 1);
            case GLFW_KEY_DOWN -> Math.min(last, index(rows, dialogue.current()) + 1);
            case GLFW_KEY_HOME -> 0;
            case GLFW_KEY_END -> last;
            default -> -1;
        };
        if (next < 0) return false;
        focus = rows.get(next).id();
        return true;
    }

    private int index(List<StudioDialogue.ThreadInfo> rows, int current) {
        int active = 0;
        for (int i = 0; i < rows.size(); i++) {
            int id = rows.get(i).id();
            if (id == focus) return i;
            if (id == current) active = i;
        }
        return active;
    }
}
