package com.sya.tube.library;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class RecentSearchesTest {
    @Test public void newestComesFirstAndRepeatsMoveUp() {
        List<String> next = RecentSearches.merge(Arrays.asList("veritasium", "Kurzgesagt", "ludwig"), "kurzgesagt");
        assertEquals(Arrays.asList("kurzgesagt", "veritasium", "ludwig"), next);
    }

    @Test public void onlyTheLatestAreKept() {
        List<String> many = Arrays.asList("a", "b", "c", "d", "e", "f", "g", "h");
        List<String> next = RecentSearches.merge(many, "new");
        assertEquals(RecentSearches.KEEP, next.size());
        assertEquals("new", next.get(0));
        assertEquals("g", next.get(next.size() - 1));
    }
}
