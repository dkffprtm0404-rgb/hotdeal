package com.example.hotdeal;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WhatDealHistoryTests {

    private static final JsonMapper MAPPER = JsonMapper.builder().findAndAddModules().build();
    private static final Instant NOW = Instant.parse("2026-12-02T05:00:00Z");
    private static final Instant FEBRUARY = Instant.parse("2026-02-11T06:00:00Z");
    private static final Instant APRIL = Instant.parse("2026-04-15T06:00:00Z");
    private static final String MODEL = "갤럭시 버즈4 프로 블랙";
    private static final String ALIAS = "Samsung SM-R640 Black";

    @TempDir
    Path directory;

    @Test
    void enrichesNewFeedPostsWithStrictPastOffersAndRestoresThemAfterRestart() {
        var current = post("1", MODEL, "11,500원", "11번가", "무료", NOW);
        var pages = Map.ofEntries(
                Map.entry(share("1"), detail(current, "누구나 11,500원", "2", "3", "4", "5", "6", "7", "8", "9")),
                Map.entry(share("2"), detail(post("2", ALIAS, "12,000원", "쿠팡", "무료", FEBRUARY), "쿠폰 없이 12,000원")),
                Map.entry(share("3"), detail(post("3", ALIAS, "8,500원", "G마켓", "2,500원", APRIL), "누구나 8,500원")),
                Map.entry(share("4"), detail(post("4", "SM-R640 White", "1,000원", "쿠팡", "무료", APRIL), "누구나 1,000원")),
                Map.entry(share("5"), detail(post("5", ALIAS, "2,000원", "쿠팡", "무료", APRIL), "와우 회원만 2,000원")),
                Map.entry(share("6"), detail(post("6", ALIAS, "3,000원", "옥션", "", APRIL), "누구나 3,000원")),
                Map.entry(share("7"), detail(post("7", ALIAS, "4,000원", "옥션", "무료", NOW.minus(Duration.ofDays(366))),
                        "누구나 4,000원")),
                Map.entry(share("8"), detail(post("8", ALIAS, "5,000원", "네이버", "무료", APRIL), "배송 빨라요")),
                Map.entry(share("9"), detail(post("9", ALIAS, "6,000원", "옥션", "무료", NOW.plusSeconds(60)),
                        "누구나 6,000원"))
        );
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var data = new LocalData(directory.toString(), MAPPER);
        var prices = new DealPrices(data, MAPPER, clock, false);
        var radar = radar(data, prices, clock, current);
        radar.refresh(false);
        assertNull(prices.view(radar.status().deals()).get(current.id()).history());

        new WhatDealHistory(radar, prices, MAPPER, clock, true, (uri, limit, accept) -> response(pages.get(uri))).scanNext();

        assertEquals(1, radar.status().deals().size());
        assertEquals(List.of(current), radar.status().deals().getFirst().posts());
        assertPrices(prices, radar, current);
        assertPrices(new DealPrices(data, MAPPER, clock, false), radar, current);
    }

    @Test
    void usesTheOriginalWhenTheShareExcerptDoesNotConfirmPayment() {
        var current = post("1", MODEL, "11,500원", "11번가", "무료", NOW);
        var earlier = post("2", ALIAS, "8,500원", "옥션", "", APRIL);
        var pages = Map.of(
                share("1"), detail(current, "누구나 11,500원", "2"),
                share("2"), detail(earlier, "할인 시작"),
                URI.create(earlier.url()), """
                        <table class="article-options">
                          <tr><td class="displayName"><span>가격</span></td><td><span>8,500원</span></td></tr>
                          <tr><td class="displayName"><span>배송비</span></td><td><span>2,500원</span></td></tr>
                        </table>
                        <div class="article-content"><p>별도 카드 할인 없이 누구나 8,500원입니다.</p></div>
                        """);
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var data = new LocalData(directory.toString(), MAPPER);
        var prices = new DealPrices(data, MAPPER, clock, false);
        var radar = radar(data, prices, clock, current);
        radar.refresh(false);
        new WhatDealHistory(radar, prices, MAPPER, clock, true, (uri, limit, accept) -> response(pages.get(uri))).scanNext();

        var hint = prices.view(radar.status().deals()).get(current.id());
        assertEquals(new BigDecimal("11000"), hint.history().previousLow());
        assertEquals(earlier.url(), hint.archived().getFirst().url());
    }

    @Test
    void retainsARecentDifferentMarketButDropsTheSameOfferAndOtherConfigurations() {
        var title = "AULA 독거미 F108pro 세이야축 기계식 키보드 8000mah";
        var current = post("1", title, "49,800원", "G마켓", "무료", NOW);
        var recent = NOW.minus(Duration.ofHours(2));
        var pages = Map.of(
                share("1"), detail(current, "누구나 49,800원", "2", "3", "4"),
                share("2"), detail(post("2", title, "49,800원", "지마켓", "무배", recent), "누구나 49,800원"),
                share("3"), detail(post("3", title.replace("세이야축", "다른축"), "30,000원", "11번가", "무료", recent),
                        "누구나 30,000원"),
                share("4"), detail(post("4", title, "48,000원", "옥션", "무료", recent), "누구나 48,000원"));
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var data = new LocalData(directory.toString(), MAPPER);
        var prices = new DealPrices(data, MAPPER, clock, false);
        var radar = radar(data, prices, clock, current);
        radar.refresh(false);
        new WhatDealHistory(radar, prices, MAPPER, clock, true, (uri, limit, accept) -> response(pages.get(uri))).scanNext();

        var hint = prices.view(radar.status().deals()).get(current.id());
        assertEquals(new BigDecimal("48000"), hint.history().previousLow());
        assertEquals("옥션", hint.history().recent().market());
        assertEquals(List.of(new BigDecimal("48000")), hint.archived().stream().map(DealPrices.ArchivedPrice::amount).toList());
    }

    @Test
    void verifiesPackSizeAcrossMarketsAndIgnoresUnitPricesInTheSourceText() {
        var title = "제주삼다수 무라벨 2L 24병";
        var current = post("1", title, "11,520원", "쿠팡", "무료", NOW);
        var pages = Map.of(
                share("1"), detail(current, "누구나 11,520원, 병당 480원", "2", "3"),
                share("2"), detail(post("2", title, "10,800원", "G마켓", "무료", APRIL), "누구나 10,800원, 병당 450원"),
                share("3"), detail(post("3", title.replace("24병", "12병"), "3,600원", "옥션", "무료", APRIL), "누구나 3,600원"));
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var data = new LocalData(directory.toString(), MAPPER);
        var prices = new DealPrices(data, MAPPER, clock, false);
        var radar = radar(data, prices, clock, current);
        radar.refresh(false);
        new WhatDealHistory(radar, prices, MAPPER, clock, true, (uri, limit, accept) -> response(pages.get(uri))).scanNext();

        var hint = prices.view(radar.status().deals()).get(current.id());
        assertEquals(0, new BigDecimal("450").compareTo(hint.history().previousLow()));
        assertEquals(new BigDecimal("10800"), hint.history().lowestPack().total());
        assertEquals(24, hint.history().lowestPack().count());
        assertEquals(List.of(new BigDecimal("10800")), hint.archived().stream().map(DealPrices.ArchivedPrice::amount).toList());
    }

    @Test
    void rejectsHiddenTermsOnTheCurrentOriginalAndDoesNotLinkItsPastOffers() {
        var current = post("1", MODEL, "11,500원", "쿠팡", "무료", NOW);
        var earlier = post("2", ALIAS, "11,000원", "옥션", "무료", APRIL);
        var pages = Map.of(
                share("1"), detail(current, "가격 괜찮네요", "2"),
                share("2"), detail(earlier, "누구나 11,000원"),
                URI.create(current.url()), """
                        <div class="article-content"><p>쿠팡 와우 회원만 11,500원에 구매 가능합니다.</p></div>
                        """);
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var data = new LocalData(directory.toString(), MAPPER);
        var prices = new DealPrices(data, MAPPER, clock, false);
        var radar = radar(data, prices, clock, current);
        radar.refresh(false);
        new WhatDealHistory(radar, prices, MAPPER, clock, true, (uri, limit, accept) -> response(pages.get(uri))).scanNext();

        var hint = prices.view(radar.status().deals()).get(current.id());
        assertNull(hint.history());
        assertTrue(hint.archived().isEmpty());
    }

    @Test
    void waitsAfterBeingRateLimitedAndKeepsTheRssListUsable() {
        var current = post("1", MODEL, "11,500원", "11번가", "무료", NOW);
        var earlier = post("2", ALIAS, "11,000원", "옥션", "무료", APRIL);
        var clock = new TestClock();
        var data = new LocalData(directory.toString(), MAPPER);
        var prices = new DealPrices(data, MAPPER, clock, false);
        var radar = radar(data, prices, clock, current);
        radar.refresh(false);
        var calls = new AtomicInteger();
        var history = new WhatDealHistory(radar, prices, MAPPER, clock, true, (uri, limit, accept) -> {
            if (calls.incrementAndGet() == 1) return new PublicPage.Response(429, "", null, "60");
            if (share("1").equals(uri)) return response(detail(current, "누구나 11,500원", "2"));
            if (share("2").equals(uri)) return response(detail(earlier, "누구나 11,000원"));
            throw new IOException("Unexpected request: " + uri);
        });

        history.scanNext();
        history.scanNext();
        assertEquals(1, calls.get());
        assertEquals(current, radar.post(current.id()));
        assertNull(prices.view(radar.status().deals()).get(current.id()).history());
        clock.now = NOW.plusSeconds(61);

        history.scanNext();
        history.scanNext();
        assertEquals(3, calls.get());
        assertEquals(new BigDecimal("11000"), prices.view(radar.status().deals()).get(current.id()).history().previousLow());
    }

    private static void assertPrices(DealPrices prices, RadarService radar, DealPost current) {
        var hint = prices.view(radar.status().deals()).get(current.id());
        assertNotNull(hint.history());
        assertEquals(new BigDecimal("11000"), hint.history().previousLow());
        assertEquals(new BigDecimal("4.5"), hint.history().changeFromLowest().percent());
        assertEquals("NEAR", hint.history().position());
        assertEquals("지마켓", hint.history().lowestMarket());
        assertEquals(APRIL, hint.history().lowestAt());
        assertTrue(hint.history().shippingIncluded());
        assertNull(hint.history().recent());
        assertEquals(List.of(new BigDecimal("11000"), new BigDecimal("12000")),
                hint.archived().stream().map(DealPrices.ArchivedPrice::amount).toList());
        assertEquals(share("3").toString(), hint.archived().getFirst().url());
    }

    private static RadarService radar(LocalData data, DealPrices prices, Clock clock, DealPost post) {
        return new RadarService(new WhatDealFeed() {
            @Override
            List<DealPost> read() {
                return List.of(post);
            }
        }, new DealbagoFeed(clock, (uri, limit, accept) -> DealbagoFeedTests.ok(DealbagoFeedTests.channel())),
                data, prices, clock, false);
    }

    private static DealPost post(String number, String title, String price, String market, String shipping, Instant time) {
        return new DealPost("arca:" + number, "arca", "https://arca.live/b/hotdeal/" + number, title, price, market, shipping, time);
    }

    private static URI share(String number) {
        return URI.create("https://whatdeal.kr/share/arca_" + number);
    }

    private static PublicPage.Response response(String body) {
        return new PublicPage.Response(body == null ? 404 : 200, body == null ? "" : body, null, null);
    }

    private static String detail(DealPost post, String proof, String... previous) {
        var share = share(post.id().substring(5));
        var links = new StringBuilder();
        for (var number : previous) links.append("<li><a href=\"/share/arca_").append(number).append("/product\">이전 딜</a></li>");
        var shipping = post.shipping().isEmpty() ? "" : """
                <span class="bb-chip"><span class="ms">local_shipping</span> %s</span>
                """.formatted(post.shipping());
        return """
                <script type="application/ld+json">
                [
                  {"@type":"Article","url":"%s","headline":"%s","datePublished":"%s","isBasedOn":{"url":"%s"}},
                  {"@type":"Product","url":"%s","name":"%s",
                   "offers":{"@type":"Offer","price":"%s","priceCurrency":"KRW","seller":{"name":"%s"}}}
                ]
                </script>
                <h1 class="bb-title">%s</h1>
                <div class="bb-price">%s</div>
                <div class="bb-chips">%s</div>
                <section class="detail-section past-deals" id="past"><ul class="pd-list">%s</ul></section>
                <blockquote class="src-text" cite="%s">%s</blockquote>
                """.formatted(share, post.title(), post.postedAt(), post.url(), share, post.title(),
                post.price().replaceAll("[,원]", ""), post.market(), post.title(), post.price(), shipping, links,
                post.url(), proof);
    }

    private static final class TestClock extends Clock {
        private Instant now = NOW;
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    }
}
