package com.example.hotdeal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HotdealFeedTests {

    private static final Instant TIME = Instant.parse("2026-11-30T01:00:00Z");

    @TempDir
    Path directory;

    @Test
    void parsesEnabledCommunitiesAndRestoresOriginalLinks() throws Exception {
        var posts = WhatDealFeed.parse("""
                <rss><channel>
                  <item><title>무선 &amp; 이어폰</title><link>https://whatdeal.kr/share/fmkorea_10/product</link>
                  <description>19,900원 · G마켓 · 무배</description><pubDate>Mon, 30 Nov 2026 10:00:00 +0900</pubDate></item>
                  <item><title><![CDATA[키보드 & 마우스]]></title><link>https://whatdeal.kr/share/arca_20/product</link>
                  <description>네이버 · 무료</description><pubDate>Mon, 30 Nov 2026 10:00:00 +0900</pubDate></item>
                  <item><title>모니터</title><link>https://whatdeal.kr/share/quasarzone_sale_300/product</link>
                  <description>99,000원 · 네이버</description><pubDate>Mon, 30 Nov 2026 10:00:00 +0900</pubDate></item>
                  <item><title>패딩</title><link>https://whatdeal.kr/share/ppomppu_40/product</link>
                  <pubDate>Mon, 30 Nov 2026 10:00:00 +0900</pubDate></item>
                  <item><title>게임</title><link>https://whatdeal.kr/share/ruliweb_50/product</link>
                  <pubDate>Mon, 30 Nov 2026 10:00:00 +0900</pubDate></item>
                  <item><title>스피커</title><link>https://whatdeal.kr/share/clien_60/product</link>
                  <pubDate>Mon, 30 Nov 2026 10:00:00 +0900</pubDate></item>
                  <item><title>업체 게시판 글</title><link>https://whatdeal.kr/share/quasarzone_sale_301/product</link>
                  <pubDate>Mon, 30 Nov 2026 10:00:00 +0900</pubDate></item>
                  <item><title>다른 게시판</title><link>https://whatdeal.kr/share/other_30/product</link></item>
                  <item><title>다른 URL</title><link>https://example.test/share/arca_40/product</link></item>
                </channel></rss>
                """.getBytes(StandardCharsets.UTF_8), (link, number) -> number.equals("300"));

        assertEquals(6, posts.size());
        assertEquals(new DealPost("fmkorea:10", "fmkorea", "https://www.fmkorea.com/10",
                "무선 & 이어폰", "19,900원", "G마켓", "무배", TIME), posts.getFirst());
        assertEquals("https://arca.live/b/hotdeal/20", posts.get(1).url());
        assertEquals("키보드 & 마우스", posts.get(1).title());
        assertNull(posts.get(1).price());
        assertEquals("무료", posts.get(1).shipping());
        assertEquals(List.of("quasarzone:300", "ppomppu:40", "ruliweb:50", "clien:60"),
                posts.subList(2, 6).stream().map(DealPost::id).toList());
        assertEquals(List.of("https://quasarzone.com/bbs/qb_saleinfo/views/300",
                "https://www.ppomppu.co.kr/zboard/view.php?id=ppomppu&no=40",
                "https://bbs.ruliweb.com/market/board/1020/read/50",
                "https://www.clien.net/service/board/jirum/60"),
                posts.subList(2, 6).stream().map(DealPost::url).toList());
        assertTrue(posts.stream().allMatch(DealPost::valid));
        assertThrows(WhatDealFeed.FeedException.class,
                () -> WhatDealFeed.parse("<html></html>".getBytes(StandardCharsets.UTF_8), (link, number) -> false));
    }

    @Test
    void identifiesTheQuasarzoneBoardUsingTheMatchingOriginalLink() {
        var html = """
                <a href="https://quasarzone.com/bbs/qb_saleinfo/views/300?page=1">원문</a>
                <a href='https://quasarzone.com/bbs/qb_partnersaleinfo/views/301'>업체 글</a>
                <a href="https://quasarzone.com.example.test/bbs/qb_saleinfo/views/302">다른 사이트</a>
                """;
        assertEquals("qb_saleinfo", WhatDealFeed.quasarzoneBoard(html, "300"));
        assertEquals("qb_partnersaleinfo", WhatDealFeed.quasarzoneBoard(html, "301"));
        assertNull(WhatDealFeed.quasarzoneBoard(html, "302"));
        assertNull(WhatDealFeed.quasarzoneBoard(html, "30"));
    }

    @Test
    void combinesOnlyEquivalentCrossPostsWithinTheTimeWindow() {
        var posts = List.of(
                post("fmkorea", "10", "[G마켓] 무선 이어폰", "19,900원", "G마켓", "무배", TIME),
                post("arca", "20", "무선이어폰", "19900원", "지마켓", "무료배송", TIME),
                new DealPost("quasarzone:25", "quasarzone", "https://quasarzone.com/bbs/qb_saleinfo/views/25",
                        "무선 이어폰 19,900원/무료", "19,900원", "G마켓", "", TIME),
                post("arca", "30", "무선이어폰", "21,900원", "지마켓", "무료", TIME.minusSeconds(1)),
                post("arca", "40", "무선이어폰", "19,900원", "지마켓", "3,000원", TIME.minusSeconds(2)),
                post("arca", "50", "무선이어폰", "19,900원", "지마켓", "무료", TIME.minus(Duration.ofHours(25))),
                post("fmkorea", "60", "[G마켓] 무선 이어폰", "19,900원", "G마켓", "무료", TIME.minusSeconds(2)));

        var groups = DealGroups.combine(posts);
        assertEquals(5, groups.size());
        assertEquals(List.of("fmkorea:10", "arca:20", "quasarzone:25"),
                groups.getFirst().posts().stream().map(DealPost::id).toList());
    }

    @Test
    void preservesTheListDuringAnOutageAndLoadsItAfterRestart() {
        var clock = new TestClock(TIME);
        var data = localData();
        var calls = new AtomicInteger();
        var feed = new WhatDealFeed() {
            @Override
            List<DealPost> read() throws IOException {
                if (calls.incrementAndGet() == 2) throw new IOException("offline");
                return List.of(post("arca", "10", "에어팟", "19,900원", "쿠팡", "무료", TIME));
            }
        };
        var prices = new DealPrices(data, JsonMapper.builder().findAndAddModules().build(), clock, false);
        var dealbago = new DealbagoFeed(clock, (uri, limit, accept) -> DealbagoFeedTests.ok(DealbagoFeedTests.channel()));
        var radar = new RadarService(feed, dealbago, data, prices, clock, false);
        radar.refresh(false);
        radar.refresh(true);
        assertEquals(1, calls.get());
        assertNotNull(radar.status().checkedAt());

        clock.now = TIME.plusSeconds(181);
        radar.refresh(false);
        assertTrue(radar.status().error().contains("연결"));
        assertEquals(1, radar.status().deals().size());
        var reopenedPrices = new DealPrices(data, JsonMapper.builder().findAndAddModules().build(), clock, false);
        var reopened = new RadarService(feed, dealbago, data, reopenedPrices, clock, false);
        assertEquals(TIME, reopened.status().checkedAt());
        assertEquals(radar.status().deals(), reopened.status().deals());
    }

    @Test
    void addsMissingFmkoreaPostsAndPrefersWhatDealWhenAnIdOverlaps() {
        var clock = new TestClock(TIME);
        var data = localData();
        var first = post("fmkorea", "10", "왓딜 이어폰", "19,900원", "쿠팡", "무료", TIME);
        var later = post("fmkorea", "20", "왓딜 키보드", "28,900원", "네이버", "무료", TIME);
        var missing = post("fmkorea", "20", "딜바고 키보드", "29,900원", "네이버", "", TIME);
        var duplicate = post("fmkorea", "10", "딜바고 이어폰", "20,900원", "쿠팡", "", TIME);
        var feed = new WhatDealFeed() {
            @Override
            List<DealPost> read() {
                return clock.instant().equals(TIME) ? List.of(first) : List.of(first, later);
            }
        };
        var dealbago = new DealbagoFeed(clock) {
            @Override
            List<DealPost> read(Instant cutoff) {
                return List.of(missing, duplicate);
            }
        };
        var prices = new DealPrices(data, JsonMapper.builder().findAndAddModules().build(), clock, false);
        var radar = new RadarService(feed, dealbago, data, prices, clock, false);

        radar.refresh(false);
        assertEquals(missing, radar.post("fmkorea:20"));
        assertEquals(first, radar.post("fmkorea:10"));
        assertEquals(2, radar.status().deals().stream().flatMap(group -> group.posts().stream()).count());

        clock.now = TIME.plusSeconds(181);
        radar.refresh(false);
        assertEquals(later, radar.post("fmkorea:20"));
        assertEquals(2, radar.status().deals().stream().flatMap(group -> group.posts().stream()).count());
        var reopened = new RadarService(feed, dealbago, data, prices, clock, false);
        assertEquals(later, reopened.post("fmkorea:20"));
        assertEquals(2, reopened.status().deals().stream().flatMap(group -> group.posts().stream()).count());
    }

    @Test
    void refreshesWhatDealWhenTheSupplementIsUnavailable() {
        var clock = Clock.fixed(TIME, ZoneOffset.UTC);
        var data = localData();
        var post = post("arca", "10", "에어팟", "19,900원", "쿠팡", "무료", TIME);
        var feed = new WhatDealFeed() {
            @Override
            List<DealPost> read() {
                return List.of(post);
            }
        };
        var dealbago = new DealbagoFeed(clock, (uri, maxBytes, accept) -> {
            throw new IOException("offline");
        });
        var prices = new DealPrices(data, JsonMapper.builder().findAndAddModules().build(), clock, false);
        var radar = new RadarService(feed, dealbago, data, prices, clock, false);

        radar.refresh(true);

        assertEquals(post, radar.post("arca:10"));
        assertEquals(TIME, radar.status().checkedAt());
        assertNull(radar.status().error());
    }

    @Test
    void importsKeywordsOnceAndPersistsChanges() throws Exception {
        var data = localData();
        var clock = Clock.fixed(TIME, ZoneOffset.UTC);
        var service = new KeywordService(data, clock);
        var rule = new KeywordService.Rule("에어 팟", TIME.minusSeconds(1).toEpochMilli());
        var change = new KeywordService.Change("import", null, List.of(rule));
        var settings = service.change(change);
        assertEquals(settings, service.change(change));
        assertEquals(List.of(rule), new KeywordService(data, clock).view().rules());
        assertThrows(KeywordService.InvalidChange.class,
                () -> service.change(new KeywordService.Change("add", "에어팟", null)));
        service.change(new KeywordService.Change("remove", "에어팟", null));
        assertTrue(new KeywordService(data, clock).view().rules().isEmpty());
    }

    private LocalData localData() {
        return new LocalData(directory.toString(), JsonMapper.builder().findAndAddModules().build());
    }

    private static DealPost post(String source, String number, String title, String price, String mall, String shipping, Instant time) {
        return new DealPost(source + ":" + number, source, DealPost.urlFor(source, number), title, price, mall, shipping, time);
    }

    private static final class TestClock extends Clock {
        private Instant now;
        TestClock(Instant now) { this.now = now; }
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    }
}
