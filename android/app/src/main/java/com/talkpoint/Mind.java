package com.talkpoint;

/**
 * Something that can answer in words: a model on this phone, on a computer at the other end of
 * the cable, or in the cloud. Every kind is asked in the same way.
 *
 * [feature: ultra mode]
 */
interface Mind {

    /** One question, one answer. Blocks, so never on the main thread. Throws with words for the person when there's no answer. */
    String ask(String system, String[][] examples, String question, int mostWords) throws java.io.IOException;

    /** For the person: "Gemma 4 on this phone". */
    String name();

    /** Strong enough to work step by step from what it sees, not only to write a plan. */
    boolean sees();
}
