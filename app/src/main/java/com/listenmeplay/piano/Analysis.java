package com.listenmeplay.piano;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

final class Analysis {
    private static final int CHORD_WINDOW_MS = 75;
    private static final int FREE_PLAY_CHORD_WINDOW_MS = 45;

    record Hit(long onset, List<Integer> pitches) {}
    record Rhythm(long intervalMs, int evenness) {}
    record Summary(int notes, int velocityMin, int velocityMax, int medianHoldMs,
                   int pedalPresses, int pedalPercent, int accuracy, int bpm, int timing,
                   int worstFrom, int worstTo, long worstTimingMs,
                   List<Integer> missing, List<Integer> extra, Rhythm freeRhythm) {
        String localTip(Lesson lesson) {
            if (!missing.isEmpty() || !extra.isEmpty()) {
                List<String> issues = new ArrayList<>();
                if (!missing.isEmpty()) issues.add("Missing notes: " + names(missing));
                if (!extra.isEmpty()) issues.add("Extra notes: " + names(extra));
                return String.join(". ", issues) + ". Play the phrase again, slowing down at the transitions.";
            }
            if (timing >= 0 && timing < 80 && worstFrom >= 0) {
                String pace = worstTimingMs > 0 ? "too long" : "too short";
                return "The interval between steps " + (worstFrom + 1) + " and " + (worstTo + 1) +
                        " was " + pace + ". Try that transition again with the metronome at " + lesson.bpm() + " BPM.";
            }
            if (accuracy >= 0) return "You played all the notes. Repeat the phrase with even spacing between notes.";
            if (notes == 1) return "Play a short phrase to measure how evenly your notes are spaced.";
            return "Key velocity: " + velocityMin + "–" + velocityMax +
                    " out of 127. Repeat the phrase and aim for an evenly soft touch.";
        }
    }

    static Summary summarize(Phrase.Result phrase, Lesson lesson) {
        List<Phrase.Note> notes = phrase.notes();
        int min = 127, max = 0;
        int[] durations = new int[notes.size()];
        for (int i = 0; i < notes.size(); i++) {
            Phrase.Note note = notes.get(i);
            min = Math.min(min, note.velocity());
            max = Math.max(max, note.velocity());
            durations[i] = (int) Math.min(Integer.MAX_VALUE, note.duration());
        }
        Arrays.sort(durations);
        int median = durations.length == 0 ? 0 : durations[durations.length / 2];
        if (lesson.beats().isEmpty()) {
            return new Summary(notes.size(), min, max, median, phrase.pedalPresses(), phrase.pedalPercent(),
                    -1, 0, -1, -1, -1, 0, List.of(), List.of(), observeRhythm(group(notes, FREE_PLAY_CHORD_WINDOW_MS)));
        }

        List<Hit> played = group(notes, CHORD_WINDOW_MS);
        List<Lesson.Beat> reference = lesson.beats();
        int[][] cost = new int[reference.size() + 1][played.size() + 1];
        int[][] path = new int[reference.size() + 1][played.size() + 1];
        for (int i = 0; i <= reference.size(); i++) {
            for (int j = 0; j <= played.size(); j++) {
                if (i == 0 && j == 0) continue;
                int remove = i > 0 ? cost[i - 1][j] + reference.get(i - 1).pitches().size() : Integer.MAX_VALUE;
                int insert = j > 0 ? cost[i][j - 1] + played.get(j - 1).pitches().size() : Integer.MAX_VALUE;
                int pair = Integer.MAX_VALUE;
                if (i > 0 && j > 0) {
                    List<Integer> expected = reference.get(i - 1).pitches();
                    List<Integer> actual = played.get(j - 1).pitches();
                    pair = cost[i - 1][j - 1] + expected.size() + actual.size() - 2 * matches(expected, actual);
                }
                if (pair <= remove && pair <= insert) {
                    cost[i][j] = pair;
                    path[i][j] = 0;
                } else if (remove <= insert) {
                    cost[i][j] = remove;
                    path[i][j] = 1;
                } else {
                    cost[i][j] = insert;
                    path[i][j] = 2;
                }
            }
        }

        List<Integer> missing = new ArrayList<>(), extra = new ArrayList<>();
        List<int[]> anchors = new ArrayList<>();
        int correct = 0;
        int i = reference.size(), j = played.size();
        while (i > 0 || j > 0) {
            switch (path[i][j]) {
                case 1 -> missing.addAll(reference.get(--i).pitches());
                case 2 -> extra.addAll(played.get(--j).pitches());
                default -> {
                    List<Integer> expected = reference.get(--i).pitches();
                    List<Integer> actual = played.get(--j).pitches();
                    int matching = matches(expected, actual);
                    if (matching > 0) anchors.add(new int[]{i, j});
                    correct += matching;
                    for (int pitch : expected) if (!actual.contains(pitch)) missing.add(pitch);
                    for (int pitch : actual) if (!expected.contains(pitch)) extra.add(pitch);
                }
            }
        }

        Collections.reverse(anchors);
        Collections.reverse(missing);
        Collections.reverse(extra);
        int accuracy = Math.round(100f * correct / Math.max(1, correct + missing.size() + extra.size()));
        double totalBeats = 0, totalMs = 0, relativeError = 0;
        long worstDelta = 0;
        int from = -1, to = -1;
        for (int k = 1; k < anchors.size(); k++) {
            int[] previous = anchors.get(k - 1), next = anchors.get(k);
            double beats = reference.get(next[0]).offset() - reference.get(previous[0]).offset();
            long actualMs = played.get(next[1]).onset() - played.get(previous[1]).onset();
            double expectedMs = beats * 60_000 / lesson.bpm();
            long delta = Math.round(actualMs - expectedMs);
            if (Math.abs(delta) > Math.abs(worstDelta)) {
                worstDelta = delta;
                from = previous[0];
                to = next[0];
            }
            relativeError += Math.abs(actualMs - expectedMs) / expectedMs;
            totalBeats += beats;
            totalMs += actualMs;
        }
        int bpm = totalMs > 0 ? (int) Math.round(60_000 * totalBeats / totalMs) : 0;
        int timing = bpm > 0 ? (int) Math.round(100 * Math.max(0, 1 - relativeError / (anchors.size() - 1))) : -1;
        return new Summary(notes.size(), min, max, median, phrase.pedalPresses(), phrase.pedalPercent(),
                accuracy, bpm, timing, from, to, worstDelta, List.copyOf(missing), List.copyOf(extra), null);
    }

    private static Rhythm observeRhythm(List<Hit> hits) {
        if (hits.size() < 2) return null;
        long[] intervals = new long[hits.size() - 1];
        int count = 0;
        for (int i = 1; i < hits.size(); i++) {
            long gap = hits.get(i).onset() - hits.get(i - 1).onset();
            if (gap > 0) intervals[count++] = gap;
        }
        if (count == 0) return null;
        Arrays.sort(intervals, 0, count);
        double median = (intervals[(count - 1) / 2] + (double) intervals[count / 2]) / 2;
        if (count == 1) return new Rhythm(Math.round(median), -1);

        double deviation = 0;
        for (int i = 0; i < count; i++) deviation += Math.min(1, Math.abs(intervals[i] - median) / median);
        return new Rhythm(Math.round(median), (int) Math.round(100 * (1 - deviation / count)));
    }

    private static List<Hit> group(List<Phrase.Note> notes, int chordWindowMs) {
        List<Hit> groups = new ArrayList<>();
        Hit current = null;
        for (Phrase.Note note : notes) {
            if (current == null || note.onset() - current.onset() > chordWindowMs ||
                    current.pitches().contains(note.pitch())) {
                current = new Hit(note.onset(), new ArrayList<>());
                groups.add(current);
            }
            current.pitches().add(note.pitch());
        }
        return groups;
    }

    private static int matches(List<Integer> first, List<Integer> second) {
        int count = 0;
        for (int pitch : first) if (second.contains(pitch)) count++;
        return count;
    }

    private static String names(List<Integer> notes) {
        return String.join(", ", notes.stream().distinct().limit(5).map(Lesson::name)
                .collect(java.util.stream.Collectors.toList()));
    }
}
