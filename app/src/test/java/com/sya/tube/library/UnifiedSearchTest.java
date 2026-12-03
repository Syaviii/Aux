package com.sya.tube.library;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class UnifiedSearchTest {
    @Test public void sameNameMatches() {
        assertTrue(UnifiedSearch.matches("ohnePixel", "ohnepixel"));
        assertTrue(UnifiedSearch.matches("The Walking Dead", "the walking dead"));
        assertTrue(UnifiedSearch.matches("Dan and Phil", "dan & phil"));
    }

    @Test public void closeNamesMatch() {
        assertTrue(UnifiedSearch.matches("ohnePixel247", "ohnepixel"));
        assertTrue(UnifiedSearch.matches("The Walking Dead on AMC", "walking dead"));
    }

    @Test public void strangersDoNotMatch() {
        assertFalse(UnifiedSearch.matches("Walking Dead Fan Theories and Lore Explained", "walking dead"));
        assertFalse(UnifiedSearch.matches("Dan", "dan and phil"));
        assertFalse(UnifiedSearch.matches("", "x"));
    }

    @Test public void typosStillFindTheCreator() {
        assertTrue(UnifiedSearch.matches("ohnePixel", "ohnpixel"));
        assertTrue(UnifiedSearch.matches("ohnePixel", "ohenpixel"));
        assertTrue(UnifiedSearch.matches("The Walking Dead", "the walkng dead"));
        assertTrue(UnifiedSearch.matches("The Walking Dead on AMC", "walkin dead"));
        assertTrue(UnifiedSearch.matches("Dan and Phil", "dan n phil"));
        assertFalse(UnifiedSearch.matches("Mrbeast", "markiplier"));
        assertFalse(UnifiedSearch.matches("abc", "abd"));
        assertFalse(UnifiedSearch.matches("Pre-Omnixel", "ohnpixel"));
        assertFalse(UnifiedSearch.matches("Hasani Walker", "hasanbi"));
        assertTrue(UnifiedSearch.matches("HasanAbi", "hasanbi"));
    }

    @Test public void closestNameRanksFirst() {
        int creator = UnifiedSearch.score("ohnepixel", "ohnepixel");
        int rerun = UnifiedSearch.score("ohnepixel247", "ohnepixel");
        int lookalike = UnifiedSearch.score("onepixel_", "ohnepixel");
        assertTrue(creator < rerun && creator < lookalike);
        int typo = UnifiedSearch.score("ohnepixel", "ohnpixel"), typoRerun = UnifiedSearch.score("ohnepixel247", "ohnpixel");
        assertTrue(typo >= 0 && (typoRerun < 0 || typo < typoRerun));
    }

    @Test public void exactBeatsContains() {
        assertTrue(UnifiedSearch.exact("ohnepixel", "ohnePixel"));
        assertFalse(UnifiedSearch.exact("ohnepixel247", "ohnepixel"));
    }

    @Test public void patreonSkipsFanPagesAndPlaceholders() {
        assertTrue(UnifiedSearch.patreonScore("markiplierSINGSbadly", "markiplierSINGSbadly", "https://www.patreon.com/MarkiplierFAM", 18, "markiplier") < 0);
        assertTrue(UnifiedSearch.patreonScore("The Walking Dead Talk Through ", "", "https://www.patreon.com/WalkingDeadTalkThroug", 72, "the walking dead") < 0);
        assertTrue(UnifiedSearch.patreonScore("mrbeast", "mrbeast", "https://www.patreon.com/mrbeast47", 1, "mrbeast") < 0);
    }

    @Test public void patreonFindsTheCreatorByNameOrAddress() {
        assertEquals(0, UnifiedSearch.patreonScore("Philosophy Tube", "", "https://www.patreon.com/PhilosophyTube", 807, "philosophy tube"));
        assertEquals(0, UnifiedSearch.patreonScore("Kurzgesagt – In a Nutshell", "", "https://www.patreon.com/Kurzgesagt", 538, "kurzgesagt"));
        assertTrue(UnifiedSearch.patreonScore("LEMMiNO", "", "https://www.patreon.com/lemmino", 67, "lemino") > 0);
    }

    @Test public void readsYouTubeLengths() {
        assertEquals(7 * 3600_000L + 13 * 60_000 + 45_000, UnifiedSearch.clockMs("7:13:45"));
        assertEquals(65_000, UnifiedSearch.clockMs("1:05"));
        assertEquals(0, UnifiedSearch.clockMs("LIVE"));
    }

    @Test public void patreonVideoPostsAreKept() {
        assertTrue(UnifiedSearch.isPatreonVideo("video_embed"));
        assertTrue(UnifiedSearch.isPatreonVideo("video_external_file"));
        assertTrue(UnifiedSearch.isPatreonVideo("livestream_youtube"));
        assertFalse(UnifiedSearch.isPatreonVideo("image_file"));
        assertFalse(UnifiedSearch.isPatreonVideo("text_only"));
        assertFalse(UnifiedSearch.isPatreonVideo(null));
    }

    @Test public void titlesWithTheSearchRankHigher() {
        assertEquals(1.0, UnifiedSearch.titleMatch("Kurzgesagt reacts to black holes", "kurzgesagt black holes"), 0.001);
        assertEquals(0.0, UnifiedSearch.titleMatch("Minecraft speedrun", "kurzgesagt"), 0.001);
        assertTrue(UnifiedSearch.titleMatch("Black hole explained", "black holes") > 0);
    }

    @Test public void theCreatorsVideoBeatsAStrangersOne() {
        java.util.Set<String> creators = new java.util.HashSet<>(java.util.Collections.singletonList(UnifiedSearch.norm("Kurzgesagt – In a Nutshell")));
        UnifiedSearch.Video own = new UnifiedSearch.Video();
        own.service = "patreon"; own.title = "Dying Is Complicated"; own.owner = "Kurzgesagt – In a Nutshell"; own.rank = 5;
        UnifiedSearch.Video stranger = new UnifiedSearch.Video();
        stranger.service = "twitch"; stranger.title = "live inclusiva"; stranger.owner = "randomstreamer"; stranger.rank = 5;
        assertTrue(UnifiedSearch.relevance(own, "kurzgesagt", creators) > UnifiedSearch.relevance(stranger, "kurzgesagt", creators));
    }

    @Test public void youtubeCountsAndAgesAreRead() {
        assertEquals(1_200_873, UnifiedSearch.viewCount("1,200,873 views"));
        long weekAgo = System.currentTimeMillis() - 7 * 86_400_000L;
        assertTrue(Math.abs(UnifiedSearch.agoMs("1 week ago") - weekAgo) < 5000);
        assertEquals(0, UnifiedSearch.agoMs(""));
    }
}
