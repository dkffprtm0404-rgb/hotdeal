package com.example.hotdeal;

import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
            + "|로봇\\s+청소기|에어\\s+프라이어|그래픽\\s+카드|보조\\s+배터리|스마트\\s+워치"
            + "|다운\\s+(?:재킷|자켓)|빔\\s+프로젝터|커피\\s+머신|공기\\s+청정기|캠핑\\s+의자|전동\\s+드릴");
    private static final Pattern SALE_CONDITION = Pattern.compile("(?U)\\b(?:구매|결제|주문|가입)\\s*(?:시|하면)\\b.*");
    private static final Pattern NON_ITEM = Pattern.compile("(?iU)할인\\s*종료|품절(?!\\s*임박)"
            + "|전\\s*(?:제품|상품|품목)\\s*(?:\\d+\\s*(?:%|프로)\\s*)?(?:할인|쿠폰)"
            + "|상품권|기프티콘|교환권|가입\\s*이벤트|무료\\s*배포|(?:다운로드|쿠폰)\\s*코드"
            + "|\\b(?:에픽\\s*(?:게임즈|스토어)|epic\\s+games\\s+store|스팀\\s+게임)\\b");
    private static final Pattern GROCERIES = Pattern.compile("(?iU)^(?:\\[[^\\]]+\\]\\s*)*(?:음식|먹거리|식품(?:/건강)?)\\b"
            + "|(?:과자|쿠키|라면|콜라|사이다|음료|주스|생수|샘물|젤리|아이스\\s*크림|우유|맥주|아메리카노|콤부차"
            + "|김치|만두|삼겹살|한우|한돈|닭가슴살|치킨|통다리|버거|수프|스프|양파|감자|고구마|잡곡|즉석밥)\\b"
            + "|\\b(?:빙그레|오리온|농심|오뚜기|롯데웰푸드)\\b.*\\d+\\s*(?:개입|개|봉|팩)\\b"
            + "|\\d[\\d.,]*\\s*(?:m?l\\s*[,×x*]?\\s*\\d+\\s*(?:개입|개|병|캔|팩|입|펫|pet)"
            + "|(?:kg|g)\\s*[,×x*]?\\s*\\d+\\s*(?:개입|봉|팩|포))\\b");
    private static final Pattern ITEM_KIND = Pattern.compile("(?U)\\b(?:"
            + "전기장판|전기매트|전기요|온수매트|온열매트|탄소매트|전기담요|히터|전기난로|제습기|가습기|공기청정기|선풍기|에어컨"
            + "|로봇청소기|청소기|커피머신|에어프라이어|인덕션|전자레인지|오븐|식기세척기|냉장고|세탁기|건조기"
            + "|스마트워치|(?:손목|전자|벽걸이|탁상)?시계|헤드폰|이어폰|헤드셋|스피커|사운드바|턴테이블|카메라|렌즈|삼각대|캠코더"
            + "|노트북|태블릿|모니터|키보드|마우스|프린터|공유기|그래픽카드|보조배터리|건전지|충전지|게임기|조이콘|컨트롤러|빔프로젝터"
            + "|소파|책상|식탁|의자|책장|침대|매트리스|선반|조명|거울|(?:롱|숏)?패딩|다운재킷|다운자켓|코트|점퍼|재킷|자켓"
            + "|후리스|플리스|운동화|등산화|슬리퍼|부츠|스니커즈|백팩|가방|캐리어|장갑|텐트|침낭|캠핑의자|랜턴"
            + "|자전거|킥보드|런닝머신|덤벨|골프채|퍼터|스노보드|유모차|카시트|인형|레고|피규어|보드게임|전자피아노|전동드릴"
            + ")\\b(?!\\s*(?:전용|호환|교체용)\\b)(?!\\s+(?:케이스|커버|파우치|필름|리필)\\b(?!\\s*(?:포함|증정)))");
    private static final Pattern MODEL_CODE = Pattern.compile("(?iU)\\b(?=[a-z0-9-]{4,24}\\b)(?=[a-z0-9-]*[0-9])"
            + "(?:[a-z]{1,12}-[a-z0-9]{2,12}(?:-[a-z0-9]{1,8})*|[a-z]{2,8}[0-9]{3,7}[a-z0-9]{0,5})\\b");
    private static final Map<String, String> ALIASES = Map.of("전자시계", "시계", "손목시계", "시계",
            "롱패딩", "패딩", "숏패딩", "패딩", "다운자켓", "패딩", "다운재킷", "패딩");

    record Trend(String name, Product product, int recent, int previous, DealPost recentPost) {
        public int increase() { return recent - previous; }
    }

    private record Topic(String name, Product product) {}

    private static final class Counts {
        int recent;
        int previous;
        DealPost recentPost;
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
            var name = product == null ? productName(title) : product.name();
            if (name == null) continue;
            var counts = totals.computeIfAbsent(new Topic(name, product), ignored -> new Counts());
            if (post.postedAt().isBefore(currentStart)) {
                counts.previous++;
            } else {
                counts.recent++;
                counts.recentPost = post;
            }
        }
        return totals.entrySet().stream().map(entry -> new Trend(entry.getKey().name(), entry.getKey().product(),
                        entry.getValue().recent, entry.getValue().previous, entry.getValue().recentPost))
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

    private static String productName(String title) {
        var item = SALE_CONDITION.matcher(title).replaceFirst("");
        var kinds = ITEM_KIND.matcher(COMPOUND.matcher(item).replaceAll(match -> match.group().replaceAll("\\s+", "")));
        String name = null;
        while (kinds.find()) name = ALIASES.getOrDefault(kinds.group(), kinds.group());
        if (name != null) return name;

        var model = MODEL_CODE.matcher(item);
        if (!model.find()) return null;
        var code = model.group().toUpperCase(Locale.ROOT);
        return model.find() ? null : code;
    }
}
