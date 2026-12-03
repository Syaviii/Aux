package com.sya.tube.web;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.OptIn;
import androidx.webkit.Profile;
import androidx.webkit.ProfileStore;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import androidx.webkit.WebViewStartUpConfig;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.ArrayList;
import java.util.List;

/**
 * Starts WebView work at process start, while Android Auto is still bringing up the car screen.
 * Each step runs only when the installed WebView supports it, older WebViews simply skip it
 */
public final class WebWarmUp {
    private static final String[] ORIGINS = {"https://m.youtube.com", "https://www.youtube.com", "https://i.ytimg.com", "https://yt3.ggpht.com",
        "https://m.twitch.tv", "https://gql.twitch.tv", "https://usher.ttvnw.net", "https://www.patreon.com"};
    // A page fetched ahead is kept by WebView for a few minutes, asking again sooner would only spend data
    private static final long PREFETCH_KEEP_MS = 4 * 60_000;
    private static final java.util.Map<String, Long> prefetched = new java.util.HashMap<>();
    private static final Executor BACKGROUND = Executors.newSingleThreadExecutor(r -> new Thread(r, "TubeWebWarmUp"));
    private static boolean started;
    private static boolean ready;
    private static final List<Runnable> waiting = new ArrayList<>();

    public static void whenReady(Runnable action) {
        if (ready) new Handler(Looper.getMainLooper()).post(action);
        else waiting.add(action);
    }

    private static void complete(String homeUrl) {
        warm(homeUrl);
        ready = true;
        Handler main = new Handler(Looper.getMainLooper());
        List<Runnable> actions = new ArrayList<>(waiting);
        waiting.clear();
        for (Runnable action : actions) main.post(action);
    }

    public static void start(Context context, String homeUrl) {
        if (started) return;
        started = true;
        Context app = context.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        try {
            // Loads Chromium off the main thread so the car activity's WebView constructor does not pay for it
            WebViewCompat.startUpWebView(app, new WebViewStartUpConfig.Builder(BACKGROUND).build(), new androidx.webkit.WebViewOutcomeReceiver<androidx.webkit.WebViewStartUpResult, androidx.webkit.WebViewStartupException>() {
                @Override public void onResult(androidx.webkit.WebViewStartUpResult result) { main.post(() -> complete(homeUrl)); }
                @Override public void onError(androidx.webkit.WebViewStartupException error) { main.post(() -> complete(homeUrl)); }
            });
        } catch (Throwable unsupported) {
            main.post(() -> complete(homeUrl));
        }
    }

    // PROFILE_URL_PREFETCH is the PREFETCH_URL_V5 feature lint asks for, it only knows it by the older name
    @android.annotation.SuppressLint("RequiresFeature")
    @OptIn(markerClass = {Profile.ExperimentalWarmUpRendererProcess.class, Profile.ExperimentalPreconnect.class, Profile.ExperimentalUrlPrefetch.class})
    private static void warm(String homeUrl) {
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return;
            Profile profile = ProfileStore.getInstance().getOrCreateProfile(Profile.DEFAULT_PROFILE_NAME);
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WARM_UP_RENDERER_PROCESS)) profile.warmUpRendererProcess();
            if (WebViewFeature.isFeatureSupported(WebViewFeature.PRECONNECT)) for (String origin : ORIGINS) profile.preconnect(origin);
            if (homeUrl != null && homeUrl.startsWith("https://") && WebViewFeature.isFeatureSupported(WebViewFeature.PROFILE_URL_PREFETCH)) {
                profile.prefetchUrlAsync(homeUrl, null, BACKGROUND, new androidx.webkit.WebViewOutcomeReceiver<Void, androidx.webkit.PrefetchException>() {
                    @Override public void onResult(Void ignored) {}
                    @Override public void onError(androidx.webkit.PrefetchException error) {}
                });
            }
            debug("warm renderer=" + WebViewFeature.isFeatureSupported(WebViewFeature.WARM_UP_RENDERER_PROCESS) + " preconnect=" + WebViewFeature.isFeatureSupported(WebViewFeature.PRECONNECT) + " prefetch=" + WebViewFeature.isFeatureSupported(WebViewFeature.PROFILE_URL_PREFETCH));
        } catch (Throwable error) {
            debug("warm failed " + error.getClass().getSimpleName());
        }
    }

    /**
     * Fetches pages the driver is likely to open next, a tap on one then starts from WebView's prefetch cache instead of
     * waiting on YouTube. Called from any thread, it does nothing on WebViews without prefetch
     */
    @android.annotation.SuppressLint("RequiresFeature")
    @OptIn(markerClass = Profile.ExperimentalUrlPrefetch.class)
    public static void prefetch(List<String> urls) {
        if (urls == null || urls.isEmpty()) return;
        new Handler(Looper.getMainLooper()).post(() -> {
            if (!ready) return;
            try {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) || !WebViewFeature.isFeatureSupported(WebViewFeature.PROFILE_URL_PREFETCH)) return;
                Profile profile = ProfileStore.getInstance().getOrCreateProfile(Profile.DEFAULT_PROFILE_NAME);
                long now = android.os.SystemClock.elapsedRealtime();
                for (String url : urls) {
                    if (url == null || !url.startsWith("https://m.youtube.com/watch")) continue;
                    Long last = prefetched.get(url);
                    if (last != null && now - last < PREFETCH_KEEP_MS) continue;
                    prefetched.put(url, now);
                    profile.prefetchUrlAsync(url, null, BACKGROUND, new androidx.webkit.WebViewOutcomeReceiver<Void, androidx.webkit.PrefetchException>() {
                        @Override public void onResult(Void ignored) { debug("prefetched " + url); }
                        @Override public void onError(androidx.webkit.PrefetchException error) { debug("prefetch failed " + error.getMessage()); }
                    });
                }
            } catch (Throwable unsupported) {
                debug("prefetch unavailable " + unsupported.getClass().getSimpleName());
            }
        });
    }

    private static void debug(String message) {
        if (com.thekirankumar.youtubeauto2.BuildConfig.DEBUG) android.util.Log.i("TubeNativeMetrics", "stage " + message.replace(' ', '_') + " elapsed=" + android.os.SystemClock.elapsedRealtime());
    }

    private WebWarmUp() {}
}
