package com.example.hotdeal;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import com.example.hotdeal.UsedMarket.Market;
import com.example.hotdeal.UsedMarket.Offer;
import com.example.hotdeal.UsedMarket.Product;
import com.example.hotdeal.UsedMarket.Source;
import com.example.hotdeal.UsedMarket.State;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class UsedListingHistoryTests {
    private static final Instant NOW = Instant.parse("2026-12-28T09:00:00Z");
    private static final Product PRODUCT = new Product("ps5-pro", "PS5 Pro", "게임기", "PS5 Pro", List.of(), List.of());
    private static final String AREA = "231:합정동";

    @Test
    void comparesTheSameWeekdayThroughTheSameTimeAndCountsEachNewListingOnce(@TempDir Path directory) {
        var data = new LocalData(directory.toString(), JsonMapper.builder().build());
        var history = new UsedListingHistory(data);
        observe(history, AREA, "2026-12-21T08:00:00Z",
                offer("last-week", "2026-12-21T01:00:00Z"));
        observe(history, AREA, "2026-12-14T09:00:00Z",
                offer("two-weeks-a", "2026-12-14T06:00:00Z"), offer("two-weeks-b", "2026-12-14T08:00:00Z"),
                offer("two-weeks-late", "2026-12-14T08:45:00Z"));
        observe(history, AREA, "2026-12-27T08:00:00Z", offer("yesterday", "2026-12-27T06:00:00Z"));
        observe(history, "392:역삼1동", "2026-12-07T08:00:00Z", offer("other-area", "2026-12-07T01:00:00Z"));

        var midnight = offer("midnight-kst", "2026-12-27T15:00:00Z");
        var bumped = new Offer(Market.DAANGN, "PS5 Pro 본체", 1_200_000, "https://example.test/bumped", "",
                Instant.parse("2026-12-27T14:59:00Z"), false, Instant.parse("2026-12-28T06:00:00Z"));
        var accessory = new Offer(Market.DAANGN, "PS5 Pro 콘솔 커버", 50_000, "https://example.test/cover", "",
                Instant.parse("2026-12-28T05:00:00Z"));
        observe(history, AREA, "2026-12-28T06:30:00Z", midnight, bumped, accessory,
                offer("gone-by-next-poll", "2026-12-28T05:00:00Z"));
        observe(history, AREA, "2026-12-28T08:30:00Z", midnight, offer("through-cutoff", "2026-12-28T07:30:00Z"),
                offer("after-cutoff", "2026-12-28T08:15:00Z"));

        var trend = new UsedListingHistory(data).trend(PRODUCT, AREA, NOW);
        assertEquals(3, trend.count());
        assertEquals(1.5, trend.average());
        assertEquals(2, trend.sampleDays());
        assertEquals("17:00", trend.until());
        assertEquals(1.5, trend.increase());
    }

    @Test
    void distinguishesAConfirmedZeroFromAnUnobservedDay(@TempDir Path directory) {
        var history = new UsedListingHistory(new LocalData(directory.toString(), JsonMapper.builder().build()));
        var undated = new Offer(Market.DAANGN, "PS5 Pro 본체", 1_200_000, "https://example.test/undated", "", null);
        observe(history, AREA, "2026-12-28T08:00:00Z", undated);
        assertNull(history.trend(PRODUCT, AREA, NOW));

        observe(history, AREA, "2026-12-28T08:30:00Z");
        var trend = history.trend(PRODUCT, AREA, NOW);
        assertEquals(0, trend.count());
        assertNull(trend.average());
        assertEquals(0, trend.sampleDays());
        assertEquals("17:30", trend.until());
        assertNull(history.trend(PRODUCT, "392:역삼1동", NOW));
    }

    private static void observe(UsedListingHistory history, String area, String checkedAt, Offer... offers) {
        history.observe(PRODUCT, area, new Source(Market.DAANGN, State.READY, Instant.parse(checkedAt), List.of(offers)), NOW);
    }

    private static Offer offer(String id, String postedAt) {
        return new Offer(Market.DAANGN, "PS5 Pro 본체", 1_200_000, "https://example.test/" + id, "", Instant.parse(postedAt));
    }
}
