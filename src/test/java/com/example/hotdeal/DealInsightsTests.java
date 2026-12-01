package com.example.hotdeal;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DealInsightsTests {

    private static final Instant TIME = Instant.parse("2026-11-30T05:00:00Z");
    private static final URI QUASARZONE = URI.create("https://quasarzone.com/bbs/qb_saleinfo/views/100");
    private static final URI PRODUCT = URI.create("https://www.11st.co.kr/products/987");
    private final JsonMapper mapper = JsonMapper.builder().findAndAddModules().build();

    @Test
    void comparesEarlierOffersWithMatchingOptionsAndShipping() {
        var today = DealPrices.observe(post("1", "SSD 2TB", "10,300원", "무료", TIME));
        var earlier = DealPrices.observe(post("2", "SSD 2TB", "10,000원", "무배", TIME.minus(Duration.ofDays(3))));
        var otherSize = DealPrices.observe(post("3", "SSD 1TB", "5,000원", "무료", TIME.minus(Duration.ofDays(3))));
        var shippingFee = DealPrices.observe(post("4", "SSD 2TB", "9,000원", "3,000원", TIME.minus(Duration.ofDays(3))));
        var crossPost = DealPrices.observe(post("5", "SSD 2TB", "10,300원", "무료", TIME.minusSeconds(600)));
        var result = DealPrices.compare(today, List.of(otherSize, shippingFee, crossPost, earlier));
        assertEquals("NEAR", result.position());
        assertEquals(new BigDecimal("10000"), result.previousLow());
        assertEquals(1, result.observedDays());

        var lower = DealPrices.observe(post("6", "SSD 2TB", "9,999원", "무료", TIME));
        assertEquals("LOWER", DealPrices.compare(lower, List.of(earlier)).position());
        assertNull(DealPrices.observe(post("7", "SSD 2TB", "10,000원", "", TIME)));
        assertNull(DealPrices.compare(today, List.of(crossPost)));
    }

    @Test
    void convertsUsingDatedReferenceRates() {
        var rates = DealPrices.parseRates(mapper.readTree("""
                [
                  {"date":"2026-11-27","base":"EUR","quote":"KRW","rate":1500},
                  {"date":"2026-11-27","base":"EUR","quote":"USD","rate":1.2},
                  {"date":"2026-11-27","base":"EUR","quote":"JPY","rate":150}
                ]
                """));
        assertNotNull(rates);
        assertEquals(LocalDate.parse("2026-11-27"), rates.date());
        assertEquals(12500L, rates.won(BigDecimal.TEN, "USD"));
        assertEquals(15000L, rates.won(BigDecimal.TEN, "EUR"));
        assertEquals(100L, rates.won(BigDecimal.TEN, "JPY"));
        assertNull(rates.won(BigDecimal.TEN, "GBP"));
        assertNull(DealPrices.parseRates(mapper.readTree("""
                [{"date":"2026-11-27","base":"EUR","quote":"KRW","rate":0}]
                """)));
    }

    @Test
    void checksTheOriginalArticleAndCountsCommentSignals() {
        var article = DealEvidence.article(mapper, "quasarzone", QUASARZONE, """
                <h1 class="v2-view-head__title"><span class="label">진행중</span>상품</h1>
                <script type="application/ld+json">
                {"@type":"DiscussionForumPosting","url":"https://quasarzone.com/bbs/qb_saleinfo/views/100",
                 "headline":"상품","comment":[{"text":"가격 좋네요"},{"text":"저도 샀어요"},{"text":"저도 샀어요"},{"text":"맛있네요"}]}
                </script>
                <script type="application/ld+json">
                {"@type":"Product","offers":{"url":"https://www.11st.co.kr/products/987?tracking=example"}}
                </script>
                """);
        assertEquals("OPEN", article.status());
        assertEquals(3, article.reactions().sampled());
        assertEquals(1, article.reactions().bought());
        assertTrue(article.reactions().recommended());
        assertEquals(PRODUCT, article.merchant());

        var reaction = DealEvidence.reactions(List.of("안 싸요", "가격이 올랐네요", "맛있네요"));
        assertEquals(2, reaction.warning());
        assertFalse(reaction.recommended());

        var arca = DealEvidence.article(mapper, "arca", URI.create("https://arca.live/b/hotdeal/10"), """
                <meta property="og:title" content="[종료] 테스트 상품 - 핫딜 채널">
                <div class="comment-item"><div class="message"><div class="text">저렴하네요</div></div></div>
                """);
        assertEquals("ENDED", arca.status());
        assertEquals(1, arca.reactions().goodPrice());
    }

    @Test
    void readsStockOnlyFromTheMatchingMerchantOffer() {
        var html = """
                <script type="application/ld+json">
                {"@type":"Product","offers":{"@type":"Offer","url":"https://www.11st.co.kr/products/987",
                  "availability":"http://schema.org/OutOfStock"}}
                </script>
                """;
        assertEquals("OUT_OF_STOCK", DealEvidence.merchantStock(mapper, PRODUCT, html));
        assertEquals("UNKNOWN", DealEvidence.merchantStock(mapper, PRODUCT, html.replace("/987", "/988")));
        assertEquals("UNKNOWN", DealEvidence.merchantStock(mapper, PRODUCT, "본문에 쓰인 품절이라는 단어"));
    }

    @Test
    void checksStockInBackgroundAndKeepsOnlyFreshEvidence() {
        var first = post("10", "갤럭시 버즈4 프로 블랙", "110000원", "무료", TIME);
        var copy = post("11", "SM-R640 Black", "110000원", "무료", TIME);
        var groups = DealGroups.combine(List.of(first, copy));
        var clock = new TestClock();
        var retailerStatus = new AtomicReference<>("OutOfStock");
        var retailerRequests = new AtomicInteger();
        var evidence = new DealEvidence(null, mapper, clock, false, (url, byteLimit, accept) -> {
            if (PRODUCT.equals(url)) {
                retailerRequests.incrementAndGet();
                var status = retailerStatus.get();
                if (status == null) return new PublicPage.Response(403, "", null, null);
                return ok("""
                        <script type="application/ld+json">
                        {"@type":"Product","offers":{"@type":"Offer","url":"%s","availability":"https://schema.org/%s"}}
                        </script>
                        """.formatted(PRODUCT, status));
            }
            assertEquals("arca.live", url.getHost());
            return ok("""
                    <table class="article-options"><tr><td class="displayName"><span>링크</span></td>
                     <td><a href="%s">%s</a></td></tr></table>
                    """.formatted(PRODUCT, PRODUCT));
        });

        evidence.scanStock(groups);
        var initial = evidence.view(groups);
        assertEquals(1, retailerRequests.get());
        assertEquals("OUT_OF_STOCK", initial.get(first.id()).stock());
        assertEquals(TIME, initial.get(copy.id()).stockCheckedAt());
        assertEquals("OUT_OF_STOCK", initial.get(copy.id()).stock());

        retailerStatus.set(null);
        clock.advance(10);
        evidence.scanStock(groups);
        assertEquals(2, retailerRequests.get());
        assertEquals("OUT_OF_STOCK", evidence.view(groups).get(first.id()).stock());
        assertEquals(TIME, evidence.view(groups).get(first.id()).stockCheckedAt());

        clock.advance(20);
        evidence.scanStock(groups);
        assertTrue(evidence.view(groups).values().stream().noneMatch(result -> result.stock().equals("OUT_OF_STOCK")));

        retailerStatus.set("InStock");
        clock.advance(10);
        evidence.scanStock(groups);
        var restocked = evidence.view(groups);
        assertEquals("IN_STOCK", restocked.get(first.id()).stock());
        assertEquals("IN_STOCK", restocked.get(copy.id()).stock());
        assertEquals(clock.instant(), restocked.get(first.id()).stockCheckedAt());
    }

    @Test
    void scansFourRecentPostsPerSourceAndPrioritizesUncheckedPosts() {
        var first = post("21", "첫 번째 이어폰", "110000원", "무료", TIME);
        var second = post("22", "두 번째 이어폰", "110000원", "무료", TIME.minusSeconds(10));
        var third = post("23", "세 번째 이어폰", "110000원", "무료", TIME.minusSeconds(20));
        var fourth = post("24", "네 번째 이어폰", "110000원", "무료", TIME.minusSeconds(30));
        var later = post("26", "다섯 번째 이어폰", "110000원", "무료", TIME.minusSeconds(40));
        var old = post("27", "지난 이어폰", "110000원", "무료", TIME.minus(Duration.ofHours(7)));
        var posts = new ArrayList<>(List.of(first, second, third, fourth, later, old));
        for (var source : List.of("fmkorea", "quasarzone", "ruliweb", "clien", "ppomppu")) {
            posts.add(new DealPost(source + ":25", source, DealPost.urlFor(source, "25"), "이어폰 행사",
                    "110000원", "기타", "", TIME.minusSeconds(30)));
        }
        var groups = DealGroups.combine(posts);
        var clock = new TestClock();
        var pageRequests = new ArrayList<URI>();
        var evidence = new DealEvidence(null, mapper, clock, false, (url, byteLimit, accept) -> {
            pageRequests.add(url);
            return ok("""
                    <div class="message"><div class="text">가격 좋네요</div></div>
                    <div class="message"><div class="text">저도 샀어요</div></div>
                    """);
        });

        evidence.scanComments(groups, clock.instant());
        var results = evidence.view(groups);
        assertEquals(Set.of(first.id(), second.id(), third.id(), fourth.id(), "fmkorea:25", "quasarzone:25", "ruliweb:25", "clien:25"),
                results.keySet());
        assertEquals(8, pageRequests.size());
        assertTrue(results.get(first.id()).reactions().recommended());

        clock.advance(13);
        evidence.scanComments(groups, clock.instant());
        assertEquals(16, pageRequests.size());
        assertEquals(URI.create(later.url()), pageRequests.get(8));
    }

    private static PublicPage.Response ok(String html) {
        return new PublicPage.Response(200, html, null, null);
    }

    private static final class TestClock extends Clock {
        private Instant instant = TIME;

        void advance(long minutes) {
            instant = instant.plus(Duration.ofMinutes(minutes));
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant, zone); }
        @Override public Instant instant() { return instant; }
    }

    private static DealPost post(String id, String title, String price, String shipping, Instant time) {
        return new DealPost("arca:" + id, "arca", DealPost.urlFor("arca", id), title, price, "11번가", shipping, time);
    }
}
