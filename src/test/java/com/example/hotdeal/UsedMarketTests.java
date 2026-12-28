package com.example.hotdeal;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ui.ExtendedModelMap;

import tools.jackson.databind.json.JsonMapper;

import com.example.hotdeal.UsedMarket.Market;
import com.example.hotdeal.UsedMarket.Offer;
import com.example.hotdeal.UsedMarket.Source;
import com.example.hotdeal.UsedMarket.State;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

class UsedMarketTests {
    private static final Instant NOW = Instant.parse("2026-12-24T08:30:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void comparesDevicesAndKeepsBundlesThatIncludeTheDevice(@TempDir Path directory) {
        var data = new LocalData(directory.toString(), mapper);
        var used = market(data, apify(data));

        assertAll(
                () -> assertTitles(used, "iphone-15-pro", false, "아이폰15프로 내추럴 <-> 아이폰15프로 블랙",
                        "아이폰 15 프로 블랙으로 교환 원해요", "아이폰 15 프로 사생활보호 강화유리 2매",
                        "아이폰 15 프로 케이스 + 강화유리", "아이폰 15 프로 충전 케이블",
                        "아이폰 16 프로 판매 (아이폰 15 프로 교환 가능)"),
                () -> assertTitles(used, "switch-2", false, "닌텐도 스위치 21년도 배터리개선판",
                        "닌텐도 스위치2 슈퍼마리오파티 잼버리 게임", "닌텐도 스위치2 본체용 거치대",
                        "닌텐도 스위치2 256GB SD 카드"),
                () -> assertTitles(used, "ps5-pro", false, "플스5 프로 PS5 타이틀 스텔라 블레이드",
                        "플스5 PS5 Pro 울버린에디션 콘솔커버 미개봉", "PS5 Pro 디스크 드라이브",
                        "PS5 Pro 듀얼센스 풀박스", "PS5 슬림 판매 (PS5 Pro 추가금 교환)"),
                () -> assertTitles(used, "galaxy-z-flip7", false,
                        "[미사용/새상품]갤럭시S26플러스 재고정리 할인[23,24,25,플립7]", "Z 플립7 FE 미개봉"),
                () -> assertTitles(used, "wh-1000xm6", false, "WH-1000XM6 파우치", "WH-1000XM5 (WH-1000XM6 비교)"),
                () -> assertTitles(used, "iphone-15-pro", true, "아이폰 15 프로 128GB (배터리 교환)",
                        "아이폰 15 프로 128GB 케이스 포함 판매 교환X"),
                () -> assertTitles(used, "switch-2", true, "닌텐도 스위치 2 2026년 본체",
                        "닌텐도 스위치2 새제품미개봉 (보호필름+파우치+케이스+본체)"),
                () -> assertTitles(used, "ps5-pro", true, "PS5 Pro & 패드", "PS5 Pro 2TB + 울버린 타이틀",
                        "PS5 Pro 본체 + 정품 디스크 드라이브 + 듀얼센스"),
                () -> assertTitles(used, "galaxy-z-flip7", true, "플립7. 512. S급", "갤럭시 Z 플립7 미개봉 자급제 (케이스 포함)"),
                () -> assertTitles(used, "wh-1000xm6", true, "소니 WH-1000XM6 블랙 헤드폰"));
    }

    @Test
    void appliesTheSameEligibilityAndFiltersToCachedOffersAndPriceSummary(@TempDir Path directory) throws IOException {
        var data = new LocalData(directory.toString(), mapper);
        var earlier = NOW.minus(Duration.ofDays(2));
        var recent = NOW.minus(Duration.ofHours(1));
        data.write("used-apify-ps5-pro.json", new ApifyUsedListings.Snapshot(NOW, "392", "역삼1동", Map.of(
                Market.DAANGN, new Source(Market.DAANGN, State.READY, NOW, List.of(
                        offer(Market.DAANGN, "PS5 Pro 풀박스", 950_000, earlier),
                        offer(Market.DAANGN, "PS5 Pro 본체", 1_350_000, recent),
                        offer(Market.DAANGN, "PS5 Pro 콘솔 커버 미개봉", 90_000, recent),
                        offer(Market.DAANGN, "PS5 Pro", 165, recent))),
                Market.BUNJANG, new Source(Market.BUNJANG, State.READY, NOW, List.of(
                        offer(Market.BUNJANG, "PS5 Pro 2TB", 1_100_000, recent),
                        offer(Market.BUNJANG, "PS5 Pro 본체", 1_500_000, earlier))),
                Market.JOONGNA, new Source(Market.JOONGNA, State.READY, NOW, List.of(
                        offer(Market.JOONGNA, "PS5 Pro 풀박스", 1_250_000, null)))), Set.of(), true));

        var apify = apify(data);
        var used = market(data, apify);
        var controller = new UsedMarketController(used, apify, mock(RadarService.class), CLOCK);
        var card = used.summaries("PS5 Pro", "", true).getFirst();

        assertAll(
                () -> assertEquals(950_000L, card.lowest()),
                () -> assertEquals(5, card.count()),
                () -> assertPrices(controller, "", "", 5, 950_000L, 1_250_000L),
                () -> assertPrices(controller, "bunjang", "", 2, 1_100_000L, 1_300_000L),
                () -> assertPrices(controller, "", "24h", 2, 1_100_000L, 1_225_000L),
                () -> assertPrices(controller, "bunjang", "24h", 1, 1_100_000L, 1_100_000L),
                () -> assertPrices(controller, "joongna", "24h", 0, null, null));
    }

    private static void assertTitles(UsedMarket used, String id, boolean expected, String... titles) {
        var product = used.product(id);
        for (var title : titles) assertEquals(expected, product.matchesListing(title, ""), title);
    }

    private static void assertPrices(UsedMarketController controller, String market, String period,
                                     int count, Long lowest, Long median) {
        var model = new ExtendedModelMap();
        controller.detail("ps5-pro", market, "latest", period, false, model);
        assertAll(
                () -> assertEquals(count, ((List<?>) model.get("offers")).size()),
                () -> assertEquals(5, model.get("listingCount")),
                () -> assertEquals(lowest, model.get("lowest")),
                () -> assertEquals(median, model.get("median")));
    }

    private static Offer offer(Market market, String title, long price, Instant updatedAt) {
        return new Offer(market, title, price, "https://example.test/" + price, "", null, false, updatedAt);
    }

    private UsedMarket market(LocalData data, ApifyUsedListings apify) {
        var sources = new UsedListingSources(mapper, CLOCK, "", "", "", "", false, false,
                (url, limit, accept, authorization) -> { throw new AssertionError("unexpected offer request"); });
        return new UsedMarket(data, sources, apify, CLOCK, false, false);
    }

    private ApifyUsedListings apify(LocalData data) {
        return new ApifyUsedListings(mapper, data, CLOCK, "", "392", "역삼1동",
                (url, authorization, input) -> { throw new AssertionError("unexpected Apify run"); },
                (url, cookies) -> { throw new AssertionError("unexpected Daangn search"); });
    }
}
