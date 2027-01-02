package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Entry;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Snapshot;

import java.io.IOException;
import java.util.List;

/** A single, approved native conversation. These calls run off the game thread. */
interface StudioThreadOperations {
    Snapshot inspect() throws IOException, InterruptedException;
    Snapshot revert(String beforeTurnId) throws IOException, InterruptedException;
    Snapshot add(String text) throws IOException, InterruptedException;
    Snapshot update(Entry expected, String text) throws IOException, InterruptedException;
    Snapshot delete(Entry expected) throws IOException, InterruptedException;
    Snapshot reorder(List<String> ids) throws IOException, InterruptedException;
    Snapshot take(Entry entry) throws IOException, InterruptedException;
}
