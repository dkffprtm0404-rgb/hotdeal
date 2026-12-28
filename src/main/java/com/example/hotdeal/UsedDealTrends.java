package com.example.hotdeal;

import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.example.hotdeal.UsedMarket.Product;

final class UsedDealTrends {
    private static final Duration WINDOW = Duration.ofHours(24);
    private static final int MIN_RECENT_DEALS = 2;
    private static final int MAX_TRENDS = 5;
    private static final Pattern SHOP_PREFIX = Pattern.compile("^\\[([^\\]]+)]\\s*");
    private static final Pattern PRICE = Pattern.compile("(?i)(?:US\\$|[$€¥₩])\\s*\\d[\\d,.]*"
            + "|\\d[\\d,.]*\\s*(?:만\\s*)?원(?![가-힣])|\\d[\\d,.]*\\s*%");
    private static final Pattern PROMOTION = Pattern.compile("(?U)\\b(?:골라\\s*담기|무료\\s*배송|배송비\\s*무료"
            + "|타임\\s*특가|오늘의\\s*특가|역대\\s*최저가|쿠폰\\s*적용(?:가|\\s*시)?|카드\\s*할인|청구\\s*할인"
            + "|사은품\\s*증정|포인트\\s*적립|\\d+\\s*\\+\\s*\\d+|무배|특가|할인가|할인|쿠폰|증정|캐시백|체감가)\\b");
    private static final Pattern COMPOUND = Pattern.compile("전기\\s+(?:장판|매트|요)|(?:온수|온열|탄소)\\s+매트"
            + "|로봇\\s+청소기|에어\\s+프라이어|그래픽\\s+카드|보조\\s+배터리|스마트\\s+워치");
    private static final Pattern WORD = Pattern.compile("(?U)\\b[가-힣]{2,18}\\b");
    private static final Pattern NON_ITEM = Pattern.compile("(?iU)할인\\s*종료|품절(?!\\s*임박)|전\\s*(?:상품|품목)\\s*할인"
            + "|상품권|기프티콘|교환권|가입\\s*이벤트|무료\\s*배포|다운로드\\s*코드"
            + "|\\b(?:에픽\\s*(?:게임즈|스토어)|epic\\s+games\\s+store|스팀\\s+게임)\\b");
    private static final Pattern GROCERIES = Pattern.compile("(?iU)^(?:\\[[^\\]]+\\]\\s*)*(?:음식|먹거리|식품(?:/건강)?)\\b"
            + "|(?:과자|쿠키|라면|콜라|사이다|음료|주스|생수|샘물|젤리|아이스\\s*크림|우유|맥주|아메리카노"
            + "|김치|만두|삼겹살|한우|한돈|닭가슴살|치킨|통다리|버거|수프|스프|양파|감자|고구마|잡곡|즉석밥)\\b"
            + "|\\b(?:빙그레|오리온|농심|오뚜기|롯데웰푸드)\\b.*\\d+\\s*(?:개입|개|봉|팩)\\b"
            + "|\\d[\\d.,]*\\s*(?:m?l\\s*[,×x*]?\\s*\\d+\\s*(?:개입|개|병|캔|팩|입|펫|pet)"
            + "|(?:kg|g)\\s*[,×x*]?\\s*\\d+\\s*(?:개입|봉|팩|포))\\b");
    private static final Pattern NON_NAME = Pattern.compile(".*(?:전용|포함|미포함|모음|기획전|특가|할인|쿠폰|배송|적립|증정|이벤트)$");
    private static final Set<String> IGNORED_WORDS = Set.of("추천", "혜택", "오늘", "한정", "판매", "가격", "최대",
            "최저가", "체감", "역대가", "무료", "유료", "구매", "선착순", "재입고", "국내산", "국내생산", "정품",
            "미개봉", "신상품", "새상품", "리퍼", "색상", "선택", "랜덤", "개입", "낱개", "세트", "묶음", "패키지",
            "박스", "구성", "무라벨", "정리", "실중량", "대용량", "기타", "다양", "상품별다양", "택배", "배송비", "사은품", "멤버십",
            "골라담기", "핫딜", "대박", "기준", "카드", "프로모션", "스토어", "쿠팡", "네이버", "지마켓", "본체",
            "남성", "여성", "남녀공용", "블랙", "화이트", "그레이", "실버", "네이비", "베이지", "핑크", "검정", "샌드스톤",
            "싱글", "더블", "퀸사이즈");
    private static final Map<String, String> ALIASES = Map.of("전자시계", "시계", "손목시계", "시계",
            "롱패딩", "패딩", "숏패딩", "패딩");

    record Trend(String name, Product product, int recent, int previous) {
        int increase() { return recent - previous; }
    }

    private record Topic(String name, Product product) {}

    private static final class Counts {
        int recent;
        int previous;
    }

    private UsedDealTrends() {}

    static List<Trend> find(List<DealGroups.Group> deals, List<Product> products, Instant now) {
        var currentStart = now.minus(WINDOW);
        var previousStart = currentStart.minus(WINDOW);
        // Attribute a cross-post to its earliest appearance, including when it crosses the 24-hour boundary.
        var posts = deals.stream().map(deal -> deal.posts().getLast())
                .filter(post -> !post.postedAt().isAfter(now)).sorted(Comparator.comparing(DealPost::postedAt)).toList();
        var seenIds = new HashSet<String>();
        var lastIncluded = new HashMap<DealGroups.MatchKey, Instant>();
        var totals = new HashMap<Topic, Counts>();

        for (var post : posts) {
            if (!seenIds.add(post.id()) || NON_ITEM.matcher(post.title()).find()) continue;
            var title = cleanTitle(post);
            if (title.isBlank() || duplicate(post, title, lastIncluded) || post.postedAt().isBefore(previousStart)) continue;
            var product = products.stream().filter(item -> item.matchesItemTitle(title)).findFirst().orElse(null);
            if (product == null && GROCERIES.matcher(title).find()) continue;
            var name = product == null ? productWord(title, post.market()) : product.name();
            if (name == null) continue;
            var counts = totals.computeIfAbsent(new Topic(name, product), ignored -> new Counts());
            if (post.postedAt().isBefore(currentStart)) counts.previous++;
            else counts.recent++;
        }
        return totals.entrySet().stream().map(entry -> new Trend(entry.getKey().name(), entry.getKey().product(),
                        entry.getValue().recent, entry.getValue().previous))
                .filter(trend -> trend.recent() >= MIN_RECENT_DEALS && trend.increase() > 0)
                .sorted(Comparator.comparingInt(Trend::increase).reversed()
                        .thenComparing(Comparator.comparingInt(Trend::recent).reversed()).thenComparing(Trend::name))
                .limit(MAX_TRENDS).toList();
    }

    private static boolean duplicate(DealPost post, String title, Map<DealGroups.MatchKey, Instant> lastIncluded) {
        var match = DealGroups.matchKey(post);
        var key = match == null
                ? new DealGroups.MatchKey(DealGroups.fold(post.title()), DealGroups.fold(post.market()),
                        DealPost.priceKey(post.price()), DealGroups.fold(post.shipping()))
                : new DealGroups.MatchKey(DealGroups.fold(title).replaceAll("[^\\p{L}\\p{N}+]+", ""),
                        match.market(), match.price(), match.shipping());
        var earlier = lastIncluded.get(key);
        if (earlier != null && !post.postedAt().isAfter(earlier.plus(WINDOW))) return true;
        lastIncluded.put(key, post.postedAt());
        return false;
    }

    private static String cleanTitle(DealPost post) {
        var title = Normalizer.normalize(post.title(), Normalizer.Form.NFKC).strip();
        var prefix = SHOP_PREFIX.matcher(title);
        if (prefix.find() && DealGroups.fold(prefix.group(1)).equals(DealGroups.fold(post.market()))) {
            title = title.substring(prefix.end());
        }
        return PROMOTION.matcher(PRICE.matcher(title).replaceAll(" ")).replaceAll(" ").strip();
    }

    private static String productWord(String title, String market) {
        var words = WORD.matcher(COMPOUND.matcher(title).replaceAll(match -> match.group().replaceAll("\\s+", "")));
        var shop = DealGroups.fold(market);
        String name = null;
        while (words.find()) {
            var word = words.group();
            if (IGNORED_WORDS.contains(word) || NON_NAME.matcher(word).matches() || shop.contains(word)) continue;
            name = ALIASES.getOrDefault(word, word);
        }
        return name;
    }
}
