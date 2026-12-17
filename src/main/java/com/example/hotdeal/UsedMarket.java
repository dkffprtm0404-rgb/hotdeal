package com.example.hotdeal;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
class UsedMarket {
    private static final Duration CACHE_DURATION = Duration.ofMinutes(5);
    private static final Pattern PRODUCT_ID = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
    private static final Pattern PHOTO = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}\\.(?:jpg|png|webp)");
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M월 d일", Locale.KOREAN).withZone(SEOUL);
    private static final DateTimeFormatter KST = DateTimeFormatter.ofPattern("M월 d일 HH:mm", Locale.KOREAN)
            .withZone(SEOUL);
    private static final List<Product> DEFAULT_PRODUCTS = List.of(
            new Product("ps5-pro", "소니 플레이스테이션 5 프로", "게임기", "PS5 Pro",
                    List.of("PS5 Pro", "플스5프로", "플레이스테이션5프로"),
                    List.of("프로야구", "거치대", "수직스탠드", "충전독", "교체커버", "30주년"), "플스5-프로", "ps5-pro.jpg"),
            new Product("switch-2", "닌텐도 스위치 2", "게임기", "스위치2 본체",
                    List.of("닌텐도스위치2", "Nintendo Switch 2"), List.of("호환", "케이스만", "파우치만", "강화유리"),
                    "닌텐도-스위치2-본체", "switch-2.png"),
            new Product("iphone-15-pro", "애플 아이폰 15 프로", "전자기기", "아이폰 15 프로",
                    List.of("iPhone 15 Pro"), List.of("프로맥스", "promax", "케이스", "필름", "부품용", "로즈골드"),
                    "아이폰-15-프로", "iphone-15-pro.jpg"),
            new Product("wh-1000xm5", "소니 WH-1000XM5", "전자기기", "WH-1000XM5",
                    List.of("WH-1000XM5"), List.of("이어패드", "쿠션", "파우치", "호환"), "소니-wh-1000xm5", "wh-1000xm5.jpg"),
            new Product("hot-toys-mms832", "핫토이 존 윅 MMS832", "피규어", "MMS832",
                    List.of("MMS832"), List.of("MMS833", "헤드만", "부품")));

    enum Market {
        DAANGN("당근"), BUNJANG("번개장터"), JOONGNA("중고나라");

        private final String label;

        Market(String label) { this.label = label; }

        public String label() { return label; }
        public String key() { return name().toLowerCase(Locale.ROOT); }
    }

    enum State {
        READY, DISCONNECTED, UNAVAILABLE
    }

    record Product(String id, String name, String kind, String query, List<String> aliases, List<String> exclude,
                   String pricePage, String photo) {
        Product {
            aliases = words(aliases);
            exclude = words(exclude);
            photo = validPhoto(photo) ? photo : null;
        }

        Product(String id, String name, String kind, String query, List<String> aliases, List<String> exclude) {
            this(id, name, kind, query, aliases, exclude, null, null);
        }

        private static List<String> words(List<String> values) {
            return values == null ? List.of() : values.stream().filter(Objects::nonNull)
                    .filter(value -> !normalized(value).isEmpty()).toList();
        }

        boolean matchesListing(String title) {
            var name = normalized(title);
            return !name.contains("삽니다") && !name.contains("구합니다") && !name.contains("구매합니다")
                    && (name.contains(normalized(query)) || aliases.stream().map(UsedMarket::normalized).anyMatch(name::contains))
                    && exclude.stream().map(UsedMarket::normalized).noneMatch(name::contains);
        }

        boolean matchesSearch(String text) {
            return normalized(name).contains(text) || normalized(query).contains(text)
                    || aliases.stream().map(UsedMarket::normalized).anyMatch(alias -> alias.contains(text));
        }
    }

    record Offer(Market market, String title, long price, String url, String condition, Instant postedAt, boolean dateOnly) {
        Offer(Market market, String title, long price, String url, String condition, Instant postedAt) {
            this(market, title, price, url, condition, postedAt, false);
        }

        public String postedLabel() { return postedAt == null ? "" : (dateOnly ? DAY : KST).format(postedAt); }
    }

    record Source(Market market, State state, Instant checkedAt, List<Offer> offers, LocalDate publishedOn) {
        Source(Market market, State state, Instant checkedAt, List<Offer> offers) {
            this(market, state, checkedAt, offers, null);
        }

        public boolean ready() { return state == State.READY; }
        public String checkedLabel() {
            if (publishedOn != null) return DAY.format(publishedOn) + " 기준";
            return checkedAt == null ? "" : KST.format(checkedAt) + " 조회";
        }
    }

    record Summary(Product product, Long lowest, Integer count, Instant latest, String basis) {}

    record Snapshot(List<Source> sources, List<Offer> offers) {}

    private record Cached(Instant expiresAt, Snapshot snapshot) {}

    private final List<Product> products;
    private final UsedListingSources sources;
    private final Clock clock;
    private final ConcurrentHashMap<String, Cached> cache = new ConcurrentHashMap<>();

    UsedMarket(LocalData localData, UsedListingSources sources, Clock clock) {
        this.products = loadProducts(localData);
        this.sources = sources;
        this.clock = clock;
    }

    List<String> kinds() {
        return products.stream().map(Product::kind).distinct().toList();
    }

    Product product(String id) {
        return products.stream().filter(product -> product.id().equals(id)).findFirst().orElse(null);
    }

    List<Summary> summaries(String search, String kind) {
        var keyword = normalized(search);
        return products.stream().filter(product -> kind.isEmpty() || product.kind().equals(kind))
                .filter(product -> product.matchesSearch(keyword)).map(this::summarize).toList();
    }

    Snapshot lookup(Product product) {
        return cache.compute(product.id(), (id, previous) -> {
            if (current(previous)) return previous;
            var results = sources.load(product);
            var offers = results.stream().flatMap(source -> source.offers().stream()).toList();
            return new Cached(clock.instant().plus(CACHE_DURATION), new Snapshot(results, offers));
        }).snapshot();
    }

    private Summary summarize(Product product) {
        var snapshot = lookup(product);
        if (snapshot.sources().stream().noneMatch(Source::ready)) {
            return new Summary(product, null, null, null, "");
        }
        var offers = snapshot.offers();
        var lowest = offers.stream().min(Comparator.comparingLong(Offer::price)).orElse(null);
        var basis = snapshot.sources().stream().filter(Source::ready)
                .filter(source -> lowest == null || source.market() == lowest.market()).map(Source::checkedLabel)
                .filter(label -> !label.isEmpty()).findFirst().orElse("");
        return new Summary(product, lowest == null ? null : lowest.price(), offers.size(),
                offers.stream().map(Offer::postedAt).filter(Objects::nonNull).max(Instant::compareTo).orElse(null), basis);
    }

    private boolean current(Cached cached) {
        return cached != null && clock.instant().isBefore(cached.expiresAt());
    }

    static boolean validId(String id) {
        return id != null && PRODUCT_ID.matcher(id).matches();
    }

    static boolean validPhoto(String name) {
        return name != null && PHOTO.matcher(name).matches();
    }

    private static List<Product> loadProducts(LocalData data) {
        try {
            var configured = data.read("used-products.json", Product[].class);
            if (configured == null) return DEFAULT_PRODUCTS;
            var products = Arrays.stream(configured).filter(Objects::nonNull).filter(product -> validId(product.id())
                    && reasonable(product.name()) && reasonable(product.kind()) && reasonable(product.query())
                    && !normalized(product.query()).isEmpty()).toList();
            if (products.size() == configured.length && products.stream().map(Product::id).distinct().count() == products.size()) {
                return products.stream().map(UsedMarket::withDefaultMedia).toList();
            }
            LoggerFactory.getLogger(UsedMarket.class).warn("used-products.json의 상품 ID 또는 이름을 확인해 주세요.");
        } catch (IOException ignored) {
            LoggerFactory.getLogger(UsedMarket.class).warn("used-products.json을 읽을 수 없습니다.");
        }
        return DEFAULT_PRODUCTS;
    }

    private static Product withDefaultMedia(Product product) {
        var preset = DEFAULT_PRODUCTS.stream().filter(item -> item.id().equals(product.id())
                && normalized(item.query()).equals(normalized(product.query()))).findFirst().orElse(null);
        if (preset == null) return product;
        return new Product(product.id(), product.name(), product.kind(), product.query(), product.aliases(), product.exclude(),
                product.pricePage() == null ? preset.pricePage() : product.pricePage(),
                product.photo() == null ? preset.photo() : product.photo());
    }

    private static boolean reasonable(String value) {
        return value != null && !value.isBlank() && value.length() <= 100;
    }

    private static String normalized(String value) {
        return DealGroups.fold(value).replaceAll("[^\\p{L}\\p{N}]", "");
    }
}
