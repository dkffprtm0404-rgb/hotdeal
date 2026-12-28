package com.example.hotdeal;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.example.hotdeal.UsedMarket.Product;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UsedDealTrendsTests {
    private static final Instant NOW = Instant.parse("2026-12-28T01:25:00Z");

    @Test
    void comparesAdjacentWindowsAndAttributesCrossPostsToTheFirstWindow() {
        var posts = List.of(
                post("arca", "1", "일월 전기장판", "41,000원", "11번가", 30),
                post("fmkorea", "2", "일월 전기장판", "41,000원", "11번가", 21),
                post("arca", "3", "[쿠팡] 한일 전기 장판 특가 52,000원 무료배송", "52,000원", "쿠팡", 24),
                post("arca", "4", "한일 전기장판 (52,000원)", "52,000원", "쿠팡", 4),
                post("fmkorea", "5", "한일 전기장판 52,000원", "52,000원", "쿠팡", 3),
                post("ppomppu", "6", "경동 전기장판 체감가 62,000원", "62,000원", "지마켓", 0),
                post("ruliweb", "7", "대성 전기장판", "60,000원", "11번가", 49),
                post("arca", "8", "선우 전기장판", "60,000원", "쿠팡", -1));

        assertEquals(List.of(new UsedDealTrends.Trend("전기장판", null, 2, 1, posts.get(5))),
                UsedDealTrends.find(DealGroups.combine(posts), List.of(), NOW));
    }

    @Test
    void discoversUnregisteredNamesAndDropsPromotionsAndNonRisingTopics() {
        var posts = List.of(
                post("arca", "1", "숏패딩 화이트 특가", null, "쿠팡", 2),
                post("arca", "2", "숏패딩 화이트 특가", null, "쿠팡", 1),
                post("fmkorea", "3", "스파오 롱패딩 블랙", "58,000원", "11번가", 4),
                post("fmkorea", "4", "GAP 패딩 슬리퍼", "9,000원", "지마켓", 5),
                post("arca", "5", "쿠팡 특가 골라 담기 무료 배송 쿠폰", "1,000원", "쿠팡", 3),
                post("fmkorea", "6", "오늘의 특가 쿠폰 골라담기", "9,000원", "11번가", 4),
                post("arca", "7", "백화점 상품권 특가", "44,000원", "쿠팡", 3),
                post("arca", "8", "인스탁스 카메라", "43,000원", "쿠팡", 6),
                post("arca", "9", "빈티지 필름 카메라 정품", "53,000원", "쿠팡", 7),
                post("arca", "10", "코닥 카메라", "58,000원", "쿠팡", 28),
                post("arca", "11", "폴라로이드 카메라", "48,000원", "쿠팡", 48));

        assertEquals(List.of(new UsedDealTrends.Trend("패딩", null, 2, 0, posts.getFirst())),
                UsedDealTrends.find(DealGroups.combine(posts), List.of(), NOW));
    }

    @Test
    void ignoresGroceryDealsAndDigitalPromotionsInTheUsedTab() {
        var posts = List.of(
                post("arca", "1", "하늘보리 에코 무라벨, 1.5L, 12개", "14,000원", "쿠팡", 2),
                post("arca", "2", "동원샘물 무라벨 2L 24병", "16,000원", "쿠팡", 1),
                post("fmkorea", "3", "빙그레 부라보콘 10개+끌레도르바 10개", "14,000원", "11번가", 4),
                post("fmkorea", "4", "빙그레 요맘때콘 10개+끌레도르바 10개", "16,000원", "지마켓", 5),
                post("arca", "5", "드롱기 커피머신 1.5L", "170,000원", "쿠팡", 3),
                post("fmkorea", "6", "위즈웰 커피머신 1.2L", "79,000원", "11번가", 4),
                post("fmkorea", "7", "국내산 양파 5kg 실중량", "5,940원", "지마켓", 1),
                post("fmkorea", "8", "햇 양파 5kg", "5,740원", "쿠팡", 3),
                post("clien", "9", "에픽 스토어 무료 다운로드", null, "기타", 7),
                post("clien", "10", "에픽 스토어 한글 게임 무료", null, "기타", 8));

        assertEquals(List.of(new UsedDealTrends.Trend("커피머신", null, 2, 0, posts.get(4))),
                UsedDealTrends.find(DealGroups.combine(posts), List.of(), NOW));
    }

    @Test
    void requiresProductEvidenceAndKeepsTheLatestCountedOriginal() {
        var posts = List.of(
                post("arca", "1", "배스킨라빈스 전제품 50프로 할인쿠폰 1만원 이상 구매시 최대 1만원 할인", "1원", "해피포인트", 1),
                post("fmkorea", "2", "프리미엄 특가존 2만원 이상 구매시 무료배송", "20,000원", "쿠팡", 3),
                post("arca", "3", "몽베스트 블랜딩 콤부차 달콤 40스틱 4가지맛", "2,000원", "네이버", 2),
                post("fmkorea", "4", "오늘의 한정판 달콤 특가", "3,000원", "네이버", 4),
                post("arca", "5", "한일 전기 장판 구매시 무료 배송", "49,000원", "쿠팡", 1),
                post("fmkorea", "6", "일월 전기장판", "51,000원", "지마켓", 3),
                post("arca", "7", "소니 MDR-7506", "110,000원", "쿠팡", 1),
                post("fmkorea", "8", "SONY mdr-7506 정품", "120,000원", "11번가", 4));

        assertEquals(List.of(new UsedDealTrends.Trend("MDR-7506", null, 2, 0, posts.get(6)),
                        new UsedDealTrends.Trend("전기장판", null, 2, 0, posts.get(4))),
                UsedDealTrends.find(DealGroups.combine(posts), List.of(), NOW));
    }

    @Test
    void joinsCatalogAliasesWithoutCountingAccessoriesAsTheMainItem() {
        var product = new Product("ps5-pro", "소니 플레이스테이션 5 프로", "게임기", "PS5 Pro", List.of("플스5 프로"), List.of());
        var posts = List.of(
                post("arca", "1", "PS5 Pro 본체 2TB", "810,000원", "쿠팡", 2),
                post("fmkorea", "2", "플스5 프로 본체", "830,000원", "11번가", 5),
                post("ppomppu", "3", "PS5 Pro 콘솔 커버", "32,000원", "쿠팡", 3));

        assertEquals(List.of(new UsedDealTrends.Trend(product.name(), product, 2, 0, posts.getFirst())),
                UsedDealTrends.find(DealGroups.combine(posts), List.of(product), NOW));
    }

    private static DealPost post(String source, String number, String title, String price, String market, long hoursAgo) {
        return new DealPost(source + ":" + number, source, DealPost.urlFor(source, number), title, price,
                market, "무료배송", NOW.minus(Duration.ofHours(hoursAgo)));
    }
}
