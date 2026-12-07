package com.listenmeplay.piano;

/** Parses the MIDI 1.0 byte stream already unpacked by Android's MIDI service. */
final class MidiParser {
    interface Events {
        void message(int status, int first, int second, long nanos);
    }

    private int status, dataBytes, first;
    private boolean sysex;

    void read(byte[] bytes, int offset, int count, long nanos, Events events) {
        for (int i = offset; i < offset + count; i++) {
            int value = bytes[i] & 0xff;
            if (value >= 0xf8) continue;
            if (value >= 0x80) {
                dataBytes = 0;
                sysex = value == 0xf0;
                status = value < 0xf0 ? value : 0;
                continue;
            }
            if (sysex || status == 0) continue;
            int type = status >> 4;
            if (type == 0xc || type == 0xd) continue;
            if (dataBytes == 0) {
                first = value;
                dataBytes = 1;
            } else {
                dataBytes = 0;
                events.message(status, first, value, nanos);
            }
        }
    }
}
