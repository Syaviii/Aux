package com.sya.tube.remote;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONObject;

/** The picture for the car's media card and the phone notification, the largest clean one each service offers */
public final class CardPicture {
    private static final String TWITCH_CLIENT = "kimne78kx3ncx6brgo4mv6wki5h1ko";
    private static final ExecutorService lookups = Executors.newSingleThreadExecutor(r -> new Thread(r, "TubeCardPicture"));

    /** Looks the picture up off the main thread and hands it over on the main thread, nothing when every source fails */
    public static void find(Context context, String key, Consumer<Bitmap> done) {
        Context app = context.getApplicationContext();
        lookups.execute(() -> RecentStrip.load("card:" + key, new String[]{best(key), RecentVideos.picture(app, key)}, done));
    }

    /** The full size picture, null when the service has none or can't be reached, the card picture is used then */
    static String best(String key) {
        try {
            if (Media.isYoutube(key)) return "https://i.ytimg.com/vi/" + key + "/maxresdefault.jpg";
            if (key.startsWith(Media.TWITCH_VIDEO)) {
                JSONObject video = twitch("query($id:ID!){video(id:$id){previewThumbnailURL(width:1280,height:720)}}", key.substring(Media.TWITCH_VIDEO.length())).optJSONObject("video");
                return video == null ? null : usable(video.optString("previewThumbnailURL"));
            }
            if (key.startsWith(Media.TWITCH_CLIP)) {
                JSONObject clip = twitch("query($id:ID!){clip(slug:$id){thumbnailURL}}", key.substring(Media.TWITCH_CLIP.length())).optJSONObject("clip");
                return clip == null ? null : usable(clip.optString("thumbnailURL"));
            }
            if (Media.isLive(key)) return "https://static-cdn.jtvnw.net/previews-ttv/live_user_" + key.substring(Media.TWITCH.length()).toLowerCase(java.util.Locale.ROOT) + "-1280x720.jpg";
            if (Media.isPatreon(key)) {
                // The post's own picture, the shared card picture has the title and creator printed on it
                HttpURLConnection c = open("https://www.patreon.com/api/posts/" + key.substring(Media.PATREON.length()) + "?fields%5Bpost%5D=image&json-api-version=1.0");
                String cookies = android.webkit.CookieManager.getInstance().getCookie("https://www.patreon.com");
                if (cookies != null) c.setRequestProperty("Cookie", cookies);
                JSONObject data = new JSONObject(read(c)).optJSONObject("data");
                JSONObject image = data == null || data.optJSONObject("attributes") == null ? null : data.getJSONObject("attributes").optJSONObject("image");
                return image == null ? null : usable(image.optString("large_url", image.optString("url")));
            }
        } catch (Exception unreachable) { }
        return null;
    }

    private static String usable(String url) { return url == null || url.isEmpty() || url.contains("404_processing") ? null : url; }

    private static JSONObject twitch(String query, String id) throws Exception {
        HttpURLConnection c = open("https://gql.twitch.tv/gql");
        c.setDoOutput(true);
        c.setRequestMethod("POST");
        c.setRequestProperty("Client-ID", TWITCH_CLIENT);
        c.setRequestProperty("Content-Type", "application/json");
        String body = new JSONObject().put("query", query).put("variables", new JSONObject().put("id", id)).toString();
        try (OutputStream out = c.getOutputStream()) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
        JSONObject data = new JSONObject(read(c)).optJSONObject("data");
        return data == null ? new JSONObject() : data;
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0 Mobile Safari/537.36");
        return c;
    }

    private static String read(HttpURLConnection c) throws Exception {
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) > 0; ) bytes.write(buffer, 0, n);
            return bytes.toString("UTF-8");
        } finally { c.disconnect(); }
    }

    private CardPicture() {}
}
