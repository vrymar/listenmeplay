package com.listenmeplay.piano;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class Phrase {
    static final long IDLE_MS = 2_000;
    static final long CHECKPOINT_MS = 16_000;
    private static final int MAX_NOTES = 128;

    record Note(int pitch, int velocity, long onset, long duration) {}
    record Result(List<Note> notes, int pedalPresses, int pedalPercent) {}

    private final List<Touch> notes = new ArrayList<>();
    private final Map<Integer, Touch> held = new HashMap<>();
    private final boolean[] pedal = new boolean[16];
    private int pedalsDown, pedalPresses;
    private long start, lastKey, lastPedal, pedalSince, pedalTotal;

    private static final class Touch {
        final int pitch, velocity;
        final long onset;
        long end = -1;

        Touch(int pitch, int velocity, long onset) {
            this.pitch = pitch;
            this.velocity = velocity;
            this.onset = onset;
        }
    }

    boolean active() { return !notes.isEmpty(); }
    boolean idle(long now, long wait) { return active() && held.isEmpty() && now - lastKey >= wait; }
    boolean checkpoint(long now, long limit) {
        return notes.size() >= MAX_NOTES || (active() && held.isEmpty() && now - start >= limit);
    }

    void noteOn(int channel, int pitch, int velocity, long time) {
        if (!active()) {
            start = time;
            lastPedal = time;
            if (pedalsDown > 0) pedalSince = time;
        }
        Touch next = new Touch(pitch, velocity, time);
        Touch previous = held.put(channel * 128 + pitch, next);
        if (previous != null) previous.end = time;
        notes.add(next);
        lastKey = time;
    }

    void noteOff(int channel, int pitch, long time) {
        Touch note = held.remove(channel * 128 + pitch);
        if (note != null) {
            note.end = Math.max(note.onset, time);
            lastKey = time;
        }
    }

    void sustain(int channel, boolean down, long time) {
        if (pedal[channel] == down) return;
        pedal[channel] = down;
        if (active()) lastPedal = time;
        if (down) {
            if (pedalsDown++ == 0 && active()) {
                pedalSince = time;
                pedalPresses++;
            }
        } else if (--pedalsDown == 0 && active()) {
            pedalTotal += Math.max(0, time - pedalSince);
        }
    }

    void releaseChannel(int channel, long time) {
        for (int pitch = 0; pitch < 128; pitch++) noteOff(channel, pitch, time);
    }

    List<Note> snapshot(long now) {
        List<Note> result = new ArrayList<>(notes.size());
        for (Touch note : notes) {
            long end = note.end < 0 ? now : note.end;
            result.add(new Note(note.pitch, note.velocity, note.onset - start, Math.max(0, end - note.onset)));
        }
        return result;
    }

    Result finish(long now) {
        long end = held.isEmpty() ? Math.max(lastKey, lastPedal) : now;
        long used = pedalTotal + (pedalsDown > 0 ? Math.max(0, end - pedalSince) : 0);
        int percent = (int) Math.min(100, Math.round(100.0 * used / Math.max(1, end - start)));
        Result result = new Result(snapshot(end), pedalPresses, percent);
        clearNotes();
        return result;
    }

    void reset() {
        clearNotes();
        java.util.Arrays.fill(pedal, false);
        pedalsDown = 0;
    }

    private void clearNotes() {
        notes.clear();
        held.clear();
        pedalPresses = 0;
        pedalTotal = 0;
    }
}
