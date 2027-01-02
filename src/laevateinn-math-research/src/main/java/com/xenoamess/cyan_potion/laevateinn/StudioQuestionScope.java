package com.xenoamess.cyan_potion.laevateinn;

/** Separate editors can share a paper without sharing their drafts. */
enum StudioQuestionScope {
    CHAT, RESEARCH, DISCUSSION, SUBMISSION, PREPRINT;

    boolean publication() { return this == SUBMISSION || this == PREPRINT; }
}
