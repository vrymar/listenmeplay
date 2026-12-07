package com.listenmeplay.piano;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiManager;
import android.media.midi.MidiOutputPort;
import android.media.midi.MidiReceiver;
import android.os.Handler;
import android.os.ParcelUuid;

import java.io.Closeable;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

final class MidiLink implements Closeable {
    private static final ParcelUuid MIDI_SERVICE = new ParcelUuid(UUID.fromString("03B80E5A-EDE8-4B33-A751-6CE34EC4C700"));

    interface Listener extends MidiParser.Events {
        void status(String detail, boolean busy);
        void devices(List<Found> devices);
        void connected(Found device);
        void disconnected();
    }

    record Found(String name, String address, BluetoothDevice bluetooth) {}

    private final MidiManager midi;
    private final BluetoothAdapter adapter;
    private final Handler handler;
    private final Listener listener;
    private ScanCallback scan;
    private BluetoothLeScanner scanner;
    private MidiDevice device;
    private MidiOutputPort output;
    private int generation;
    private boolean observing;

    private final MidiManager.DeviceCallback deviceCallback = new MidiManager.DeviceCallback() {
        @Override public void onDeviceRemoved(MidiDeviceInfo info) {
            if (device != null && device.getInfo().getId() == info.getId()) {
                closeConnection();
                listener.disconnected();
                listener.status("З’єднання з піаніно втрачено.", false);
            }
        }
    };

    MidiLink(Context context, Handler handler, Listener listener) {
        midi = context.getSystemService(MidiManager.class);
        BluetoothManager bluetooth = context.getSystemService(BluetoothManager.class);
        adapter = bluetooth == null ? null : bluetooth.getAdapter();
        this.handler = handler;
        this.listener = listener;
    }

    boolean available() { return midi != null && adapter != null; }
    boolean bluetoothOn() { return adapter != null && adapter.isEnabled(); }
    boolean connected() { return device != null; }

    void start() {
        if (midi != null && !observing) {
            midi.registerDeviceCallback(deviceCallback, handler);
            observing = true;
        }
    }

    void scan() {
        if (!available() || !bluetoothOn()) return;
        stopScan();
        int attempt = ++generation;
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            listener.status("Сканер Bluetooth недоступний. Увімкни Bluetooth і повтори пошук.", false);
            return;
        }
        LinkedHashMap<String, Found> found = new LinkedHashMap<>();
        scan = new ScanCallback() {
            @Override public void onScanResult(int callbackType, ScanResult result) {
                if (attempt != generation || scan != this) return;
                BluetoothDevice remote = result.getDevice();
                String name = result.getScanRecord() == null ? null : result.getScanRecord().getDeviceName();
                if (name == null) {
                    try { name = remote.getName(); } catch (SecurityException ignored) { }
                }
                String address = remote.getAddress();
                if (name == null) name = "MIDI · " + address.substring(address.length() - 5);
                found.put(address, new Found(name, address, remote));
                if (name.toUpperCase(java.util.Locale.ROOT).contains("ES120")) finishScan(found);
            }

            @Override public void onScanFailed(int errorCode) {
                if (attempt != generation || scan != this) return;
                stopScan();
                listener.status("Пошук Bluetooth не вдався (" + errorCode + "). Спробуй ще раз.", false);
            }
        };
        listener.status("Шукаю Bluetooth MIDI поруч…", true);
        ScanSettings settings = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        try {
            scanner.startScan(List.of(new ScanFilter.Builder().setServiceUuid(MIDI_SERVICE).build(),
                    new ScanFilter.Builder().setDeviceName("ES120").build()), settings, scan);
            handler.postDelayed(() -> { if (attempt == generation && scan != null) finishScan(found); }, 6_000);
        } catch (SecurityException | IllegalStateException denied) {
            stopScan();
            listener.status("Дозволь доступ до Bluetooth і повтори пошук.", false);
        }
    }

    private void finishScan(LinkedHashMap<String, Found> found) {
        stopScan();
        if (found.isEmpty()) {
            listener.status("Піаніно не знайдено. Перевір Bluetooth MIDI на ES120 і закрий PianoRemote.", false);
        } else {
            listener.status("Вибери піаніно зі списку.", false);
            listener.devices(List.copyOf(found.values()));
        }
    }

    void reconnect(String name, String address) {
        if (!available() || !bluetoothOn() || !BluetoothAdapter.checkBluetoothAddress(address)) return;
        open(new Found(name, address, adapter.getRemoteDevice(address)));
    }

    void open(Found found) {
        stopScan();
        closeConnection();
        int attempt = generation;
        listener.status("Підключаю " + found.name() + "…", true);
        try {
            midi.openBluetoothDevice(found.bluetooth(), opened -> {
                if (attempt != generation) {
                    release(opened);
                    return;
                }
                if (opened == null || opened.getInfo().getOutputPortCount() == 0) {
                    release(opened);
                    generation++;
                    listener.status("Піаніно не відкрило MIDI. Перевір, чи його не використовує інший застосунок.", false);
                    return;
                }
                MidiOutputPort port = opened.openOutputPort(0);
                if (port == null) {
                    release(opened);
                    generation++;
                    listener.status("MIDI-вихід недоступний. Спробуй підключитися знову.", false);
                    return;
                }
                MidiParser parser = new MidiParser();
                port.connect(new MidiReceiver() {
                    @Override public void onSend(byte[] data, int offset, int count, long timestamp) {
                        byte[] message = Arrays.copyOfRange(data, offset, offset + count);
                        long arrival = System.nanoTime();
                        handler.post(() -> {
                            if (attempt == generation) parser.read(message, 0, message.length,
                                    timestamp > 0 && Math.abs(timestamp - arrival) < 5_000_000_000L ? timestamp : arrival,
                                    listener);
                        });
                    }
                });
                device = opened;
                output = port;
                listener.connected(found);
            }, handler);
            handler.postDelayed(() -> {
                if (attempt == generation && device == null) {
                    generation++;
                    listener.status("Підключення перервано. Увімкни піаніно й повтори пошук.", false);
                }
            }, 12_000);
        } catch (SecurityException | IllegalStateException denied) {
            generation++;
            listener.status("Доступ до MIDI недоступний. Перевір дозволи Bluetooth.", false);
        }
    }

    private void stopScan() {
        if (scan != null) {
            try { scanner.stopScan(scan); } catch (SecurityException | IllegalStateException ignored) { }
        }
        scan = null;
        scanner = null;
    }

    private void closeConnection() {
        generation++;
        release(output);
        release(device);
        output = null;
        device = null;
    }

    @Override public void close() {
        stopScan();
        closeConnection();
        if (observing) {
            midi.unregisterDeviceCallback(deviceCallback);
            observing = false;
        }
    }

    private static void release(Closeable resource) {
        if (resource != null) {
            try { resource.close(); } catch (IOException ignored) { }
        }
    }
}
