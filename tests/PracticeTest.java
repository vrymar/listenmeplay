package com.listenmeplay.piano;

import java.util.ArrayList;
import java.util.List;

public final class PracticeTest {
    public static void main(String[] args) {
        midiRunningStatus();
        phraseWaitsForReleaseAndTracksSustain();
        evaluatesChordVoicing();
        evaluatesTempoAgainstReference();
        freestyleLeavesScoreUndefined();
        freestyleMeasuresIntervalsAndGroupsChordNotes();
        freestyleWithTwoAttacksReportsTheInterval();
        System.out.println("Passed 7 MIDI and practice checks.");
    }

    private static void midiRunningStatus() {
        MidiParser parser = new MidiParser();
        List<String> messages = new ArrayList<>();
        MidiParser.Events out = (status, first, second, nanos) -> messages.add(status + ":" + first + ":" + second);
        byte[] first = {(byte) 0x90, 60};
        byte[] second = {(byte) 0xf8, 73, 62, 0, (byte) 0xf0, 11, (byte) 0xf7, 13,
                (byte) 0xb0, 64, 127, 64, 0};
        parser.read(first, 0, first.length, 10, out);
        parser.read(second, 0, second.length, 20, out);
        equal(List.of("144:60:73", "144:62:0", "176:64:127", "176:64:0"), messages);
    }

    private static void phraseWaitsForReleaseAndTracksSustain() {
        Phrase phrase = new Phrase();
        phrase.noteOn(0, 60, 72, 1_000);
        equal(false, phrase.idle(3_000, Phrase.IDLE_MS));
        phrase.sustain(0, true, 1_100);
        phrase.noteOff(0, 60, 3_100);
        phrase.sustain(0, false, 3_200);
        equal(false, phrase.idle(5_099, Phrase.IDLE_MS));
        equal(true, phrase.idle(5_100, Phrase.IDLE_MS));
        Phrase.Result result = phrase.finish(5_100);
        equal(List.of(new Phrase.Note(60, 72, 0, 2_100)), result.notes());
        equal(1, result.pedalPresses());
        equal(95, result.pedalPercent());
        equal(false, phrase.active());
    }

    private static void evaluatesChordVoicing() {
        List<Phrase.Note> played = play(Lesson.CHORDS, 1_000);
        Analysis.Summary correct = Analysis.summarize(new Phrase.Result(played, 0, 0), Lesson.CHORDS);
        equal(100, correct.accuracy());
        equal(100, correct.timing());
        Phrase.Note wrong = played.get(4);
        played.set(4, new Phrase.Note(63, wrong.velocity(), wrong.onset(), wrong.duration()));
        Analysis.Summary mistakes = Analysis.summarize(new Phrase.Result(played, 0, 0), Lesson.CHORDS);
        equal(80, mistakes.accuracy());
        equal(List.of(62), mistakes.missing());
        equal(List.of(63), mistakes.extra());
        equal(60, mistakes.bpm());
    }

    private static void evaluatesTempoAgainstReference() {
        List<Phrase.Note> played = play(Lesson.STEPS, 800);
        Analysis.Summary result = Analysis.summarize(new Phrase.Result(played, 0, 0), Lesson.STEPS);
        equal(100, result.accuracy());
        equal(75, result.bpm());
        equal(80, result.timing());
        equal(-200L, result.worstTimingMs());
    }

    private static void freestyleLeavesScoreUndefined() {
        Analysis.Summary result = Analysis.summarize(new Phrase.Result(play(Lesson.STEPS, 800), 2, 35), Lesson.FREE);
        equal(-1, result.accuracy());
        equal(-1, result.timing());
        equal(9, result.notes());
        equal(120, result.medianHoldMs());
        equal(35, result.pedalPercent());
        equal(new Analysis.Rhythm(800, 100), result.freeRhythm());
    }

    private static void freestyleMeasuresIntervalsAndGroupsChordNotes() {
        List<Phrase.Note> played = List.of(new Phrase.Note(60, 72, 0, 160),
                new Phrase.Note(64, 76, 20, 160), new Phrase.Note(67, 71, 40, 160),
                new Phrase.Note(62, 72, 250, 160), new Phrase.Note(64, 73, 1000, 160),
                new Phrase.Note(60, 74, 1500, 160));
        Analysis.Summary result = Analysis.summarize(new Phrase.Result(played, 0, 0), Lesson.FREE);
        equal(new Analysis.Rhythm(500, 67), result.freeRhythm());
        equal(-1, result.timing());
    }

    private static void freestyleWithTwoAttacksReportsTheInterval() {
        List<Phrase.Note> played = List.of(new Phrase.Note(60, 72, 0, 160), new Phrase.Note(64, 76, 640, 160));
        Analysis.Summary result = Analysis.summarize(new Phrase.Result(played, 0, 0), Lesson.FREE);
        equal(new Analysis.Rhythm(640, -1), result.freeRhythm());
    }

    private static List<Phrase.Note> play(Lesson lesson, long beatMs) {
        List<Phrase.Note> notes = new ArrayList<>();
        for (Lesson.Beat beat : lesson.beats()) {
            for (int i = 0; i < beat.pitches().size(); i++) {
                notes.add(new Phrase.Note(beat.pitches().get(i), 70, Math.round(beat.offset() * beatMs) + i * 18, 120));
            }
        }
        return notes;
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
}
