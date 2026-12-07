package com.listenmeplay.piano;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

final class CoachClient {
    private static final int MAX_TIP_CHARS = 8_192;
    record Settings(String url, String token, boolean enabled, boolean voice) {
        Settings {
            url = url.trim().replaceAll("/+$", "");
            token = token.trim();
        }

        boolean valid() {
            try {
                URI uri = URI.create(url);
                return uri.getHost() != null && uri.getUserInfo() == null && uri.getQuery() == null &&
                        uri.getFragment() == null && ("https".equalsIgnoreCase(uri.getScheme()) ||
                        ("http".equalsIgnoreCase(uri.getScheme()) && "127.0.0.1".equals(uri.getHost()))) &&
                        token.matches("[A-Za-z0-9._~-]{24,160}");
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
    }

    record Reply(String tip, Lesson lesson) {}

    static JSONObject report(Lesson lesson, Phrase.Result phrase, Analysis.Summary summary, JSONArray recent)
            throws JSONException {
        JSONObject data = new JSONObject();
        data.put("exercise", lesson.title());
        if (!lesson.beats().isEmpty()) {
            data.put("targetBpm", lesson.bpm());
            data.put("accuracyPercent", summary.accuracy());
            data.put("missingMidiPitches", new JSONArray(summary.missing()));
            data.put("extraMidiPitches", new JSONArray(summary.extra()));
        }
        if (summary.bpm() > 0) {
            data.put("estimatedBpm", summary.bpm());
            data.put("timingPercent", summary.timing());
        }
        Analysis.Rhythm rhythm = summary.freeRhythm();
        if (rhythm != null) {
            data.put("medianInterOnsetMs", rhythm.intervalMs());
            if (rhythm.evenness() >= 0) data.put("intervalEvennessPercent", rhythm.evenness());
        }
        if (summary.worstFrom() >= 0) {
            data.put("mostUnevenInterval", new JSONObject()
                    .put("fromExerciseStep", summary.worstFrom() + 1)
                    .put("toExerciseStep", summary.worstTo() + 1)
                    .put("differenceMs", summary.worstTimingMs()));
        }
        data.put("noteCount", summary.notes());
        data.put("velocityMin", summary.velocityMin());
        data.put("velocityMax", summary.velocityMax());
        data.put("medianKeyHoldMs", summary.medianHoldMs());
        data.put("sustainPedalPresses", summary.pedalPresses());
        data.put("sustainPedalPercent", summary.pedalPercent());
        JSONArray excerpt = new JSONArray();
        for (Phrase.Note note : phrase.notes().subList(0, Math.min(24, phrase.notes().size()))) {
            excerpt.put(new JSONArray().put(note.pitch()).put(note.onset()).put(note.duration()).put(note.velocity()));
        }
        data.put("notePreview_pitch_onsetMs_holdMs_velocity", excerpt);
        data.put("recentAttempts", recent);
        return data;
    }

    static Reply request(Settings settings, JSONObject data) throws IOException, JSONException {
        return readResponse(exchange(settings, "/coach", data));
    }

    static Reply readResponse(JSONObject response) throws IOException, JSONException {
        JSONArray output = response.getJSONArray("output");
        for (int i = 0; i < output.length(); i++) {
            JSONArray content = output.getJSONObject(i).optJSONArray("content");
            if (content == null) continue;
            for (int j = 0; j < content.length(); j++) {
                JSONObject item = content.getJSONObject(j);
                if (!"output_text".equals(item.optString("type"))) continue;
                return readReply(item.getString("text"));
            }
        }
        throw new IOException("ChatGPT did not return a tip.");
    }

    static Reply readReply(String text) throws IOException, JSONException {
        JSONObject reply = new JSONObject(text);
        String tip = reply.getString("tip").trim();
        if (tip.isEmpty()) throw new IOException("ChatGPT returned an empty tip.");
        if (tip.length() > MAX_TIP_CHARS) throw new IOException("ChatGPT returned a tip that was too long.");
        return new Reply(tip, readLesson(reply.getJSONObject("exercise")));
    }

    static void check(Settings settings) throws IOException, JSONException {
        if (!exchange(settings, "/health", null).optBoolean("ok")) throw new IOException("The server is unavailable.");
    }

    private static JSONObject exchange(Settings settings, String path, JSONObject data) throws IOException, JSONException {
        if (!settings.valid()) throw new IOException("Check the server address and connection code in Settings.");
        HttpURLConnection connection = (HttpURLConnection) URI.create(settings.url() + path).toURL().openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5_000);
            connection.setReadTimeout(27_000);
            connection.setRequestProperty("Authorization", "Bearer " + settings.token());
            if (data != null) {
                byte[] body = data.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                connection.setFixedLengthStreamingMode(body.length);
                try (var stream = connection.getOutputStream()) { stream.write(body); }
            }
            int status = connection.getResponseCode();
            if (status == 401) throw new IOException("The server rejected the connection code.");
            if (status == 429) throw new IOException("Rate limit reached. ChatGPT tips will resume after a pause.");
            if (status != 200) throw new IOException("The server returned error " + status + ".");
            try (var response = connection.getInputStream()) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                byte[] buffer = new byte[4_096];
                int count;
                while ((count = response.read(buffer)) != -1) {
                    if (body.size() + count > 65_536) throw new IOException("The server response is too large.");
                    body.write(buffer, 0, count);
                }
                return new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }

    static Lesson readLesson(JSONObject record) throws JSONException {
        String title = record.getString("title").trim();
        String instruction = record.getString("instruction").trim();
        int bpm = record.getInt("bpm");
        JSONArray source = record.getJSONArray("steps");
        if (title.isEmpty() || title.length() > 80 || instruction.isEmpty() || instruction.length() > 220 ||
                bpm < 40 || bpm > 140 || source.length() < 2 || source.length() > 12) {
            throw new JSONException("Invalid exercise.");
        }
        List<Lesson.Beat> beats = new ArrayList<>();
        double previous = -1;
        for (int i = 0; i < source.length(); i++) {
            JSONObject step = source.getJSONObject(i);
            double offset = step.getDouble("beat");
            JSONArray notes = step.getJSONArray("notes");
            if ((i == 0 && offset != 0) || !Double.isFinite(offset) || offset > 12 ||
                    offset - previous < 0.25 || (i > 0 && (offset - previous) * 60_000 / bpm > 3_000) ||
                    notes.length() < 1 || notes.length() > 5) throw new JSONException("Invalid exercise step.");
            List<Integer> pitches = new ArrayList<>();
            for (int j = 0; j < notes.length(); j++) {
                int pitch = notes.getInt(j);
                if (pitch < 21 || pitch > 108 || pitches.contains(pitch)) throw new JSONException("Invalid note.");
                pitches.add(pitch);
            }
            beats.add(new Lesson.Beat(offset, List.copyOf(pitches)));
            previous = offset;
        }
        return new Lesson(title, instruction, bpm, List.copyOf(beats));
    }

    static JSONObject lessonJson(Lesson lesson) throws JSONException {
        JSONArray steps = new JSONArray();
        for (Lesson.Beat beat : lesson.beats()) {
            steps.put(new JSONObject().put("beat", beat.offset()).put("notes", new JSONArray(beat.pitches())));
        }
        return new JSONObject().put("title", lesson.title()).put("instruction", lesson.instruction())
                .put("bpm", lesson.bpm()).put("steps", steps);
    }
}
