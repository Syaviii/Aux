package com.sya.tube.library;

import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * One search across YouTube, Twitch and Patreon. The creator's channels come first, then a single feed where every
 * site's videos, streams, clips, past broadcasts and posts are ranked together by how well they fit the search, and the
 * feed keeps loading the next chunk from each site as it is scrolled. Each site's public search is asked directly, so no
 * sign-in is needed
 */
final class UnifiedSearch {
    private static final String UA = "Mozilla/5.0 (Linux; Android 16; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0 Mobile Safari/537.36";
    private static final String DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0 Safari/537.36";
    private static final String TWITCH_CLIENT = "kimne78kx3ncx6brgo4mv6wki5h1ko";
    // The YouTube web version searches are sent as. YouTube refuses one it has retired, then the version its own page uses is read and kept
    private static volatile String youtubeVersion = "2.20251120.00.00";
    // A Patreon page with fewer posts than this is a placeholder or a stranger using the name
    static final int PATREON_MIN_POSTS = 5;
    // A Twitch channel that is only close to the search needs this many followers to count as the creator
    static final long TWITCH_MIN_LOOKALIKE_FOLLOWERS = 1000;
    /** Cards in each chunk of the feed, the next chunk loads as the last rows come into view */
    static final int CHUNK = 24;
    private static final ExecutorService POOL = Executors.newFixedThreadPool(4);
    private static final long KEEP_MS = 3 * 60_000;
    // The first answer from every site, kept a few minutes so going back to the results is instant
    private static final Map<String, Object[]> CACHE = new LinkedHashMap<String, Object[]>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Object[]> eldest) { return size() > 12; }
    };
    // Open result pages, each remembers where every site's results continue
    private static final Map<String, Feed> FEEDS = new LinkedHashMap<String, Feed>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Feed> eldest) { return size() > 8; }
    };

    static final class Person { String service, name, sub, picture, href; boolean live; int score; }

    static final class Video {
        String service, title, meta, picture, href, badge, owner, kind = "video";
        long durationMs, views, publishedMs;
        /** Where the site itself placed it, the site's own idea of relevance */
        int rank;
        double score;
        String key() { return href; }
    }

    /** Where each site's results go on, null once a site has nothing more */
    static final class Cursors {
        String youtube, twitchLogin, twitchClips, twitchVideos, twitchSearch, patreon;
        boolean twitchClipsMore, twitchVideosMore;
        Cursors copy() {
            Cursors c = new Cursors();
            c.youtube = youtube; c.twitchLogin = twitchLogin; c.twitchClips = twitchClips; c.twitchVideos = twitchVideos;
            c.twitchSearch = twitchSearch; c.patreon = patreon; c.twitchClipsMore = twitchClipsMore; c.twitchVideosMore = twitchVideosMore;
            return c;
        }
        boolean any() { return youtube != null || twitchClipsMore || twitchVideosMore || twitchSearch != null || patreon != null; }
    }

    static final class Results {
        final List<Video> videos = new ArrayList<>();
        final List<Person> people = new ArrayList<>();
        final Cursors cursors = new Cursors();
        int failed;
    }

    /** One open result page: what is still to be shown, what was shown, and where each site continues */
    static final class Feed {
        final String id = UUID.randomUUID().toString(), query;
        final Set<String> creators = new HashSet<>(), seen = new HashSet<>();
        final List<Video> waiting = new ArrayList<>();
        Cursors cursors;
        String lastService, beforeLast;
        int ranked;
        Feed(String query) { this.query = query; }
    }

    /** The first chunk of results as page markup, the rest is asked for with more() as the page scrolls */
    static String html(String query) {
        String q = query.trim();
        String key = q.toLowerCase(Locale.ROOT);
        Results results = null;
        synchronized (CACHE) {
            Object[] hit = CACHE.get(key);
            if (hit != null && System.currentTimeMillis() - (long) hit[0] < KEEP_MS) results = (Results) hit[1];
        }
        if (results == null) {
            results = search(q);
            if (results.failed == 0) synchronized (CACHE) { CACHE.put(key, new Object[]{System.currentTimeMillis(), results}); }
        }
        Feed feed = new Feed(q);
        for (Person p : results.people) feed.creators.add(norm(p.name));
        feed.cursors = results.cursors.copy();
        add(feed, results.videos);
        synchronized (FEEDS) { FEEDS.put(feed.id, feed); }
        return render(results, feed);
    }

    /** The next chunk of the feed, an empty answer once every site has run out */
    static String more(String feedId) {
        Feed feed;
        synchronized (FEEDS) { feed = FEEDS.get(feedId); }
        if (feed == null) return "";
        synchronized (feed) {
            // A site's next page is asked for only when the waiting results would not fill a chunk
            for (int round = 0; round < 2 && feed.waiting.size() < CHUNK && feed.cursors.any(); round++) add(feed, next(feed));
            StringBuilder out = new StringBuilder();
            for (Video v : take(feed)) card(out, v);
            if (feed.waiting.isEmpty() && !feed.cursors.any()) out.append("<i data-end></i>");
            return out.toString();
        }
    }

    static Results search(String query) {
        Results out = new Results();
        Person[] youtubeChannel = new Person[1], twitchChannel = new Person[1], patreon = new Person[1];
        List<Video> youtube = new ArrayList<>(), twitch = new ArrayList<>(), twitchFound = new ArrayList<>(), posts = new ArrayList<>();
        String[] corrected = new String[1];
        Cursors cursors = out.cursors;
        List<Future<?>> jobs = new ArrayList<>();
        jobs.add(POOL.submit(() -> { youtube(query, youtubeChannel, youtube, corrected, cursors); return null; }));
        jobs.add(POOL.submit(() -> { twitch(query, twitchChannel, twitch, cursors); return null; }));
        jobs.add(POOL.submit(() -> { twitchSearch(query, null, twitchFound, cursors); return null; }));
        jobs.add(POOL.submit(() -> { patreon(query, patreon, posts, cursors); return null; }));
        out.failed += finish(jobs);
        // A typo YouTube fixed, or the channel it found, is searched again on the sites that found nobody
        String better = corrected[0] != null ? corrected[0] : youtubeChannel[0] != null ? youtubeChannel[0].name : null;
        if (better != null && !norm(better).equals(norm(query))) {
            // Once YouTube knows who was meant, a Twitch or Patreon name that only looked like the typo is someone else
            if (twitchChannel[0] != null && twitchChannel[0].score != 0 && score(twitchChannel[0].name, better) < 0) {
                twitchChannel[0] = null; twitch.clear(); cursors.twitchLogin = null; cursors.twitchClipsMore = false; cursors.twitchVideosMore = false;
            }
            if (patreon[0] != null && patreon[0].score != 0 && score(patreon[0].name, better) < 0) { patreon[0] = null; posts.clear(); cursors.patreon = null; }
        }
        if (better != null && !norm(better).equals(norm(query)) && (twitchChannel[0] == null || patreon[0] == null)) {
            List<Future<?>> retry = new ArrayList<>();
            if (twitchChannel[0] == null) retry.add(POOL.submit(() -> { twitch(better, twitchChannel, twitch, cursors); return null; }));
            if (patreon[0] == null) retry.add(POOL.submit(() -> { patreon(better, patreon, posts, cursors); return null; }));
            finish(retry);
        }
        for (Person p : new Person[]{twitchChannel[0], youtubeChannel[0], patreon[0]}) if (p != null) out.people.add(p);
        out.videos.addAll(youtube);
        out.videos.addAll(twitch);
        out.videos.addAll(twitchFound);
        out.videos.addAll(posts);
        return out;
    }

    private static int finish(List<Future<?>> jobs) {
        int failed = 0;
        for (Future<?> job : jobs) {
            try { job.get(12, TimeUnit.SECONDS); } catch (Exception error) { failed++; job.cancel(true); }
        }
        return failed;
    }

    /** Every site's next page at once, a site that fails just stops adding */
    private static List<Video> next(Feed feed) {
        Cursors c = feed.cursors;
        List<Video> youtube = new ArrayList<>(), clips = new ArrayList<>(), broadcasts = new ArrayList<>(), found = new ArrayList<>(), posts = new ArrayList<>();
        List<Future<?>> jobs = new ArrayList<>();
        String creator = feed.creators.isEmpty() ? null : feed.creators.iterator().next();
        if (c.youtube != null) jobs.add(POOL.submit(() -> { youtubeMore(c, youtube); return null; }));
        if (c.twitchClipsMore || c.twitchVideosMore) jobs.add(POOL.submit(() -> { twitchMore(c, clips, broadcasts); return null; }));
        if (c.twitchSearch != null) jobs.add(POOL.submit(() -> { twitchSearch(feed.query, c.twitchSearch, found, c); return null; }));
        if (c.patreon != null) jobs.add(POOL.submit(() -> { patreonPage(c.patreon, creator, posts, c); return null; }));
        for (Future<?> job : jobs) {
            try { job.get(12, TimeUnit.SECONDS); } catch (Exception error) { job.cancel(true); }
        }
        // A site whose next page failed or came back empty is not asked again, the feed ends instead of retrying forever
        if (youtube.isEmpty()) c.youtube = null;
        if (clips.isEmpty()) c.twitchClipsMore = false;
        if (broadcasts.isEmpty()) c.twitchVideosMore = false;
        if (found.isEmpty()) c.twitchSearch = null;
        List<Video> out = new ArrayList<>(youtube);
        out.addAll(clips);
        out.addAll(broadcasts);
        out.addAll(found);
        out.addAll(posts);
        return out;
    }

    // Ranking

    private static void add(Feed feed, List<Video> videos) {
        for (Video v : videos) {
            if (v.href == null || !feed.seen.add(v.key())) continue;
            v.score = relevance(v, feed.query, feed.creators);
            feed.waiting.add(v);
        }
    }

    /**
     * How well a result fits the search: the words of the search in its title, whether the creator searched for made it,
     * a stream live now, where its own site placed it, how recent and how watched it is
     */
    static double relevance(Video v, String query, Set<String> creators) {
        double score = 40 * titleMatch(v.title, query);
        String owner = norm(v.owner);
        if (!owner.isEmpty()) {
            boolean byCreator = creators.contains(owner);
            for (String creator : creators) if (!byCreator && (owner.contains(creator) || creator.contains(owner)) && Math.min(owner.length(), creator.length()) >= 4) byCreator = true;
            if (byCreator) score += 30;
            else if (score(v.owner, query) >= 0) score += 20;
        }
        if ("LIVE".equals(v.badge)) score += 60;
        score += 14 * Math.exp(-v.rank / 8.0);
        if (v.views > 0) score += 2.5 * Math.log10(1 + v.views);
        if (v.publishedMs > 0) {
            double days = Math.max(0, (System.currentTimeMillis() - v.publishedMs) / 86_400_000.0);
            score += 10 * Math.exp(-days / 45);
        }
        if ("clip".equals(v.kind)) score -= 4;
        if ("broadcast".equals(v.kind)) score -= 6;
        return score;
    }

    /** The share of the search's words found in the title, a little more when the whole search appears as written */
    static double titleMatch(String title, String query) {
        String t = " " + words(title) + " ", q = words(query);
        if (q.isEmpty()) return 0;
        String[] parts = q.split(" ");
        int found = 0;
        for (String part : parts) if (t.contains(" " + part + " ") || part.length() >= 5 && t.contains(part)) found++;
        double share = (double) found / parts.length;
        return Math.min(1, share + (t.contains(" " + q + " ") ? .25 : 0));
    }

    private static String words(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replace("&", " and ").replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    /**
     * The best waiting results for the next chunk. The same site twice in a row costs a little, so close scores
     * alternate between sites instead of running one site's results in a block
     */
    private static List<Video> take(Feed feed) {
        List<Video> chunk = new ArrayList<>();
        while (chunk.size() < CHUNK && !feed.waiting.isEmpty()) {
            Video best = null;
            double bestValue = -Double.MAX_VALUE;
            for (Video v : feed.waiting) {
                double value = v.score - (v.service.equals(feed.lastService) ? 6 : 0) - (v.service.equals(feed.beforeLast) ? 3 : 0);
                if (value > bestValue) { bestValue = value; best = v; }
            }
            feed.waiting.remove(best);
            chunk.add(best);
            feed.beforeLast = feed.lastService;
            feed.lastService = best.service;
        }
        return chunk;
    }

    // Each site's own search

    private static void youtube(String query, Person[] channel, List<Video> videos, String[] corrected, Cursors cursors) throws Exception {
        JSONObject data = youtubeSearch(query);
        List<JSONObject> channels = new ArrayList<>();
        collect(data, "channelRenderer", channels);
        List<JSONObject> fixes = new ArrayList<>();
        // Only a spelling YouTube switched to itself, its "Did you mean" guesses also come for nonsense and find strangers
        collect(data, "showingResultsForRenderer", fixes);
        for (JSONObject fix : fixes) {
            String text = text(fix.optJSONObject("correctedQuery"));
            if (!text.isEmpty()) { corrected[0] = text; break; }
        }
        JSONObject bestChannel = null;
        int bestScore = Integer.MAX_VALUE;
        for (JSONObject c : channels) {
            // A long channel name like "Kurzgesagt – In a Nutshell" is still found by its @handle
            String title = text(c.optJSONObject("title")), handle = handle(c);
            int score = best(score(title, query), close(handle, query));
            if (corrected[0] != null) score = best(score, best(score(title, corrected[0]), close(handle, corrected[0])));
            if (score >= 0 && score < bestScore) { bestScore = score; bestChannel = c; }
        }
        if (bestChannel != null) {
            JSONObject c = bestChannel;
            String name = text(c.optJSONObject("title"));
            Person p = new Person();
            p.service = "youtube";
            p.name = name;
            p.picture = picture(c.optJSONObject("thumbnail"));
            String handle = text(c.optJSONObject("subscriberCountText"));
            String subs = text(c.optJSONObject("videoCountText"));
            // YouTube puts the @handle in one field and the subscriber count in the other
            p.sub = join(handle.startsWith("@") ? subs : handle, "YouTube");
            p.href = "https://www.youtube.com/channel/" + c.optString("channelId");
            channel[0] = p;
        }
        youtubeVideos(data, videos, 0);
        cursors.youtube = youtubeContinuation(data);
    }

    private static void youtubeMore(Cursors cursors, List<Video> videos) throws Exception {
        String token = cursors.youtube;
        JSONObject body = new JSONObject().put("continuation", token).put("context", new JSONObject().put("client",
            new JSONObject().put("clientName", "WEB").put("clientVersion", youtubeVersion).put("hl", "en").put("gl", "US")));
        JSONObject data = new JSONObject(post("https://www.youtube.com/youtubei/v1/search?prettyPrint=false", body.toString(), null));
        youtubeVideos(data, videos, 20);
        String next = youtubeContinuation(data);
        cursors.youtube = next != null && !next.equals(token) ? next : null;
    }

    private static void youtubeVideos(JSONObject data, List<Video> videos, int startRank) {
        List<JSONObject> found = new ArrayList<>();
        collect(data, "videoRenderer", found);
        Set<String> ids = new HashSet<>();
        for (JSONObject v : found) {
            String id = v.optString("videoId");
            if (id.isEmpty() || !ids.add(id)) continue;
            Video video = new Video();
            video.service = "youtube";
            video.rank = startRank + videos.size();
            video.title = text(v.optJSONObject("title"));
            video.owner = text(v.optJSONObject("ownerText"));
            String views = text(v.optJSONObject("shortViewCountText")), when = text(v.optJSONObject("publishedTimeText"));
            video.views = viewCount(text(v.optJSONObject("viewCountText")));
            video.publishedMs = agoMs(when);
            video.meta = join(join(video.owner, views), when);
            video.picture = "https://i.ytimg.com/vi/" + id + "/mqdefault.jpg";
            video.href = "https://www.youtube.com/watch?v=" + id;
            video.durationMs = clockMs(text(v.optJSONObject("lengthText")));
            if (video.durationMs == 0 && hasLiveBadge(v)) video.badge = "LIVE";
            videos.add(video);
        }
    }

    /** The token for the next page, it sits at the end of the result list */
    private static String youtubeContinuation(JSONObject data) {
        List<JSONObject> more = new ArrayList<>();
        collect(data, "continuationItemRenderer", more);
        for (int i = more.size() - 1; i >= 0; i--) {
            JSONObject endpoint = more.get(i).optJSONObject("continuationEndpoint");
            JSONObject command = endpoint == null ? null : endpoint.optJSONObject("continuationCommand");
            String token = command == null ? "" : command.optString("token");
            if (!token.isEmpty()) return token;
        }
        return null;
    }

    private static JSONObject youtubeSearch(String query) throws Exception {
        String sent = youtubeVersion;
        try {
            JSONObject data = youtubeSearch(query, sent);
            if (data.has("contents")) return data;
        } catch (Exception refused) {
            // Retried below with the version YouTube's own page uses
        }
        String current = currentYoutubeVersion();
        if (current == null || current.equals(sent)) throw new IllegalStateException("YouTube search failed");
        JSONObject data = youtubeSearch(query, current);
        youtubeVersion = current;
        return data;
    }

    private static JSONObject youtubeSearch(String query, String version) throws Exception {
        JSONObject body = new JSONObject().put("query", query).put("context", new JSONObject().put("client",
            new JSONObject().put("clientName", "WEB").put("clientVersion", version).put("hl", "en").put("gl", "US")));
        return new JSONObject(post("https://www.youtube.com/youtubei/v1/search?prettyPrint=false", body.toString(), null));
    }

    private static String currentYoutubeVersion() {
        try {
            Matcher m = Pattern.compile("\"INNERTUBE_CLIENT_VERSION\":\"([0-9.]+)\"")
                .matcher(get("https://www.youtube.com/?hl=en", DESKTOP_UA, "text/html"));
            return m.find() ? m.group(1) : null;
        } catch (Exception offline) {
            return null;
        }
    }

    private static final String TWITCH_CLIPS = "clips(first:12,after:$c,criteria:{period:LAST_MONTH,sort:VIEWS_DESC}){pageInfo{hasNextPage} edges{cursor node{slug title thumbnailURL viewCount durationSeconds createdAt}}}";
    private static final String TWITCH_VIDEOS = "videos(first:8,after:$v,type:ARCHIVE,sort:TIME){pageInfo{hasNextPage} edges{cursor node{id title previewThumbnailURL(width:640,height:360) lengthSeconds publishedAt viewCount}}}";

    private static void twitch(String query, Person[] channel, List<Video> videos, Cursors cursors) throws Exception {
        String search = "query($q:String!){searchFor(userQuery:$q,platform:\"web\"){channels{edges{item{... on User{login displayName profileImageURL(width:150) "
            + "followers{totalCount} stream{viewersCount title createdAt game{displayName} previewImageURL(width:640,height:360)}}}}}}}";
        JSONObject data = gql(search, new JSONObject().put("q", query));
        JSONArray edges = data.optJSONObject("searchFor") == null || data.getJSONObject("searchFor").optJSONObject("channels") == null ? new JSONArray()
            : data.getJSONObject("searchFor").getJSONObject("channels").optJSONArray("edges");
        JSONObject best = null;
        int bestScore = Integer.MAX_VALUE;
        for (int i = 0; edges != null && i < edges.length(); i++) {
            JSONObject user = edges.getJSONObject(i).optJSONObject("item");
            if (user == null) continue;
            // The closest name wins, so the creator beats their re-run channel and a typo still finds them
            int score = best(score(user.optString("displayName"), query), score(user.optString("login"), query));
            // A near miss with almost no followers is someone using a lookalike name, not the creator
            JSONObject following = user.optJSONObject("followers");
            if (score > 0 && (following == null ? 0 : following.optLong("totalCount")) < TWITCH_MIN_LOOKALIKE_FOLLOWERS) continue;
            if (score >= 0 && score < bestScore) { bestScore = score; best = user; }
        }
        if (best == null) return;
        String login = best.optString("login");
        Person p = new Person();
        p.service = "twitch";
        p.score = bestScore;
        p.name = best.optString("displayName", login);
        p.picture = best.optString("profileImageURL", null);
        p.href = "https://m.twitch.tv/" + login;
        JSONObject stream = best.optJSONObject("stream");
        p.live = stream != null;
        JSONObject followers = best.optJSONObject("followers");
        p.sub = p.live ? "Live now on Twitch" : join(followers == null ? "" : count(followers.optLong("totalCount"), "follower"), "Twitch");
        channel[0] = p;
        if (stream != null) {
            Video v = new Video();
            v.service = "twitch";
            v.kind = "live";
            v.owner = p.name;
            v.title = stream.optString("title", p.name + " is live");
            JSONObject game = stream.optJSONObject("game");
            v.meta = join(join(p.name, game == null ? "" : game.optString("displayName")), count(stream.optLong("viewersCount"), "viewer"));
            v.views = stream.optLong("viewersCount");
            v.picture = stream.optString("previewImageURL", null);
            v.href = p.href;
            v.badge = "LIVE";
            videos.add(v);
        }
        cursors.twitchLogin = login;
        cursors.twitchClipsMore = true;
        cursors.twitchVideosMore = true;
        twitchChannelPage(cursors, p.name, videos, videos);
    }

    private static void twitchMore(Cursors cursors, List<Video> clips, List<Video> broadcasts) throws Exception {
        twitchChannelPage(cursors, cursors.twitchLogin, clips, broadcasts);
    }

    /** The channel's most watched clips of the month and its past broadcasts, one page of each */
    private static void twitchChannelPage(Cursors cursors, String name, List<Video> clips, List<Video> broadcasts) throws Exception {
        if (cursors.twitchLogin == null) return;
        boolean wantClips = cursors.twitchClipsMore, wantVideos = cursors.twitchVideosMore;
        String query = "query($l:String!,$c:Cursor,$v:Cursor){user(login:$l){" + (wantClips ? TWITCH_CLIPS : "") + " " + (wantVideos ? TWITCH_VIDEOS : "") + "}}";
        JSONObject variables = new JSONObject().put("l", cursors.twitchLogin)
            .put("c", cursors.twitchClips == null ? JSONObject.NULL : cursors.twitchClips).put("v", cursors.twitchVideos == null ? JSONObject.NULL : cursors.twitchVideos);
        JSONObject user = gql(query, variables).optJSONObject("user");
        if (user == null) { cursors.twitchClipsMore = false; cursors.twitchVideosMore = false; return; }
        if (wantClips) {
            JSONObject connection = user.optJSONObject("clips");
            int rank = 0;
            for (JSONObject node : nodes(connection)) {
                Video v = new Video();
                v.service = "twitch";
                v.kind = "clip";
                v.owner = name;
                v.rank = 4 + rank++;
                v.title = node.optString("title");
                v.views = node.optLong("viewCount");
                v.publishedMs = isoMs(node.optString("createdAt"));
                v.meta = join(join(name, views(v.views)), "Clip");
                v.picture = node.optString("thumbnailURL", null);
                v.href = "https://m.twitch.tv/clip/" + node.optString("slug");
                v.durationMs = node.optLong("durationSeconds") * 1000;
                clips.add(v);
            }
            cursors.twitchClips = lastCursor(connection);
            cursors.twitchClipsMore = hasNext(connection) && cursors.twitchClips != null;
        }
        if (wantVideos) {
            JSONObject connection = user.optJSONObject("videos");
            int rank = 0;
            for (JSONObject node : nodes(connection)) {
                String thumb = node.optString("previewThumbnailURL", "");
                Video v = new Video();
                v.service = "twitch";
                v.kind = "broadcast";
                v.owner = name;
                v.rank = 4 + rank++;
                v.title = node.optString("title");
                v.views = node.optLong("viewCount");
                v.publishedMs = isoMs(node.optString("publishedAt"));
                v.meta = join(join(name, views(v.views)), "Past broadcast");
                // A broadcast still being recorded has Twitch's grey placeholder, the live card already covers it
                v.picture = thumb.contains("404_processing") ? null : thumb;
                v.href = "https://m.twitch.tv/videos/" + node.optString("id");
                v.durationMs = node.optLong("lengthSeconds") * 1000;
                broadcasts.add(v);
            }
            cursors.twitchVideos = lastCursor(connection);
            cursors.twitchVideosMore = hasNext(connection) && cursors.twitchVideos != null;
        }
    }

    /** Twitch's own video search, past broadcasts from anyone whose title fits the search */
    private static void twitchSearch(String query, String after, List<Video> videos, Cursors cursors) throws Exception {
        String search = "query($q:String!,$a:String){searchFor(userQuery:$q,platform:\"web\",target:{index:VOD,cursor:$a}){videos{cursor edges{item{... on Video{"
            + "id title lengthSeconds viewCount createdAt previewThumbnailURL(width:640,height:360) owner{login displayName}}}}}}}";
        JSONObject data;
        try {
            data = gql(search, new JSONObject().put("q", query).put("a", after == null ? JSONObject.NULL : after));
        } catch (Exception olderSchema) {
            // Twitch has changed how its search pages before, the first page alone still adds results
            if (after != null) { cursors.twitchSearch = null; return; }
            data = gql("query($q:String!){searchFor(userQuery:$q,platform:\"web\"){videos{cursor edges{item{... on Video{"
                + "id title lengthSeconds viewCount createdAt previewThumbnailURL(width:640,height:360) owner{login displayName}}}}}}}", new JSONObject().put("q", query));
        }
        JSONObject search2 = data.optJSONObject("searchFor");
        JSONObject found = search2 == null ? null : search2.optJSONObject("videos");
        JSONArray edges = found == null ? null : found.optJSONArray("edges");
        int start = after == null ? 6 : 26;
        for (int i = 0; edges != null && i < edges.length(); i++) {
            JSONObject node = edges.getJSONObject(i).optJSONObject("item");
            if (node == null || node.optString("id").isEmpty()) continue;
            JSONObject owner = node.optJSONObject("owner");
            String name = owner == null ? "" : owner.optString("displayName", owner.optString("login"));
            String thumb = node.optString("previewThumbnailURL", "");
            Video v = new Video();
            v.service = "twitch";
            v.kind = "broadcast";
            v.owner = name;
            v.rank = start + i;
            v.title = node.optString("title");
            v.views = node.optLong("viewCount");
            v.publishedMs = isoMs(node.optString("createdAt"));
            v.meta = join(join(name, views(v.views)), "Past broadcast");
            v.picture = thumb.contains("404_processing") ? null : thumb;
            v.href = "https://m.twitch.tv/videos/" + node.optString("id");
            v.durationMs = node.optLong("lengthSeconds") * 1000;
            videos.add(v);
        }
        String next = found == null ? "" : found.optString("cursor");
        cursors.twitchSearch = next.isEmpty() || next.equals(after) || videos.isEmpty() ? null : next;
    }

    private static void patreon(String query, Person[] creator, List<Video> videos, Cursors cursors) throws Exception {
        JSONObject data = new JSONObject(get("https://www.patreon.com/api/search?q=" + Uri.encode(query) + "&json-api-version=1.0"));
        JSONArray list = data.optJSONArray("data");
        JSONObject chosen = null;
        String campaign = null;
        int bestScore = Integer.MAX_VALUE;
        for (int i = 0; list != null && i < list.length(); i++) {
            String id = list.getJSONObject(i).optString("id");
            JSONObject a = list.getJSONObject(i).optJSONObject("attributes");
            if (a == null || a.optBoolean("is_nsfw") || !a.optString("url").startsWith("https://www.patreon.com/")) continue;
            JSONObject posted = a.optJSONObject("post_statistics");
            long posts = posted == null ? PATREON_MIN_POSTS : posted.optLong("total");
            int score = patreonScore(a.optString("name"), a.optString("creator_name"), a.optString("url"), posts, query);
            if (score >= 0 && score < bestScore) { bestScore = score; chosen = a; campaign = id.startsWith("campaign_") ? id.substring(9) : id; }
        }
        if (chosen == null) return;
        JSONObject a = chosen;
        Person p = new Person();
        p.service = "patreon";
        p.score = bestScore;
        p.name = a.optString("name");
        p.picture = a.optString("avatar_photo_url", null);
        p.href = a.optString("url");
        JSONObject stats = a.optJSONObject("post_statistics");
        p.sub = join(stats == null ? "" : count(stats.optLong("total"), "post"), "Patreon");
        creator[0] = p;
        if (campaign == null || !campaign.matches("\\d+")) return;
        String first = "https://www.patreon.com/api/posts?filter%5Bcampaign_id%5D=" + campaign
            + "&filter%5Bcontains_exclusive_posts%5D=true&filter%5Bis_draft%5D=false&sort=-published_at&page%5Bcount%5D=30"
            + "&fields%5Bpost%5D=title,url,published_at,post_type,image&json-api-version=1.0";
        patreonPage(first, p.name, videos, cursors);
    }

    /** One page of the creator's posts, only the videos are kept, a post for patrons opens to the sign in kept in Aux's browser */
    private static void patreonPage(String url, String creator, List<Video> videos, Cursors cursors) throws Exception {
        JSONObject data = new JSONObject(get(url));
        JSONArray list = data.optJSONArray("data");
        int start = videos.size();
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject a = list.getJSONObject(i).optJSONObject("attributes");
            if (a == null || !isPatreonVideo(a.optString("post_type"))) continue;
            String href = a.optString("url");
            if (!href.startsWith("https://www.patreon.com/")) continue;
            Video v = new Video();
            v.service = "patreon";
            v.owner = creator;
            v.rank = 2 + start + i / 3;
            v.title = a.optString("title");
            JSONObject image = a.optJSONObject("image");
            String picture = image == null ? "" : image.optString("large_url", image.optString("url"));
            v.picture = picture.startsWith("https://") ? picture : null;
            v.publishedMs = isoMs(a.optString("published_at"));
            v.meta = join(join(creator, "Patreon"), v.publishedMs > 0 ? LibraryPages.ago(v.publishedMs) : "");
            v.href = href;
            videos.add(v);
        }
        JSONObject links = data.optJSONObject("links");
        String next = links == null ? "" : links.optString("next");
        // Only Patreon's own posts address is followed
        cursors.patreon = next.startsWith("https://www.patreon.com/api/posts?") ? next : null;
    }

    static boolean isPatreonVideo(String postType) {
        return postType != null && (postType.startsWith("video") || postType.startsWith("livestream"));
    }

    /** Twitch and Patreon dates, 2025-11-28T17:00:41Z or with a fraction and an offset */
    static long isoMs(String iso) {
        if (iso == null || iso.isEmpty()) return 0;
        for (String pattern : new String[]{"yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX"}) {
            try { return new java.text.SimpleDateFormat(pattern, Locale.US).parse(iso).getTime(); } catch (Exception other) { /* the next pattern */ }
        }
        return 0;
    }

    /** "6 hours ago", "3 weeks ago", "Streamed 2 years ago" as a rough time */
    static long agoMs(String text) {
        Matcher m = Pattern.compile("(\\d+)\\s+(second|minute|hour|day|week|month|year)").matcher(text == null ? "" : text);
        if (!m.find()) return 0;
        long n = Long.parseLong(m.group(1));
        long unit;
        switch (m.group(2)) {
            case "second": unit = 1000L; break;
            case "minute": unit = 60_000L; break;
            case "hour": unit = 3_600_000L; break;
            case "day": unit = 86_400_000L; break;
            case "week": unit = 7 * 86_400_000L; break;
            case "month": unit = 30 * 86_400_000L; break;
            default: unit = 365 * 86_400_000L;
        }
        return System.currentTimeMillis() - n * unit;
    }

    /** "1,200,873 views" as a number */
    static long viewCount(String text) {
        String digits = text == null ? "" : text.replaceAll("[^0-9]", "");
        try { return digits.isEmpty() ? 0 : Long.parseLong(digits); } catch (NumberFormatException tooLong) { return 0; }
    }

    private static String lastCursor(JSONObject connection) {
        JSONArray edges = connection == null ? null : connection.optJSONArray("edges");
        if (edges == null) return null;
        for (int i = edges.length() - 1; i >= 0; i--) {
            JSONObject edge = edges.optJSONObject(i);
            String cursor = edge == null || edge.isNull("cursor") ? "" : edge.optString("cursor");
            if (!cursor.isEmpty()) return cursor;
        }
        return null;
    }

    private static boolean hasNext(JSONObject connection) {
        JSONObject info = connection == null ? null : connection.optJSONObject("pageInfo");
        return info != null && info.optBoolean("hasNextPage");
    }

    // What counts as the creator being searched for

    static String norm(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replace("&", "and").replaceAll("[^\\p{L}\\p{N}]", "");
    }

    static boolean exact(String name, String query) {
        return !norm(query).isEmpty() && norm(name).equals(norm(query));
    }

    /** The name is the search, or close to it allowing for typos, so a channel row never shows a stranger */
    static boolean matches(String name, String query) { return score(name, query) >= 0; }

    /** How far a name is from the search, 0 is the same name, -1 is someone else */
    static int score(String name, String query) {
        String n = norm(name), q = norm(query);
        if (n.isEmpty() || q.isEmpty()) return -1;
        if (n.equals(q)) return 0;
        int whole = distance(n, q);
        if (whole <= typos(Math.min(n.length(), q.length()))) return whole * 2;
        String longer = n.length() >= q.length() ? n : q, shorter = longer == n ? q : n;
        // One holds the other, like a channel named after the show plus its network, but not a long unrelated title
        if (shorter.length() < 4 || shorter.length() * 2 < longer.length()) return -1;
        int extra = (longer.length() - shorter.length() + 2) / 3;
        if (longer.contains(shorter)) return 2 + extra;
        // A typo inside a longer name is only forgiven for long searches, short ones find strangers that way
        if (shorter.length() < 9) return -1;
        int closest = Integer.MAX_VALUE;
        for (int size = shorter.length() - 1; size <= shorter.length() + 1; size++)
            for (int at = 0; at + size <= longer.length(); at++) closest = Math.min(closest, distance(longer.substring(at, at + size), shorter));
        return closest <= Math.max(1, typos(shorter.length()) / 2) ? 3 + closest * 2 + extra : -1;
    }

    /**
     * Patreon's search returns loose relatives like fan pages, so only a page named the search or with it as its address
     * counts, never a longer name holding it, and a page with almost nothing posted is skipped
     */
    static int patreonScore(String name, String creator, String url, long posts, String query) {
        if (posts < PATREON_MIN_POSTS) return -1;
        String address = url == null ? "" : url.substring(url.lastIndexOf('/') + 1);
        return best(best(close(name, query), close(creator, query)), close(address, query));
    }

    /** The whole name is the search allowing for typos, with no extra words around it */
    static int close(String name, String query) {
        String n = norm(name), q = norm(query);
        if (n.isEmpty() || q.isEmpty()) return -1;
        int whole = distance(n, q);
        return whole <= typos(Math.min(n.length(), q.length())) ? whole * 2 : -1;
    }

    /** Typos forgiven for a name this long: none for short names, more as they grow */
    private static int typos(int length) { return length < 4 ? 0 : length < 7 ? 1 : length < 12 ? 2 : 3; }

    private static int best(int a, int b) { return a < 0 ? b : b < 0 ? a : Math.min(a, b); }

    /** Letters added, removed, changed or swapped to turn one name into the other */
    static int distance(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) d[i][0] = i;
        for (int j = 0; j <= b.length(); j++) d[0][j] = j;
        for (int i = 1; i <= a.length(); i++)
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
            }
        return d[a.length()][b.length()];
    }


    // Page markup

    private static String render(Results r, Feed feed) {
        StringBuilder out = new StringBuilder();
        if (r.people.isEmpty() && feed.waiting.isEmpty()) {
            return r.failed > 0 ? "<div class=empty><b>Couldn't search right now</b><br>Check the phone's connection and try again</div>"
                : "<div class=empty><b>Nothing found</b><br>Try another name or spelling</div>";
        }
        if (!r.people.isEmpty()) {
            out.append("<h2>Channels</h2><div class=people>");
            for (Person p : r.people) {
                out.append("<a class=person href='").append(LibraryPages.esc(p.href)).append("'><span class='av").append(p.live ? " live" : "").append("'>");
                if (p.picture != null) out.append("<img src='").append(LibraryPages.esc(p.picture)).append("' alt='' onerror=\"this.style.display='none'\">");
                out.append("<span class=svc>").append(LibraryPages.mark(p.service)).append("</span></span><span class=pi><b>").append(LibraryPages.esc(p.name))
                    .append("</b><span").append(p.live ? " class=on" : "").append(">").append(LibraryPages.esc(p.sub)).append("</span></span></a>");
            }
            out.append("</div>");
        }
        out.append("<h2>Results</h2>");
        filters(out);
        out.append("<div class=grid id=feed>");
        synchronized (feed) { for (Video v : take(feed)) card(out, v); }
        out.append("</div>");
        boolean more;
        synchronized (feed) { more = !feed.waiting.isEmpty() || feed.cursors.any(); }
        if (more) out.append("<div id=more class=wait data-feed='").append(feed.id).append("'>Loading more</div>");
        return out.toString();
    }

    /** Chips that narrow the one mixed feed without splitting it */
    static void filters(StringBuilder out) {
        out.append("<div class='chips filters'><a class='chip on' data-f=all>All</a>");
        out.append("<a class=chip data-f=live>Live now</a><a class=chip data-f=short>Under 10 min</a>")
            .append("<a class=chip data-f=youtube>YouTube</a><a class=chip data-f=twitch>Twitch</a><a class=chip data-f=patreon>Patreon</a></div>");
    }

    /** What the filter chips read: the site, the kind of result and its length in seconds, 0 when unknown */
    static String kind(Video v) {
        if ("LIVE".equals(v.badge)) return "live";
        if ("patreon".equals(v.service)) return "post";
        return v.kind;
    }

    private static void card(StringBuilder out, Video v) {
        out.append("<a class=card data-s=").append(v.service).append(" data-k=").append(kind(v)).append(" data-d=").append(v.durationMs / 1000)
            .append(" href='").append(LibraryPages.esc(v.href)).append("'><div class=thumb>");
        if (v.picture != null) out.append("<img loading=lazy src='").append(LibraryPages.esc(v.picture)).append("' alt='' onerror=\"this.style.display='none'\">");
        else out.append("<span class=nopic>").append(LibraryPages.mark(v.service)).append("</span>");
        if (v.badge != null) out.append("<span class=livebadge>").append(v.badge).append("</span>");
        else if (v.durationMs > 0) out.append("<span class=dur>").append(clock(v.durationMs)).append("</span>");
        out.append("<span class=svcm>").append(LibraryPages.mark(v.service)).append("</span></div><div class=t>").append(LibraryPages.esc(v.title))
            .append("</div><div class=m>").append(LibraryPages.esc(v.meta)).append("</div></a>");
    }

    // Small helpers

    private static JSONObject gql(String query, JSONObject variables) throws Exception {
        String body = new JSONObject().put("query", query).put("variables", variables).toString();
        JSONObject reply = new JSONObject(post("https://gql.twitch.tv/gql", body, TWITCH_CLIENT));
        JSONObject data = reply.optJSONObject("data");
        if (data == null) throw new IllegalStateException("Twitch search failed");
        return data;
    }

    private static List<JSONObject> nodes(JSONObject connection) {
        List<JSONObject> out = new ArrayList<>();
        JSONArray edges = connection == null ? null : connection.optJSONArray("edges");
        for (int i = 0; edges != null && i < edges.length(); i++) {
            JSONObject node = edges.optJSONObject(i) == null ? null : edges.optJSONObject(i).optJSONObject("node");
            if (node != null) out.add(node);
        }
        return out;
    }

    private static void collect(Object node, String key, List<JSONObject> out) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                Object v = o.opt(k);
                if (k.equals(key) && v instanceof JSONObject) out.add((JSONObject) v);
                else collect(v, key, out);
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) collect(a.opt(i), key, out);
        }
    }

    /** The channel's @handle without the @, YouTube puts it in one field and the subscriber count in the other */
    private static String handle(JSONObject channel) {
        for (String field : new String[]{"subscriberCountText", "videoCountText"}) {
            String value = text(channel.optJSONObject(field));
            if (value.startsWith("@")) return value.substring(1);
        }
        return "";
    }

    private static boolean hasLiveBadge(JSONObject video) {
        String raw = video.toString();
        return raw.contains("BADGE_STYLE_TYPE_LIVE_NOW");
    }

    private static String text(JSONObject value) {
        if (value == null) return "";
        if (value.has("simpleText")) return value.optString("simpleText");
        JSONArray runs = value.optJSONArray("runs");
        StringBuilder out = new StringBuilder();
        for (int i = 0; runs != null && i < runs.length(); i++) out.append(runs.optJSONObject(i) == null ? "" : runs.optJSONObject(i).optString("text"));
        return out.toString();
    }

    private static String picture(JSONObject thumbnail) {
        JSONArray list = thumbnail == null ? null : thumbnail.optJSONArray("thumbnails");
        if (list == null || list.length() == 0) return null;
        String url = list.optJSONObject(list.length() - 1).optString("url");
        return url.startsWith("//") ? "https:" + url : url;
    }

    private static String join(String a, String b) {
        if (a == null || a.isEmpty()) return b == null ? "" : b;
        if (b == null || b.isEmpty()) return a;
        return a + " · " + b;
    }

    static long clockMs(String clock) {
        if (clock == null || !clock.matches("\\d+(:\\d{1,2}){1,2}")) return 0;
        long total = 0;
        for (String part : clock.split(":")) total = total * 60 + Long.parseLong(part);
        return total * 1000;
    }

    private static String clock(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private static String count(long n, String word) {
        String number = n >= 1_000_000 ? String.format(Locale.US, n >= 10_000_000 ? "%.0fM" : "%.1fM", n / 1e6)
            : n >= 1000 ? String.format(Locale.US, n >= 10_000 ? "%.0fK" : "%.1fK", n / 1e3) : String.valueOf(n);
        return number + " " + word + (n == 1 ? "" : "s");
    }

    private static String views(long n) { return count(n, "view"); }

    private static String get(String url) throws Exception { return get(url, UA, "application/json"); }

    private static String get(String url, String agent, String accept) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", agent);
        c.setRequestProperty("Accept", accept);
        return read(c);
    }

    private static String post(String url, String body, String twitchClient) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setDoOutput(true);
        c.setRequestMethod("POST");
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Content-Type", "application/json");
        if (twitchClient != null) c.setRequestProperty("Client-ID", twitchClient);
        try (OutputStream out = c.getOutputStream()) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
        return read(c);
    }

    private static String read(HttpURLConnection c) throws Exception {
        try {
            if (c.getResponseCode() / 100 != 2) throw new IllegalStateException("HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[16384];
                for (int n; (n = in.read(buffer)) > 0; ) bytes.write(buffer, 0, n);
                return bytes.toString("UTF-8");
            }
        } finally { c.disconnect(); }
    }

    private UnifiedSearch() {}
}
