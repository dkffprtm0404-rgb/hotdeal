package com.example.hotdeal;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductHistoryTests {

    private static final Instant NOW = Instant.parse("2026-11-30T05:00:00Z");
    private static final Instant EARLIER = NOW.minus(Duration.ofDays(3));

    @ParameterizedTest
    @CsvSource({
            "[G마켓] Samsung Galaxy Buds4 Pro 무선 이어폰 당일출고, 삼성 갤럭시 버즈4 프로 SM-R640",
            "갤럭시 버즈4 프로 신한 카드 할인, Samsung SM-R640 신한카드",
            "갤럭시 버즈4 프로 블랙, Samsung SM-R640 Black",
            "Samsung 990 PRO SSD 2 TB 당일출고, 삼성전자 SSD 990Pro 2TB",
            "ASUS Dual GeForce RTX 5070 12GB 그래픽카드, 에이수스 듀얼 RTX5070 12GB"
    })
    void comparesRecognizableProductsWithRewordedTitles(String currentTitle, String earlierTitle) {
        var comparison = comparison(currentTitle, earlierTitle);
        assertNotNull(comparison);
        assertEquals(new BigDecimal("100000"), comparison.previousLow());
        assertEquals("NEAR", comparison.position());
    }

    @ParameterizedTest
    @CsvSource({
            "삼성 갤럭시 버즈4 프로 SM-R640, 삼성 갤럭시 버즈4 SM-R540",
            "삼성 갤럭시 버즈4 프로 SM-R640, 삼성 갤럭시 버즈4 프로 SM-R640 케이스",
            "삼성 갤럭시 버즈4 프로 SM-R640, 삼성 갤럭시 버즈4 프로 SM-R640X",
            "갤럭시 버즈4 프로 블랙, 삼성 SM-R640X Black",
            "갤럭시버즈4프로 블랙, Galaxy Buds4 Pro 화이트",
            "버즈4프로 리미티드 에디션, 삼성 버즈4프로",
            "버즈4프로 단품, 버즈4프로 1+1",
            "버즈4프로 새제품, 삼성 버즈4프로 리퍼",
            "버즈4프로, 삼성 버즈4프로 리퍼",
            "버즈4프로 블랙, 삼성 버즈4프로",
            "갤럭시 버즈4 프로 블랙, 삼성 갤럭시 버즈4 프로 블랙/화이트",
            "버즈4프로 국내정발, 버즈4프로 해외직구",
            "삼성전자 갤럭시 버즈4 프로 라틴 아메리칸 버전, 갤럭시 버즈4 프로 SM-R640",
            "버즈4프로 당일출고, 버즈4프로 와우회원가",
            "버즈4프로 신한카드, 버즈4프로 삼성카드",
            "버즈4프로 당일출고, 버즈4프로 삼롯나 카드",
            "버즈4프로 당일출고, 버즈4프로 카드 청구할인",
            "버즈4프로, 버즈4프로 캐시백 적용가",
            "Samsung 990 PRO 2TB, 삼성 990 PRO SSD 1 TB",
            "Samsung 990 PRO 2TB, 삼성 980 PRO SSD 2 TB",
            "Samsung 990 PRO 2TB, 삼성 990 PRO SSD 2 TB 방열판",
            "ASUS Dual GeForce RTX 5070 12GB 그래픽카드, 에이수스 듀얼 RTX5070 Ti 12GB",
            "ASUS Dual GeForce RTX 5070 12GB 그래픽카드, MSI 벤투스 2X RTX5070 12GB",
            "ASUS Dual GeForce RTX 5070 12GB 그래픽카드, 에이수스 듀얼 RTX5070 OC 12GB",
            "오리온 황치즈 미쯔 222g x 5개, 오리온 미쯔 황치즈 223g 5개",
            "오리온 황치즈 미쯔 222g x 5개, 오리온 미쯔 황치즈 6p 222g 5개",
            "오리온 황치즈 미쯔 222g x 5개, 오리온 미쯔 초코 222g 5개",
            "하만카돈 LUNA 블랙, Harman/Kardon Luna 그레이",
            "하만카돈 LUNA, Harman/Kardon Luna Portable Speaker Case",
            "보스 QC 울트라 헤드폰 2세대 화이트 스모크, Bose QuietComfort Ultra Headphones 2nd Gen 화이트",
            "보스 QC 울트라 헤드폰 2세대 + 이어쿠션, Bose QuietComfort Ultra Headphones 1st Gen with ear cushions",
            "보스 QC 울트라 헤드폰 2세대 + 이어쿠션, 보스 QC 울트라 헤드폰 2세대 교체용 이어쿠션",
            "보스 QC 울트라 헤드폰 2세대, Bose QuietComfort Ultra Headphones 2nd Gen Carrying Case",
            "삼성 갤럭시 버즈 온, 갤럭시 버즈 온 전용 케이스",
            "생활용품 AB-123 당일출고, 다른 제품 AB-123"
    })
    void keepsDifferentOrUnverifiedProductsAndTermsApart(String currentTitle, String earlierTitle) {
        assertNull(comparison(currentTitle, earlierTitle));
    }

    @Test
    void comparesVerifiedFoodUnitPricesAcrossQuantitiesAndTitleWording() {
        var sameSize = comparison("오리온 황치즈 미쯔 222g x 5개 무료배송", "오리온 미쯔 황치즈 222g 5개");
        assertNotNull(sameSize);
        assertEquals("NEAR", sameSize.position());
        assertEquals(0, new BigDecimal("20000").compareTo(sameSize.previousLow()));

        var otherSize = comparison("오리온 황치즈 미쯔 222g x 5개", "오리온 미쯔 황치즈 222g 3개");
        assertNotNull(otherSize);
        assertEquals(5, otherSize.currentPack().count());
        assertEquals(3, otherSize.lowestPack().count());
        assertEquals(new BigDecimal("-37.6"), otherSize.changeFromLowest().percent());
    }

    @Test
    void comparesLandedPricesAcrossMarkets() {
        var current = observe("1", "삼성 갤럭시 버즈4 프로", "99000원", "지마켓", "3000원", NOW);
        var recent = NOW.minus(Duration.ofHours(2));
        var comparison = DealPrices.compare(current, List.of(
                observe("2", "갤럭시 버즈4 프로 SM-R640", "96000원", "쿠팡", "5000원", recent),
                observe("3", "갤럭시 버즈4 프로 SM-R640", "100000원", "롯데ON", "무료", recent),
                observe("4", "갤럭시 버즈4 프로 SM-R640", "$70", "G마켓", "무료", recent),
                observe("5", "갤럭시 버즈4 프로 SM-R640", "90000원", "옥션", "조건부 무료", recent),
                observe("6", "갤럭시 버즈4 프로 SM-R640 신한카드", "90000원", "G마켓", "무료", recent),
                observe("7", "갤럭시 버즈4 프로 SM-R640", "91000원", "쿠팡로켓와우", "무료", recent)));
        assertNotNull(comparison);
        assertEquals(new BigDecimal("100000"), comparison.previousLow());
        assertEquals("롯데on", comparison.lowestMarket());
        assertEquals("NEAR", comparison.position());
        assertTrue(comparison.shippingIncluded());
        assertEquals(new BigDecimal("100000"), comparison.recent().amount());
        assertEquals(new BigDecimal("2000"), comparison.recent().change().amount());
        assertEquals(new BigDecimal("2.0"), comparison.recent().change().percent());
    }

    @Test
    void dropsOnlyTheRecentRepeatOfTheSameOffer() {
        var current = observe("1", "삼성 갤럭시 버즈4 프로", "104000원", "롯데ON", "무료", NOW);
        var repost = observe("2", "갤럭시 버즈4 프로 SM-R640", "104000원", "롯데온", "무료배송",
                NOW.minus(Duration.ofHours(1)));
        assertNull(DealPrices.compare(current, List.of(repost)));

        var otherMarket = observe("3", "갤럭시 버즈4 프로 SM-R640", "104000원", "쿠팡", "무료",
                NOW.minus(Duration.ofHours(2)));
        var otherTerms = observe("4", "갤럭시 버즈4 프로 SM-R640", "104000원", "롯데ON", "3000원",
                NOW.minus(Duration.ofHours(3)));
        var comparison = DealPrices.compare(current, List.of(repost, otherMarket, otherTerms));
        assertNotNull(comparison);
        assertEquals("MATCH", comparison.position());
        assertEquals("쿠팡", comparison.lowestMarket());
        assertEquals(new BigDecimal("107000"), DealPrices.compare(current, List.of(otherTerms)).previousLow());
    }

    @Test
    void limitsConditionalDealsToSameMarketAndTerms() {
        var current = observe("1", "삼성 갤럭시 버즈4 프로 신한카드", "104000원", "지마켓", "무료배송", NOW);
        assertNull(DealPrices.compare(current, List.of(
                observe("2", "갤럭시 버즈4 프로 SM-R640 신한카드", "90000원", "쿠팡", "무료", EARLIER),
                observe("3", "갤럭시 버즈4 프로 SM-R640 신한카드", "90000원", "G마켓", "3000원", EARLIER))));
    }

    @Test
    void browsesSameItemAcrossMarketsAndKeepsDifferentOptionsInSeparateCards() {
        var black = post("1", "삼성 갤럭시 버즈4 프로 블랙", "104000원", "지마켓", "무료배송", NOW);
        var cardPrice = post("2", "SM-R640 Black 신한카드", "99000원", "쿠팡", "배송비 별도", NOW.minusSeconds(60));
        var white = post("3", "갤럭시 버즈4 프로 화이트", "100000원", "쿠팡", "무료", NOW.minusSeconds(120));
        var chooseColor = post("4", "갤럭시 버즈4 프로 색상선택", "99000원", "롯데ON", "무료", NOW.minusSeconds(180));
        var region = post("5", "갤럭시 버즈4 프로 블랙 라틴 아메리칸 버전", "95000원", "쿠팡", "무료", NOW.minusSeconds(240));
        var groups = DealGroups.combine(List.of(black, cardPrice, white, chooseColor, region));
        var cards = DealGroups.combineForBrowse(groups);

        assertEquals(5, groups.size());
        assertEquals(List.of(List.of(black, cardPrice), List.of(white), List.of(chooseColor), List.of(region)),
                cards.stream().map(DealGroups.Group::posts).toList());
    }

    @ParameterizedTest
    @CsvSource({
            "하만카돈 루나 포터블 블루투스 스피커, Harman/Kardon LUNA Portable Bluetooth Speaker, 하만카돈 루나2",
            "삼성 갤럭시 버즈 온, SM-U600N 블랙, 삼성 갤럭시 버즈4 블랙",
            "보스 QC 울트라 헤드폰 2세대 + 이어쿠션, Bose QuietComfort Ultra Headphones 2nd Gen with ear cushions, 보스 QC 울트라 헤드폰 2세대"
    })
    void groupsVerifiedModelAliasesAcrossSellers(String firstName, String alias, String differentOption) {
        var first = post("1", firstName, "104000원", "11번가", "무료배송", NOW);
        var second = post("2", alias, "100000원", "G마켓", "무료", NOW.minus(Duration.ofHours(2)));
        var other = post("3", differentOption, "80000원", "쿠팡", "무료", NOW.minus(Duration.ofHours(3)));
        var cards = DealGroups.combineForBrowse(DealGroups.combine(List.of(first, second, other)));

        assertEquals(List.of(List.of(first, second), List.of(other)), cards.stream().map(DealGroups.Group::posts).toList());
        var comparison = DealPrices.compare(DealPrices.observe(first),
                List.of(DealPrices.observe(second), DealPrices.observe(other)));
        assertNotNull(comparison);
        assertEquals("지마켓", comparison.lowestMarket());
        assertEquals(new BigDecimal("100000"), comparison.previousLow());
    }

    @Test
    void countsSeparateEarlierDealsWithinTheHistoryWindow() {
        var current = observe("1", "Samsung Galaxy Buds4 Pro", "104000원", "G마켓", "무료", NOW);
        var comparison = DealPrices.compare(current, List.of(
                observe("2", "갤럭시 버즈4 프로 SM-R640", "90000원", "G마켓", "무료", NOW.minus(Duration.ofHours(24))),
                observe("3", "갤럭시 버즈4 프로 SM-R640", "80000원", "G마켓", "무료", NOW.minus(Duration.ofDays(366))),
                observe("4", "갤럭시 버즈4 프로 SM-R640", "101000원", "G마켓", "무료", NOW.minus(Duration.ofHours(25))),
                observe("5", "갤럭시 버즈4 프로 SM-R640", "100000원", "G마켓", "무료", NOW.minus(Duration.ofDays(90))),
                observe("6", "갤럭시 버즈4 프로 SM-R640", "80000원", "G마켓", "무료", NOW.plusSeconds(60))));
        assertNotNull(comparison);
        assertEquals(2, comparison.observedDays());
        assertEquals(new BigDecimal("90000"), comparison.previousLow());
    }

    @Test
    void loadsLegacyProductAndExactTitleHistory(@TempDir Path directory) throws Exception {
        String legacy = """
                {"observations":[
                  {"postId":"arca:2","condition":{"title":"삼성갤럭시버즈4프로sm-r640블루투스무선이어폰당일출고",
                    "market":"지마켓","shipping":"무료","currency":"KRW"},"price":100000,
                    "postedAt":"2026-11-27T05:00:00Z"},
                  {"postId":"arca:3","condition":{"title":"일반과일혼합세트",
                    "market":"지마켓","shipping":"무료","currency":"KRW"},"price":21000,
                    "postedAt":"2026-02-26T05:00:00Z"}
                ]}
                """;
        var file = directory.resolve("price-history.json");
        Files.writeString(file, legacy);
        var mapper = JsonMapper.builder().findAndAddModules().build();
        var data = new LocalData(directory.toString(), mapper);
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var prices = new DealPrices(data, mapper, clock, false);
        var currentProduct = post("1", "Samsung Galaxy Buds4 Pro 당일 출고", "105000원", "G마켓", "무배", NOW);
        var currentExact = post("4", "일반 과일 혼합 세트", "22000원", "G마켓", "무배", NOW);
        var posts = List.of(currentProduct, currentExact);
        var groups = DealGroups.combine(posts);
        var hints = prices.view(groups);
        assertEquals(new BigDecimal("100000"), hints.get(currentProduct.id()).history().previousLow());
        assertEquals(new BigDecimal("21000"), hints.get(currentExact.id()).history().previousLow());
        assertEquals(legacy, Files.readString(file));

        prices.capture(posts, NOW);
        var reloaded = new DealPrices(data, mapper, clock, false);
        assertEquals(hints, reloaded.view(groups));
        assertEquals(4, mapper.readTree(Files.readString(file)).path("observations").size());
    }

    @Test
    void readsArchivedCardPricesForExactModelAndOptions(@TempDir Path directory) {
        var mapper = JsonMapper.builder().findAndAddModules().build();
        var prices = new DealPrices(new LocalData(directory.toString(), mapper), mapper, Clock.fixed(NOW, ZoneOffset.UTC), false);
        var luna = post("81", "Harman/Kardon LUNA Portable Bluetooth Speaker", "88940원", "G마켓", "무료", NOW);
        var luna2 = post("82", "하만카돈 루나2", "139000원", "G마켓", "무료", NOW);
        var black = post("83", "하만카돈 LUNA 블랙", "92900원", "11번가", "무료", NOW);
        var unpriced = post("84", "하만카돈 루나", null, "11번가", "", NOW);
        var groups = DealGroups.combine(List.of(luna, luna2, black, unpriced));
        var hints = prices.view(groups);
        var archive = hints.get(luna.id()).archived();
        assertEquals(List.of(new BigDecimal("97340"), new BigDecimal("97350")),
                archive.stream().map(DealPrices.ArchivedPrice::amount).toList());
        assertEquals("국민·롯데·신한·BC카드", archive.getFirst().payment());
        assertEquals("11번가", archive.getFirst().market());
        assertEquals("https://www.fmkorea.com/10510553289", archive.getFirst().url());
        assertNull(hints.get(luna.id()).history());
        assertTrue(hints.get(luna2.id()).archived().isEmpty());
        assertTrue(hints.get(black.id()).archived().isEmpty());
        assertEquals(archive, hints.get(unpriced.id()).archived());
    }

    @Test
    void usesVerifiedEarlierOffersAndKeepsRecordedConditionsAttached(@TempDir Path directory) throws Exception {
        var mapper = JsonMapper.builder().findAndAddModules().build();
        var data = new LocalData(directory.toString(), mapper);
        var prices = new DealPrices(data, mapper, Clock.fixed(NOW, ZoneOffset.UTC), false);
        var kimchi = post("86", "명장 김치찌개김치찜 250g 10개입", "20970원", "G마켓", "무료", NOW);
        var larger = post("87", "명장 김치찌개김치찜 300g 10개입", "22000원", "G마켓", "무료", NOW);
        var brita = post("88", "브리타 막스트라 프로 퓨어 퍼포먼스 필터 3입", "20690원", "11번가", "무료", NOW);
        var groups = DealGroups.combine(List.of(kimchi, larger, brita));
        var hints = prices.view(groups);

        var kimchiHint = hints.get(kimchi.id());
        assertEquals(Instant.parse("2026-11-24T09:52:37Z"), kimchiHint.history().lowestAt());
        assertEquals(0, new BigDecimal("2091").compareTo(kimchiHint.history().previousLow()));
        assertTrue(kimchiHint.archived().stream().anyMatch(price ->
                price.url().equals("https://whatdeal.kr/share/ppomppu_741887")
                        && price.amount().compareTo(new BigDecimal("19930")) == 0
                        && price.payment().equals("결제 조건 미표기")));
        assertNull(hints.get(larger.id()).history());
        assertTrue(hints.get(larger.id()).archived().isEmpty());
        var filters = hints.get(brita.id());
        assertNull(filters.history());
        assertTrue(filters.archived().stream().anyMatch(price -> price.payment().equals("T멤버십·카카오페이")
                && price.amount().compareTo(new BigDecimal("18150")) == 0));

        prices.capture(List.of(kimchi), NOW);
        var persisted = data.read("price-history.json", DealPrices.Saved.class);
        assertEquals(List.of(kimchi.id()), persisted.observations().stream().map(DealPrices.Observation::postId).toList());
        var reloaded = new DealPrices(data, mapper, Clock.fixed(NOW, ZoneOffset.UTC), false);
        assertEquals(hints, reloaded.view(groups));
    }

    private static DealPrices.Comparison comparison(String currentTitle, String earlierTitle) {
        var current = observe("1", currentTitle, "104000원", "G마켓", "무료배송", NOW);
        var earlier = observe("2", earlierTitle, "100000원", "지마켓", "무배", EARLIER);
        return DealPrices.compare(current, List.of(earlier));
    }

    private static DealPrices.Observation observe(String id, String title, String price, String market,
                                                   String shipping, Instant time) {
        return DealPrices.observe(post(id, title, price, market, shipping, time));
    }

    private static DealPost post(String id, String title, String price, String market, String shipping, Instant time) {
        return new DealPost("arca:" + id, "arca", DealPost.urlFor("arca", id), title, price, market, shipping, time);
    }
}
