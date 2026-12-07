package com.listenmeplay.piano;

import java.util.List;

record Lesson(String title, String instruction, int bpm, List<Beat> beats) {
    record Beat(double offset, List<Integer> pitches) {}

    static final Lesson FREE = new Lesson("Free play", "Play a phrase at your own pace.", 0, List.of());
    static final Lesson STEPS = new Lesson("Five notes in C major",
            "Right hand. Play one note per beat.", 60, List.of(
            beat(0, 60), beat(1, 62), beat(2, 64), beat(3, 65), beat(4, 67),
            beat(5, 65), beat(6, 64), beat(7, 62), beat(8, 60)));
    static final Lesson CHORDS = new Lesson("C and G triads",
            "Right hand. Play three notes together and change chords every two beats.", 60, List.of(
            beat(0, 60, 64, 67), beat(2, 59, 62, 67), beat(4, 60, 64, 67)));

    static Beat beat(double offset, Integer... pitches) {
        return new Beat(offset, List.of(pitches));
    }

    static String name(int pitch) {
        String[] notes = {"C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B"};
        return notes[pitch % 12] + (pitch / 12 - 1);
    }
}
