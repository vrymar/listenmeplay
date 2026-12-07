package com.listenmeplay.piano;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class PracticeStore {
    private static final String HISTORY = "history";
    private final SharedPreferences preferences;

    PracticeStore(SharedPreferences preferences) { this.preferences = preferences; }

    JSONArray history() {
        try { return new JSONArray(preferences.getString(HISTORY, "[]")); }
        catch (JSONException malformed) { return new JSONArray(); }
    }

    JSONArray recent() throws JSONException {
        JSONArray source = history(), recent = new JSONArray();
        for (int i = 0; i < Math.min(3, source.length()); i++) {
            JSONObject entry = source.getJSONObject(i);
            JSONObject stats = new JSONObject().put("exercise", entry.optString("exercise"))
                    .put("noteCount", entry.optInt("notes"));
            if (entry.has("accuracy")) stats.put("accuracyPercent", entry.optInt("accuracy"));
            if (entry.has("timing")) stats.put("timingPercent", entry.optInt("timing"));
            if (entry.has("intervalMs")) stats.put("medianInterOnsetMs", entry.optLong("intervalMs"));
            if (entry.has("evenness")) stats.put("intervalEvennessPercent", entry.optInt("evenness"));
            recent.put(stats);
        }
        return recent;
    }

    void add(long id, Lesson lesson, Analysis.Summary summary, String tip) {
        try {
            JSONObject entry = new JSONObject().put("time", id).put("exercise", lesson.title())
                    .put("notes", summary.notes());
            if (tip != null) entry.put("tip", tip);
            if (summary.accuracy() >= 0) entry.put("accuracy", summary.accuracy());
            if (summary.timing() >= 0) entry.put("timing", summary.timing());
            if (summary.bpm() > 0) entry.put("bpm", summary.bpm());
            Analysis.Rhythm rhythm = summary.freeRhythm();
            if (rhythm != null) {
                entry.put("intervalMs", rhythm.intervalMs());
                if (rhythm.evenness() >= 0) entry.put("evenness", rhythm.evenness());
            }
            JSONArray old = history(), updated = new JSONArray().put(entry);
            for (int i = 0; i < Math.min(49, old.length()); i++) updated.put(old.get(i));
            saveHistory(updated);
        } catch (JSONException ignored) { }
    }

    void updateTip(long id, String tip) {
        JSONArray history = history();
        for (int i = 0; i < history.length(); i++) {
            JSONObject entry = history.optJSONObject(i);
            if (entry != null && entry.optLong("time") == id) {
                try {
                    entry.put("tip", tip);
                    saveHistory(history);
                } catch (JSONException ignored) { }
                return;
            }
        }
    }

    Lesson next() {
        try { return CoachClient.readLesson(new JSONObject(preferences.getString("next", "{}"))); }
        catch (JSONException ignored) { return null; }
    }

    void saveNext(Lesson lesson) {
        try { preferences.edit().putString("next", CoachClient.lessonJson(lesson).toString()).apply(); }
        catch (JSONException ignored) { }
    }

    private void saveHistory(JSONArray history) {
        preferences.edit().putString(HISTORY, history.toString()).apply();
    }
}
