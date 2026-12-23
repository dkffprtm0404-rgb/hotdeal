package com.example.hotdeal;

import java.io.IOException;
import java.net.URI;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
class UsedMarket {
    private static final String GALAXY_Z_FLIP7 = "galaxy-z-flip7";
    private static final long REFRESH_MILLIS = 3 * 60_000;
    private static final Duration RECENT_WINDOW = Duration.ofHours(24);
    private static final Pattern PRODUCT_ID = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
    private static final Pattern PHOTO = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}\\.(?:jpg|png|webp)");
    private static final Pattern HIGH_GRADE = Pattern.compile(
            "(?:(?:미개봉|새것|새거|새상품|새제품)(?:급)?+|미사용|단순개봉|개봉만|개봉새것|최상급|최상품|상태최상|사용감없음|s{1,2}(?:등)?급)(?![이은는도가]?아[님닌니]|x)");
    private static final Set<String> HIGH_GRADE_CONDITIONS = Set.of("new", "likenew", "unopened", "unused", "sealed", "s", "ss");
    private static final Pattern PHONE_ACCESSORY = Pattern.compile("(?:케이스|필름|강화유리|충전기|스트랩)(?!포함|증정|드림|덤|서비스)");
    private static final Pattern PHONE_DETAILS = Pattern.compile("자급제|정상해지|공기계|본체|단말기|풀박스|(?:256|512)(?:g|기가)");
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M월 d일", Locale.KOREAN).withZone(SEOUL);
    private static final DateTimeFormatter KST = DateTimeFormatter.ofPattern("M월 d일 HH:mm", Locale.KOREAN)
            .withZone(SEOUL);
    static final Comparator<Offer> LATEST_FIRST = Comparator.comparing((Offer offer) -> offer.updatedAt() == null
                    && (offer.market() != Market.DAANGN || offer.postedAt() == null))
            .thenComparing(Offer::latestAt, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(Offer::dateOnly);
    private static final List<Product> DEFAULT_PRODUCTS = List.of(
            new Product("ps5-pro", "소니 플레이스테이션 5 프로", "게임기", "PS5 Pro",
                    List.of("PS5 Pro", "플스5프로", "플스프로5", "플스프로", "플레이스테이션5프로"),
                    List.of("프로야구", "거치대", "수직스탠드", "충전독", "교체커버", "30주년",
                            "박스만", "빈박스", "본체없음", "패드만", "드라이브만", "드라이브단품", "케이스만",
                            "스탠드만", "수직받침대", "정품디스크드라이브", "CFI-ZDD", "호환", "매입", "쿨링팬", "세로형케이스", "아크릴케이스"),
                    "플스5-프로", "ps5-pro.jpg",
                    new RetailPrice(1_298_000, "정가", "https://blog.ko.playstation.com/2026/03/27/20260327-ps/")),
            new Product("switch-2", "닌텐도 스위치 2", "게임기", "스위치2 본체",
                    List.of("닌텐도스위치2", "Nintendo Switch 2"), List.of("호환", "케이스만", "파우치만", "강화유리"),
                    "닌텐도-스위치2-본체", "switch-2.png",
                    new RetailPrice(758_000, "정가", "https://www.nintendo.com/kr/hardware/switch2/lineup/")),
            new Product("iphone-15-pro", "애플 아이폰 15 프로", "전자기기", "아이폰 15 프로",
                    List.of("iPhone 15 Pro"), List.of("프로맥스", "promax", "케이스", "필름", "부품용", "로즈골드"),
                    "아이폰-15-프로", "iphone-15-pro.jpg",
                    new RetailPrice(1_550_000, "128GB 출시가",
                            "https://www.apple.com/kr/newsroom/2023/09/apple-unveils-iphone-15-pro-and-iphone-15-pro-max/")),
            new Product(GALAXY_Z_FLIP7, "삼성 갤럭시 Z 플립7", "전자기기", "플립7",
                    List.of("Z Flip7", "Z7플립", "SM-F766"),
                    List.of("플립7FE", "Flip7 FE", "SM-F761", "전용케이스", "케이스만", "필름만", "박스만", "빈박스", "본체없음",
                            "호환", "부품용", "액정불량", "파손", "고장", "매입", "JBL", "제이비엘", "보드게임"),
                    "갤럭시-z플립-7", "galaxy-z-flip7.jpg", null),
            new Product("wh-1000xm6", "소니 WH-1000XM6", "전자기기", "WH-1000XM6",
                    List.of("소니 XM6"), List.of("이어패드", "쿠션", "호환", "케이스만", "파우치만", "부품용"), null, "wh-1000xm6.jpg",
                    new RetailPrice(619_000, "출시가", "https://www.sony.co.kr/handler/DisplayNewsList-Detail?noticeNo=34987")));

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

    record RetailPrice(long amount, String label, String url) {
        boolean valid() {
            if (amount <= 0 || !reasonable(label) || url == null) return false;
            try {
                var address = URI.create(url);
                return "https".equalsIgnoreCase(address.getScheme()) && address.getHost() != null
                        && address.getUserInfo() == null;
            } catch (IllegalArgumentException ignored) {
                return false;
            }
        }
    }

    record Product(String id, String name, String kind, String query, List<String> aliases, List<String> exclude,
                   String pricePage, String photo, RetailPrice retailPrice) {
        Product {
            aliases = words(aliases);
            exclude = words(exclude);
            photo = validPhoto(photo) ? photo : null;
            retailPrice = retailPrice != null && retailPrice.valid() ? retailPrice : null;
        }

        Product(String id, String name, String kind, String query, List<String> aliases, List<String> exclude) {
            this(id, name, kind, query, aliases, exclude, null, null, null);
        }

        private static List<String> words(List<String> values) {
            return values == null ? List.of() : values.stream().filter(Objects::nonNull)
                    .filter(value -> !normalized(value).isEmpty()).toList();
        }

        public boolean highGradeOnly() { return GALAXY_Z_FLIP7.equals(id); }

        boolean matchesListing(String title, String condition) {
            var name = normalized(title);
            if (name.contains("삽니다") || name.contains("구합니다") || name.contains("구매합니다") || name.contains("구해봐요")
                    || (!name.contains(normalized(query)) && aliases.stream().map(UsedMarket::normalized).noneMatch(name::contains))
                    || exclude.stream().map(UsedMarket::normalized).anyMatch(name::contains)) return false;
            if (!highGradeOnly()) return true;
            if (PHONE_ACCESSORY.matcher(name).find() && !PHONE_DETAILS.matcher(name).find()) return false;
            var grade = normalized(condition);
            return HIGH_GRADE_CONDITIONS.contains(grade) || HIGH_GRADE.matcher(grade).find() || HIGH_GRADE.matcher(name).find();
        }

        boolean matchesSearch(String text) {
            return normalized(name).contains(text) || normalized(query).contains(text)
                    || aliases.stream().map(UsedMarket::normalized).anyMatch(alias -> alias.contains(text));
        }
    }

    record Offer(Market market, String title, long price, String url, String condition, Instant postedAt, boolean dateOnly,
                 Instant updatedAt, String area) {
        Offer(Market market, String title, long price, String url, String condition, Instant postedAt) {
            this(market, title, price, url, condition, postedAt, false, null);
        }

        Offer(Market market, String title, long price, String url, String condition, Instant postedAt, boolean dateOnly) {
            this(market, title, price, url, condition, postedAt, dateOnly, null);
        }

        Offer(Market market, String title, long price, String url, String condition, Instant postedAt, boolean dateOnly,
              Instant updatedAt) {
            this(market, title, price, url, condition, postedAt, dateOnly, updatedAt, null);
        }

        Instant latestAt() { return updatedAt == null ? postedAt : updatedAt; }

        public String postedLabel() { return postedAt == null ? "" : (dateOnly ? DAY : KST).format(postedAt); }

        public String dateTime() {
            if (updatedAt != null) return updatedAt.toString();
            if (postedAt == null) return null;
            return dateOnly ? postedAt.atZone(SEOUL).toLocalDate().toString() : postedAt.toString();
        }

        public boolean postedWithinDay(Instant now) {
            return withinDay(postedAt, now);
        }

        public boolean newListing(Instant now) { return !dateOnly && postedWithinDay(now); }

        public boolean updatedWithinDay(Instant now) { return withinDay(updatedAt, now); }

        public boolean recentActivity(Instant now) {
            return updatedAt == null ? newListing(now) : updatedWithinDay(now);
        }

        private String ageLabel(Instant now) {
            if (dateOnly && postedAt != null) {
                var days = ChronoUnit.DAYS.between(postedAt.atZone(SEOUL).toLocalDate(), now.atZone(SEOUL).toLocalDate());
                if (days == 0) return "오늘";
                if (days > 0) return days + "일 전";
            }
            if (!newListing(now)) return postedLabel();
            return relativeTime(postedAt, now);
        }

        private static boolean withinDay(Instant event, Instant now) {
            return event != null && !event.isAfter(now) && !event.isBefore(now.minus(RECENT_WINDOW));
        }

        private static String relativeTime(Instant event, Instant now) {
            var elapsed = Duration.between(event, now);
            if (elapsed.toMinutes() == 0) return "방금 전";
            return elapsed.toHours() == 0 ? elapsed.toMinutes() + "분 전" : elapsed.toHours() + "시간 전";
        }

        public String latestLabel(Instant now) {
            if (updatedAt != null) {
                var time = updatedWithinDay(now) ? relativeTime(updatedAt, now) : KST.format(updatedAt);
                return time + " 갱신";
            }
            return (newListing(now) ? "새 매물 " : "최근 등록 ") + ageLabel(now);
        }

        public String detailDateLabel(Instant now) {
            if (updatedAt != null) {
                var absolute = KST.format(updatedAt);
                return updatedWithinDay(now) ? relativeTime(updatedAt, now) + " 갱신 · " + absolute : absolute + " 갱신";
            }
            var age = ageLabel(now);
            var posted = postedLabel();
            return age.equals(posted) ? posted : age + " · " + posted;
        }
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

    record SaleBenchmark(long price, int days, int count, LocalDate publishedOn) {
        public String periodLabel() { return "최근 " + days + "일 판매가"; }

        public String sampleLabel() {
            return "중고나라 판매완료 " + count + "건 · " + DAY.format(publishedOn) + " 기준";
        }

        public String differenceLabel(long ask) {
            long difference = price - ask;
            if (difference == 0) return "최근 판매가와 같아요";
            var amount = NumberFormat.getIntegerInstance(Locale.KOREA).format(Math.abs(difference));
            return "최근 판매가보다 " + amount + "원 " + (difference > 0 ? "싸요" : "비싸요");
        }
    }

    record Summary(Product product, Long lowest, Integer count, Offer latestOffer, String basis) {}

    record Snapshot(List<Source> sources, List<Offer> offers, SaleBenchmark recentSale, Source joongnaLatest,
                    ApifyUsedListings.Snapshot apify) {}

    private record CachedLive(Instant startedAt, Map<Market, Source> sources, Source joongnaLatest) {
        boolean needsJoongnaLatest() {
            var feed = sources.get(Market.JOONGNA);
            return joongnaLatest == null && (feed == null || !feed.ready());
        }
    }

    private final List<Product> products;
    private final UsedListingSources sources;
    private final ApifyUsedListings apify;
    private final Clock clock;
    private final boolean autoRefresh;
    private final boolean apifyAutoRefresh;
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private final ConcurrentHashMap<String, CachedLive> liveCache = new ConcurrentHashMap<>();

    UsedMarket(LocalData localData, UsedListingSources sources, ApifyUsedListings apify, Clock clock,
               @Value("${hotdeal.auto-refresh:true}") boolean autoRefresh,
               @Value("${hotdeal.used.apify-auto-refresh:${hotdeal.auto-refresh:true}}") boolean apifyAutoRefresh) {
        this.products = loadProducts(localData);
        this.sources = sources;
        this.apify = apify;
        this.clock = clock;
        this.autoRefresh = autoRefresh;
        this.apifyAutoRefresh = apifyAutoRefresh;
    }

    List<String> kinds() {
        return products.stream().map(Product::kind).distinct().toList();
    }

    Product product(String id) {
        return products.stream().filter(product -> product.id().equals(id)).findFirst().orElse(null);
    }

    List<Summary> summaries(String search, String kind, boolean localView) {
        var keyword = normalized(search);
        return products.stream().filter(product -> kind.isEmpty() || product.kind().equals(kind))
                .filter(product -> product.matchesSearch(keyword)).map(product -> summarize(product, localView)).toList();
    }

    Snapshot lookup(Product product, boolean localView) {
        var includeJoongna = localView && sources.hasJoongnaLatest(product);
        var cached = liveCache.get(product.id());
        if (!current(cached) || (includeJoongna && cached.needsJoongnaLatest())) {
            cached = liveCache.compute(product.id(), (id, previous) -> {
                var snapshot = current(previous) ? previous : readLive(product);
                return includeJoongna ? withJoongnaLatest(product, snapshot) : snapshot;
            });
        }
        var localJoongna = includeJoongna ? cached.joongnaLatest() : null;
        var localApify = localView && ApifyUsedListings.tracks(product) ? apify.snapshot(product) : null;
        var regionalDaangn = localView && ApifyUsedListings.tracks(product) && (apify.configured() || localApify != null);
        var live = cached.sources();
        if (localJoongna != null || localApify != null || regionalDaangn) {
            var local = new EnumMap<Market, Source>(Market.class);
            local.putAll(live);
            if (regionalDaangn) local.remove(Market.DAANGN);
            if (localJoongna != null) local.put(Market.JOONGNA, localJoongna);
            if (localApify != null) localApify.sources().forEach((market, paid) -> local.merge(market, paid,
                    (current, sample) -> current.ready() && current.checkedAt() != null && sample.checkedAt() != null
                            && current.checkedAt().isAfter(sample.checkedAt()) ? current : sample));
            live = local;
        }
        var result = sources.withPublishedPrices(product, live, regionalDaangn);
        var offers = result.sources().stream().flatMap(source -> source.offers().stream()).toList();
        return new Snapshot(result.sources(), offers, result.recentSale(),
                localJoongna != null && localJoongna.ready() ? localJoongna : null, localApify);
    }

    long refreshMillis(Product product, boolean localView) {
        var trackedRefresh = apifyAutoRefresh && localView && apify.configured() && ApifyUsedListings.tracks(product);
        return (autoRefresh && liveRefreshEnabled(product, localView)) || trackedRefresh ? REFRESH_MILLIS : 0;
    }

    private boolean liveRefreshEnabled(Product product, boolean localView) {
        return sources.liveConfigured() || (localView && sources.hasJoongnaLatest(product));
    }

    @Scheduled(initialDelay = 8_000, fixedDelay = 5 * 60_000)
    void scheduleApifyRefresh() {
        if (apifyAutoRefresh && apify.configured()) Thread.startVirtualThread(() -> apify.refreshTracked(products));
    }

    @Scheduled(initialDelay = REFRESH_MILLIS, fixedRate = REFRESH_MILLIS)
    void scheduleRefresh() {
        if (!autoRefresh) return;
        var tracked = products.stream().filter(product -> liveRefreshEnabled(product, true)).toList();
        if (tracked.isEmpty() || !refreshing.compareAndSet(false, true)) return;
        var cycleStart = clock.instant();
        Thread.startVirtualThread(() -> {
            try {
                for (var product : tracked) {
                    liveCache.compute(product.id(), (id, previous) -> {
                        var snapshot = previous != null && !previous.startedAt().isBefore(cycleStart) ? previous : readLive(product);
                        return sources.hasJoongnaLatest(product) ? withJoongnaLatest(product, snapshot) : snapshot;
                    });
                }
            } finally {
                refreshing.set(false);
            }
        });
    }

    private CachedLive readLive(Product product) {
        return new CachedLive(clock.instant(), Map.copyOf(sources.loadLive(product)), null);
    }

    private CachedLive withJoongnaLatest(Product product, CachedLive snapshot) {
        if (!snapshot.needsJoongnaLatest()) return snapshot;
        return new CachedLive(clock.instant(), snapshot.sources(), sources.loadJoongnaLatest(product));
    }

    private Summary summarize(Product product, boolean localView) {
        var snapshot = lookup(product, localView);
        if (snapshot.sources().stream().noneMatch(Source::ready)) {
            return new Summary(product, null, null, null, "");
        }
        var offers = snapshot.offers();
        var lowest = offers.stream().min(Comparator.comparingLong(Offer::price)).orElse(null);
        var basis = snapshot.sources().stream().filter(Source::ready)
                .filter(source -> lowest == null || source.market() == lowest.market()).map(Source::checkedLabel)
                .filter(label -> !label.isEmpty()).findFirst().orElse("");
        var now = clock.instant();
        var latest = offers.stream().filter(offer -> offer.latestAt() != null && !offer.latestAt().isAfter(now))
                .min(LATEST_FIRST).orElse(null);
        return new Summary(product, lowest == null ? null : lowest.price(), offers.size(), latest, basis);
    }

    private boolean current(CachedLive cached) {
        return cached != null && (autoRefresh || clock.instant().isBefore(cached.startedAt().plusMillis(REFRESH_MILLIS)));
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
                return products.stream().map(UsedMarket::withDefaultDetails).toList();
            }
            LoggerFactory.getLogger(UsedMarket.class).warn("used-products.json의 상품 ID 또는 이름을 확인해 주세요.");
        } catch (IOException ignored) {
            LoggerFactory.getLogger(UsedMarket.class).warn("used-products.json을 읽을 수 없습니다.");
        }
        return DEFAULT_PRODUCTS;
    }

    private static Product withDefaultDetails(Product product) {
        var preset = DEFAULT_PRODUCTS.stream().filter(item -> item.id().equals(product.id())
                && normalized(item.query()).equals(normalized(product.query()))).findFirst().orElse(null);
        if (preset == null) return product;
        return new Product(product.id(), product.name(), product.kind(), product.query(), product.aliases(), product.exclude(),
                product.pricePage() == null ? preset.pricePage() : product.pricePage(),
                product.photo() == null ? preset.photo() : product.photo(),
                product.retailPrice() == null ? preset.retailPrice() : product.retailPrice());
    }

    private static boolean reasonable(String value) {
        return value != null && !value.isBlank() && value.length() <= 100;
    }

    private static String normalized(String value) {
        return DealGroups.fold(value).replaceAll("[^\\p{L}\\p{N}]", "");
    }
}
