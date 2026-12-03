package com.sya.tube.library;

import android.content.Context;
import com.sya.tube.settings.TubePrefs;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;

/** The last searches typed or spoken in the car, newest first, so a repeat is one tap */
public final class RecentSearches {
    private static final String KEY = "pref_recent_searches";
    static final int KEEP = 8;

    public static List<String> list(Context context) {
        List<String> out = new ArrayList<>();
        try {
            JSONArray saved = new JSONArray(TubePrefs.get(context).getString(KEY, "[]"));
            for (int i = 0; i < saved.length(); i++) out.add(saved.getString(i));
        } catch (Exception damaged) { /* starts over */ }
        return out;
    }

    public static void add(Context context, String query) {
        String text = query == null ? "" : query.trim().replaceAll("\\s+", " ");
        if (text.isEmpty() || text.length() > 120) return;
        List<String> next = merge(list(context), text);
        TubePrefs.get(context).edit().putString(KEY, new JSONArray(next).toString()).apply();
    }

    public static void clear(Context context) { TubePrefs.get(context).edit().remove(KEY).apply(); }

    /** The new search goes first, an older copy of it in any letter case is dropped, the oldest fall off */
    static List<String> merge(List<String> previous, String text) {
        List<String> next = new ArrayList<>();
        next.add(text);
        for (String old : previous) {
            if (next.size() >= KEEP) break;
            if (!old.toLowerCase(Locale.ROOT).equals(text.toLowerCase(Locale.ROOT))) next.add(old);
        }
        return next;
    }

    private RecentSearches() {}
}
