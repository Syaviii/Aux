package com.sya.tube.player;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** A Twitch past broadcast's chapters, one for each game the stream switched to, the same shape as YouTube's chapters */
public final class TwitchChapters {
    private static final String CLIENT = "kimne78kx3ncx6brgo4mv6wki5h1ko";
    private static final String QUERY = "query($id:ID!){video(id:$id){moments(first:100,momentRequestType:VIDEO_CHAPTER_MARKERS)"
        + "{edges{node{positionMilliseconds description}}}}}";

    /** Looked up off the main thread, an empty list when the broadcast has fewer than two chapters or Twitch can't be reached */
    public static List<YoutubeStreams.Chapter> lookup(String videoId) {
        if (videoId == null || !videoId.matches("\\d{1,20}")) return Collections.emptyList();
        try {
            String body = new JSONObject().put("query", QUERY).put("variables", new JSONObject().put("id", videoId)).toString();
            HttpURLConnection c = (HttpURLConnection) new URL("https://gql.twitch.tv/gql").openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(8000);
            c.setDoOutput(true);
            c.setRequestMethod("POST");
            c.setRequestProperty("Client-ID", CLIENT);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = c.getOutputStream()) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
            String text;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) > 0; ) bytes.write(buffer, 0, n);
                text = bytes.toString("UTF-8");
            } finally { c.disconnect(); }
            return parse(text);
        } catch (Exception offline) {
            return Collections.emptyList();
        }
    }

    static List<YoutubeStreams.Chapter> parse(String json) throws Exception {
        JSONObject video = new JSONObject(json).optJSONObject("data") == null ? null : new JSONObject(json).getJSONObject("data").optJSONObject("video");
        JSONObject moments = video == null ? null : video.optJSONObject("moments");
        JSONArray edges = moments == null ? null : moments.optJSONArray("edges");
        List<YoutubeStreams.Chapter> chapters = new ArrayList<>();
        for (int i = 0; edges != null && i < edges.length(); i++) {
            JSONObject node = edges.optJSONObject(i) == null ? null : edges.getJSONObject(i).optJSONObject("node");
            if (node == null) continue;
            chapters.add(new YoutubeStreams.Chapter(node.optLong("positionMilliseconds"), node.optString("description")));
        }
        Collections.sort(chapters, (a, b) -> Long.compare(a.startMs, b.startMs));
        return chapters.size() < 2 ? Collections.emptyList() : chapters;
    }

    private TwitchChapters() {}
}
