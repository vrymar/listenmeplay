package com.listenmeplay.piano;

import java.util.List;

record Lesson(String title, String instruction, int bpm, List<Beat> beats) {
    record Beat(double offset, List<Integer> pitches) {}

    static final Lesson FREE = new Lesson("Вільна гра", "Зіграй фразу у своєму темпі.", 0, List.of());
    static final Lesson STEPS = new Lesson("П’ять нот до мажору",
            "Права рука. Грай по одній ноті на кожну долю.", 60, List.of(
            beat(0, 60), beat(1, 62), beat(2, 64), beat(3, 65), beat(4, 67),
            beat(5, 65), beat(6, 64), beat(7, 62), beat(8, 60)));
    static final Lesson CHORDS = new Lesson("Тризвуки до й соль",
            "Права рука. Натискай три клавіші разом і змінюй акорд через дві долі.", 60, List.of(
            beat(0, 60, 64, 67), beat(2, 59, 62, 67), beat(4, 60, 64, 67)));

    static Beat beat(double offset, Integer... pitches) {
        return new Beat(offset, List.of(pitches));
    }

    static String name(int pitch) {
        String[] notes = {"До", "До♯", "Ре", "Мі♭", "Мі", "Фа", "Фа♯", "Соль", "Ля♭", "Ля", "Сі♭", "Сі"};
        return notes[pitch % 12] + (pitch / 12 - 1);
    }
}
