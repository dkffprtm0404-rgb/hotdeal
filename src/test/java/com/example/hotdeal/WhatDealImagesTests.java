package com.example.hotdeal;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WhatDealImagesTests {

    private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");
    private static final JsonMapper MAPPER = JsonMapper.builder().findAndAddModules().build();

    @Test
    void backfillsAllPagesAndPreservesExistingDealEvidence() {
        var arca = post("arca", "101");
        var fmkorea = post("fmkorea", "102");
        var ruliweb = post("ruliweb", "103");
        var wrongId = post("ppomppu", "104");
        var quasarzone = post("quasarzone", "105");
        var webp = post("arca", "106");
        var nonImage = post("clien", "107");
        var traversal = post("fmkorea", "108");
        var groups = List.of(new DealGroups.Group("all",
                List.of(arca, fmkorea, ruliweb, wrongId, quasarzone, webp, nonImage, traversal)));
        var clock = new TestClock();
        var requests = new ArrayList<URI>();
        var images = new WhatDealImages(null, MAPPER, clock, false, (uri, limit, accept) -> {
            requests.add(uri);
            assertEquals("application/json", accept);
            if (uri.getQuery().endsWith("page=1")) {
                return ok("""
                        {"success":true,"data":[
                          {"id":"arca_101","thumbnail":"https://whatdeal.kr/static/thumbcache/arca_101.jpg"},
                          {"id":"fmkorea_102","thumbnail":"https://image.fmkorea.com.evil.test/files/attach/1.jpg",
                           "images":"https://image.fmkorea.com/./files/attach/item.webp"},
                          {"id":"ruliweb_103","thumbnail":"https://i3.ruliweb.com/img/26/item.webp"},
                          {"id":"ppomppu_104","thumbnail":"https://whatdeal.kr/static/thumbcache/arca_101.jpg"},
                          {"id":"arca_106","thumbnail":"https://whatdeal.kr/static/thumbcache/arca_106.webp"},
                          {"id":"clien_107","thumbnail":"https://whatdeal.kr/static/thumbcache/clien_107.js"},
                          {"id":"fmkorea_108","thumbnail":"https://image.fmkorea.com/files/attach/../../logo.webp"}
                        ],"pagination":{"has_more":true}}
                        """);
            }
            return ok("""
                    {"success":true,"data":[
                      {"id":"quasarzone_sale_105","thumbnail":"https://img2.quasarzone.com/editor/item.webp"}
                    ],"pagination":{"has_more":false}}
                    """);
        });

        images.refresh(groups);
        assertEquals(2, requests.size());
        assertEquals("https://whatdeal.kr/static/thumbcache/arca_101.jpg", images.view().get(arca.id()));
        assertEquals("https://image.fmkorea.com/files/attach/item.webp", images.view().get(fmkorea.id()));
        assertEquals("https://i3.ruliweb.com/img/26/item.webp", images.view().get(ruliweb.id()));
        assertEquals("https://img2.quasarzone.com/editor/item.webp", images.view().get(quasarzone.id()));
        assertEquals("https://whatdeal.kr/static/thumbcache/arca_106.webp", images.view().get(webp.id()));
        assertNull(images.view().get(wrongId.id()));
        assertNull(images.view().get(nonImage.id()));
        assertNull(images.view().get(traversal.id()));

        var evidence = new DealEvidence(null, MAPPER, clock, false, (uri, limit, accept) ->
                ok("<meta property=\"og:title\" content=\"[종료] 상품 - 핫딜 채널\">"));
        evidence.inspect(arca, false);
        var result = evidence.view(groups, images.view()).get(arca.id());
        assertEquals("ENDED", result.boardStatus());
        assertEquals(NOW, result.checkedAt());
        assertEquals(images.view().get(arca.id()), result.imageUrl());
        assertEquals("UNKNOWN", evidence.view(groups, images.view()).get(fmkorea.id()).boardStatus());

        images.refresh(groups);
        assertEquals(3, requests.size());
        assertEquals("https://img2.quasarzone.com/editor/item.webp", images.view().get(quasarzone.id()));
        images.refresh(List.of(new DealGroups.Group("one", List.of(arca))));
        assertEquals(1, images.view().size());
    }

    @Test
    void retainsAlreadyFoundPhotosAndRespectsRateLimitBeforeRetrying() {
        var arca = post("arca", "101");
        var groups = List.of(new DealGroups.Group("one", List.of(arca)));
        var clock = new TestClock();
        var requests = new ArrayList<URI>();
        var images = new WhatDealImages(null, MAPPER, clock, false, (uri, limit, accept) -> {
            requests.add(uri);
            if (uri.getQuery().endsWith("page=2") && requests.size() == 2) {
                return new PublicPage.Response(429, "", null, "120");
            }
            return ok(uri.getQuery().endsWith("page=1") ? """
                    {"success":true,"data":[
                      {"id":"arca_101","thumbnail":"https://whatdeal.kr/static/thumbcache/arca_101.jpg"}
                    ],"pagination":{"has_more":true}}
                    """ : """
                    {"success":true,"data":[],"pagination":{"has_more":false}}
                    """);
        });

        images.refresh(groups);
        assertEquals(2, requests.size());
        assertEquals("https://whatdeal.kr/static/thumbcache/arca_101.jpg", images.view().get(arca.id()));
        clock.now = NOW.plusSeconds(119);
        images.refresh(groups);
        assertEquals(2, requests.size());
        clock.now = NOW.plusSeconds(120);
        images.refresh(groups);
        assertEquals(4, requests.size());
        assertFalse(images.view().isEmpty());
    }

    @Test
    void startsLookingForImagesWhenTheFirstFeedArrivesAfterStartup() throws InterruptedException {
        var post = post("arca", "101");
        var groups = List.of(new DealGroups.Group("one", List.of(post)));
        var radar = mock(RadarService.class);
        when(radar.status()).thenReturn(
                new RadarService.Status(List.of(), List.of(), null, null, null, false, null, null),
                new RadarService.Status(groups, groups, NOW, null, null, false, null, null));
        var requested = new CountDownLatch(1);
        var images = new WhatDealImages(radar, MAPPER, new TestClock(), true, (uri, limit, accept) -> {
            requested.countDown();
            return ok("""
                    {"success":true,"data":[],"pagination":{"has_more":false}}
                    """);
        });

        images.schedule();
        assertEquals(1, requested.getCount());
        images.schedule();
        assertTrue(requested.await(3, TimeUnit.SECONDS));
    }

    private static DealPost post(String source, String id) {
        return new DealPost(source + ":" + id, source, DealPost.urlFor(source, id), "테스트 상품 " + id,
                "10000원", "테스트", "무료", NOW.minus(Duration.ofDays(1)));
    }

    private static PublicPage.Response ok(String body) {
        return new PublicPage.Response(200, body, null, null);
    }

    private static final class TestClock extends Clock {
        private Instant now = NOW;
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    }
}
