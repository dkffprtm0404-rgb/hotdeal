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
    void comparesTheRecordedLowAndTheLatestEligiblePriceIndependently() {
        var current = DealPrices.observe(post("81", "SSD 2TB", "4,980원", "무료", TIME));
        var lowest = DealPrices.observe(post("82", "SSD 2TB", "4,980원", "무료", TIME.minus(Duration.ofDays(17))));
        var recent = DealPrices.observe(post("83", "SSD 2TB", "5,990원", "무료", TIME.minus(Duration.ofDays(2))));
        var repost = DealPrices.observe(post("84", "SSD 2TB", "4,980원", "무배", TIME.minus(Duration.ofHours(2))));
        var otherSize = DealPrices.observe(post("85", "SSD 1TB", "3,000원", "무료", TIME.minus(Duration.ofHours(1))));
        var result = DealPrices.compare(current, List.of(recent, otherSize, lowest, repost));

        assertEquals("MATCH", result.position());
        assertEquals(lowest.postedAt(), result.lowestAt());
        var payload = mapper.valueToTree(result);
        assertTrue(payload.hasNonNull("changeFromLowest"));
        assertEquals(0, payload.path("changeFromLowest").path("amount").asInt());
        assertEquals(5990, payload.path("recent").path("amount").asInt());
        assertEquals(-1010, payload.path("recent").path("change").path("amount").asInt());
        assertEquals(-16.9, payload.path("recent").path("change").path("percent").asDouble());
    }

    @Test
    void limitsTheRecentReferenceToThirtyDaysAndHandlesAFreePreviousPrice() {
        var current = DealPrices.observe(post("86", "SSD 2TB", "1,000원", "무료", TIME));
        var old = DealPrices.observe(post("87", "SSD 2TB", "무료", "무료", TIME.minus(Duration.ofDays(31))));
        var payload = mapper.valueToTree(DealPrices.compare(current, List.of(old)));
        assertTrue(payload.hasNonNull("changeFromLowest"));
        assertFalse(payload.hasNonNull("recent"));
        assertEquals(1000, payload.path("changeFromLowest").path("amount").asInt());
        assertFalse(payload.path("changeFromLowest").hasNonNull("percent"));
    }

    @Test
    void findsAnEarlierFebruaryPriceAndIncludesTheOneYearBoundary() {
        var current = DealPrices.observe(post("91", "SSD 2TB", "19,914원", "무료", TIME));
        var february = DealPrices.observe(post("92", "SSD 2TB", "15,680원", "무료",
                Instant.parse("2026-02-26T03:00:00Z")));
        var boundary = Instant.parse("2025-11-30T05:00:00Z");
        var atOneYear = DealPrices.observe(post("93", "SSD 2TB", "16,000원", "무료", boundary));
        var overOneYear = DealPrices.observe(post("94", "SSD 2TB", "5,000원", "무료", boundary.minusSeconds(1)));
        var history = DealPrices.compare(current, List.of(overOneYear, atOneYear, february));
        assertNotNull(history);
        assertEquals(february.postedAt(), history.lowestAt());
        assertEquals(new BigDecimal("15680"), history.previousLow());
        assertEquals(new BigDecimal("27.0"), history.changeFromLowest().percent());
        assertEquals("ABOVE", history.position());
        assertEquals(2, history.observedDays());
        assertNull(history.recent());
    }

    @Test
    void comparesTheSameItemPerSetAcrossQuantitiesAndIncludesShipping() {
        var current = DealPrices.observe(post("95", "명장 김치찌개 250g 3세트", "21,870원", "무료", TIME));
        var previous = DealPrices.observe(post("96", "명장 김치찌개 250g × 2세트", "14,020원", "2,000원",
                Instant.parse("2026-11-07T05:00:00Z")));
        var differentFlavor = DealPrices.observe(post("97", "명장 김치찌개 매운맛 250g 2세트", "5,000원", "무료",
                TIME.minus(Duration.ofDays(1))));
        var mixedDeal = DealPrices.observe(post("98", "명장 김치찌개 250g 1+1 2세트", "4,000원", "무료",
                TIME.minus(Duration.ofDays(1))));
        var history = DealPrices.compare(current, List.of(differentFlavor, previous, mixedDeal));
        assertNotNull(history);
        assertEquals(0, new BigDecimal("8010").compareTo(history.previousLow()));
        assertEquals(new BigDecimal("-9.0"), history.changeFromLowest().percent());
        assertTrue(history.shippingIncluded());
        var payload = mapper.valueToTree(history);
        assertEquals(7290, payload.path("currentAmount").asInt());
        assertEquals("세트", payload.path("lowestPack").path("unit").asText());
        assertEquals(2, payload.path("lowestPack").path("count").asInt());
        assertEquals(16020, payload.path("lowestPack").path("total").asInt());
    }

    @Test
    void comparesRepeatingUnitPricesExactlyAndNormalizesCountSuffix() {
        var current = DealPrices.observe(post("99", "고소한 과자 60g 3봉", "10,000원", "무료", TIME));
        var earlier = DealPrices.observe(post("100", "고소한 과자 60g x 6봉입", "20,000원", "무배",
                TIME.minus(Duration.ofHours(2))));
        var history = DealPrices.compare(current, List.of(earlier));
        assertNotNull(history);
        assertEquals("MATCH", history.position());
        assertEquals(0, history.changeFromLowest().amount().signum());
    }

    @Test
    void keepsModelNumbersOutOfTheWrittenBundleCount() {
        var current = DealPrices.observe(post("101", "삼성 갤럭시 버즈4 2개", "200,000원", "무료", TIME));
        var earlier = DealPrices.observe(post("102", "Samsung Galaxy Buds4 1개", "100,000원", "무료",
                TIME.minus(Duration.ofDays(2))));
        var history = DealPrices.compare(current, List.of(earlier));
        assertNotNull(history);
        assertEquals(2, history.currentPack().count());
        assertEquals(1, history.lowestPack().count());
        assertEquals("MATCH", history.position());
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
    void hidesDateOnlyDealsFromTheNextMidnightInSeoulWithoutReadingThePage() {
        var post = post("70", "내일까지 냉동 고기 특가", "19000원", "무료", TIME);
        var groups = DealGroups.combine(List.of(post));
        var clock = new TestClock();
        var evidence = new DealEvidence(null, mapper, clock, false, (uri, limit, accept) -> {
            throw new AssertionError("The deadline in the feed title should not need a page request");
        });

        var initial = evidence.view(groups).get(post.id());
        assertEquals(Instant.parse("2026-12-01T15:00:00Z"), initial.expiresAt());
        assertFalse(initial.saleExpired());
        assertNull(initial.checkedAt());

        clock.advance(34 * 60 - 1);
        assertFalse(evidence.view(groups).get(post.id()).saleExpired());
        clock.advance(1);
        assertTrue(evidence.view(groups).get(post.id()).saleExpired());
    }

    @Test
    void readsExplicitCutoffsAndSkipsDeliveryDates() {
        assertEquals(Instant.parse("2026-12-01T04:30:00Z"),
                DealDeadline.fromTitle("12/01 오후 1시 30분까지 특가", TIME));
        assertEquals(Instant.parse("2026-12-01T11:00:00Z"),
                DealDeadline.fromBody("할인 종료: 12/1 20:00", TIME));
        assertEquals(Instant.parse("2026-12-31T15:00:00Z"),
                DealDeadline.fromTitle("1/1 00:00 마감", Instant.parse("2026-12-31T06:00:00Z")));
        assertNull(DealDeadline.fromTitle("내일까지 배송되는 행사", TIME));
        assertNull(DealDeadline.fromTitle("특가 상품 내일까지 무료배송", TIME));
        assertNull(DealDeadline.fromTitle("반품 기한: 내일까지", TIME));
        assertNull(DealDeadline.fromTitle("12/32까지 세일", TIME));
        assertNull(DealDeadline.fromBody("할인 기간: 11/30~12/1", TIME));
        assertNull(DealDeadline.fromBody("내일까지 주문 시 출고", TIME));
    }

    @Test
    void usesOriginalArticleBodyAndOnlyPublicProductImagesFromTheSource() {
        var articleUri = URI.create("https://arca.live/b/hotdeal/70");
        var article = DealEvidence.article(mapper, "arca", articleUri, """
                <meta property="og:image" content="https://unrelated.test/picture.jpg">
                <meta property="og:image" content="https://ac.arca.live/board/logo.svg">
                <meta content='//ac.arca.live/20261201sac/kimchi.jpg?sig=abc&amp;expires=123' property='og:image'>
                <div class="fr-view article-content">
                  <div><p>할인 기간: 내일 20:00까지<br>배송: 모레까지</p></div>
                </div>
                <div class="message"><div class="text">할인 기간: 오늘까지</div></div>
                """, TIME);
        assertEquals(Instant.parse("2026-12-01T11:00:00Z"), article.expiresAt());
        assertEquals("https://ac.arca.live/20261201sac/kimchi.jpg?sig=abc&expires=123", article.imageUrl());
        var spoofed = DealEvidence.article(mapper, "arca", articleUri, """
                <meta property="og:image" content="https://ac.arca.live@unrelated.test/item.jpg">
                <meta property="og:image" content="http://ac.arca.live/item.jpg">
                <meta property="og:image" content="https://ac.arca.live/20261201sac/item.html">
                """);
        assertNull(spoofed.imageUrl());
    }

    @Test
    void readsThumbnailsFromThePublishedRuliwebAndQuasarzoneImagePaths() {
        var meta = "<meta property=\"og:image\" content=\"%s\">";
        var ruliweb = URI.create("https://bbs.ruliweb.com/market/board/1020/read/109546");
        for (var host : List.of("i1.ruliweb.com", "i2.ruliweb.com", "i3.ruliweb.com")) {
            var image = "https://" + host + "/ori/26/12/02/photo.webp";
            assertEquals(image, DealEvidence.article(mapper, "ruliweb", ruliweb, meta.formatted(image)).imageUrl());
        }
        var quasarImage = "https://img2.quasarzone.com/editor/2026/12/02/photo.webp";
        assertEquals(quasarImage, DealEvidence.article(mapper, "quasarzone", QUASARZONE,
                meta.formatted(quasarImage)).imageUrl());
        assertNull(DealEvidence.article(mapper, "quasarzone", QUASARZONE,
                meta.formatted("https://img2.quasarzone.com/store/shop.webp")).imageUrl());
        assertNull(DealEvidence.article(mapper, "ruliweb", ruliweb,
                meta.formatted("https://i1.ruliweb.com.example.test/ori/26/12/02/photo.webp")).imageUrl());
    }

    @Test
    void acceptsTheFmkoreaImageRedirectHostWithoutTrustingLookalikeDomains() {
        var fmkorea = URI.create("https://www.fmkorea.com/10");
        var image = "https://ext.fmkorea.org/files/attach/2026/product.webp";
        var meta = "<meta property=\"og:image\" content=\"%s\">";
        assertEquals(image, DealEvidence.article(mapper, "fmkorea", fmkorea, meta.formatted(image)).imageUrl());
        assertNull(DealEvidence.article(mapper, "fmkorea", fmkorea,
                meta.formatted("https://ext.fmkorea.org.example.test/files/attach/product.webp")).imageUrl());
    }

    @Test
    void usesClienResizedImageOnlyWhenItMatchesTheOriginalPreview() {
        var clien = URI.create("https://www.clien.net/service/board/jirum/19301301");
        var source = "https://edgio.clien.net/F01/2026/12/19301301/product.jpeg";
        var html = """
                <meta property="og:image" content="%s">
                <img src="https://edgio.clien.net/F01/2026/12/19301301/unrelated.jpeg?scale=width:600">
                <img src="%s?scale=width:600&amp;quality=80">
                """.formatted(source, source);
        assertEquals(source + "?scale=width:600&quality=80",
                DealEvidence.article(mapper, "clien", clien, html).imageUrl());
        assertEquals(source, DealEvidence.article(mapper, "clien", clien,
                html.replace(source + "?scale=width:600&amp;quality=80", "https://example.test/product.jpeg")).imageUrl());
    }

    @Test
    void hidesConfirmedRetailPriceIncreasesAndReopensWhenTheDiscountReturns() {
        var post = post("71", "테스트 이어폰", "110000원", "무료", TIME);
        var coupon = post("72", "다른 조건 이어폰", "110000원", "무료", TIME);
        var groups = DealGroups.combine(List.of(post, coupon));
        var clock = new TestClock();
        var shopPrice = new AtomicReference<>("115000");
        var evidence = new DealEvidence(null, mapper, clock, false, (uri, limit, accept) -> {
            if (uri.equals(PRODUCT)) {
                var amount = shopPrice.get();
                return amount == null ? new PublicPage.Response(403, "", null, null) : ok("""
                        <script type="application/ld+json">
                        {"@type":"Product","offers":{"@type":"Offer","url":"%s",
                            "priceCurrency":"KRW","price":"%s","availability":"https://schema.org/InStock"}}
                        </script>
                        """.formatted(PRODUCT, amount));
            }
            return ok("""
                    <table class="article-options"><tr><td class="displayName"><span>링크</span></td>
                      <td><a href="%s">%s</a></td></tr></table>
                    <div class="fr-view article-content">%s</div>
                    """.formatted(PRODUCT, PRODUCT, uri.toString().equals(coupon.url()) ? "쿠폰 적용 가격" : ""));
        });

        evidence.scanStock(groups);
        assertNull(evidence.view(groups).get(post.id()).increasedPrice());

        shopPrice.set("110000");
        clock.advance(10);
        evidence.scanStock(groups);
        assertNull(evidence.view(groups).get(post.id()).increasedPrice());

        shopPrice.set("135000");
        clock.advance(10);
        evidence.scanStock(groups);
        assertEquals("135000", evidence.view(groups).get(post.id()).increasedPrice().amount().toPlainString());
        assertNull(evidence.view(groups).get(coupon.id()).increasedPrice());

        shopPrice.set(null);
        clock.advance(30);
        evidence.scanStock(groups);
        assertNotNull(evidence.view(groups).get(post.id()).increasedPrice());

        shopPrice.set("109000");
        clock.advance(10);
        evidence.scanStock(groups);
        assertNull(evidence.view(groups).get(post.id()).increasedPrice());
    }

    @Test
    void acceptsOnlyUnambiguousPricesFromTheExactRetailOffer() {
        var offer = """
                {"@type":"Offer","url":"%s","priceCurrency":"KRW","price":"%s","availability":"https://schema.org/InStock"}
                """;
        var html = """
                <script type="application/ld+json">
                {"@type":"Product","offers":[%s]}
                </script>
                """;
        var matching = offer.formatted(PRODUCT, "10000");
        var unrelated = offer.formatted(PRODUCT.toString().replace("987", "988"), "8000");
        var option = offer.formatted(PRODUCT, "12000");
        assertEquals("10000", DealEvidence.merchantListing(mapper, PRODUCT, html.formatted(matching + "," + unrelated))
                .price().amount().toPlainString());
        assertNull(DealEvidence.merchantListing(mapper, PRODUCT, html.formatted(matching + "," + option)).price());

        var kurly = URI.create("https://www.kurly.com/goods/123");
        var aggregate = """
                {"@type":"AggregateOffer","url":"%s","priceCurrency":"KRW","offerCount":%d,
                    "lowPrice":12000,"highPrice":%d,"availability":"https://schema.org/InStock"}
                """;
        assertNull(DealEvidence.merchantListing(mapper, kurly, html.formatted(aggregate.formatted(kurly, 2, 14000))).price());
        assertNotNull(DealEvidence.merchantListing(mapper, kurly, html.formatted(aggregate.formatted(kurly, 1, 12000))).price());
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
