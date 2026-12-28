package com.example.hotdeal;

import java.io.IOException;
import java.net.URI;
import java.text.Normalizer;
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
import java.util.function.Function;
import java.util.regex.Pattern;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
class UsedMarket {
    private static final String GALAXY_Z_FLIP7 = "galaxy-z-flip7";
    private static final long REFRESH_MILLIS = 3 * 60_000;
    private static final long MIN_PRESET_DEVICE_PRICE = 10_000;
    private static final Duration RECENT_WINDOW = Duration.ofHours(24);
    private static final Pattern PRODUCT_ID = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
    private static final Pattern PHOTO = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}\\.(?:jpg|png|webp)");
    private static final Pattern HIGH_GRADE = Pattern.compile(
            "(?:(?:미개봉|새것|새거|새상품|새제품)(?:급)?+|미사용|단순개봉|개봉만|개봉새것|최상급|최상품|상태최상|사용감없음|s{1,2}(?:등)?급)(?![이은는도가]?아[님닌니]|x)");
    private static final Set<String> HIGH_GRADE_CONDITIONS = Set.of("new", "likenew", "unopened", "unused", "sealed", "s", "ss");
    private static final Pattern LISTING_SEPARATOR = Pattern.compile("((?<=\\d)[^\\p{L}\\p{N}]+(?=\\d))|[^\\p{L}\\p{N}]+");
    private static final Pattern EXCHANGE = Pattern.compile("<[-=]+>|[↔⇄⇆⇔]|(?:맞교환|교신)(?!불가|안|x)"
            + "|(?<!배터리)(?<!액정)(?<!리퍼)교환(?:희망|원|구|해요|합니다|하실|만|[.!?)\\]]*$)");
    private static final Pattern MISSING_DEVICE = Pattern.compile("빈박스|박스(?:만|단품)|본체(?:는|가|를)?(?:없|미포함|제외|빼고)");
    private static final Pattern DEVICE = Pattern.compile("본체(?!용|전용|호환|커버|케이스|박스|필름|거치대|스탠드|받침대|보호)");
    private static final Pattern DEVICE_DETAILS = Pattern.compile(
            "풀박|노박스|자급제|정상해지|공기계|단말기|(?<!\\d)7[01]22(?!\\d)");
    private static final Pattern BUNDLE = Pattern.compile("(?i)(?<!s)\\+|&|및");
    private static final Pattern ACCESSORY_DETAIL = Pattern.compile("포함|증정|드림|덤|서비스|부착|없음|미포함|제외");
    private static final Pattern PHONE_ACCESSORY = Pattern.compile("케이스|필름|강화유리|충전기|케이블|스트랩|렌즈커버");
    private static final Pattern CONSOLE_ACCESSORY = Pattern.compile(
            "게임(?!기)|타이틀|카트리지|프로야구|슈퍼마리오파티|스텔라블레이드|다운로드코드|sd카드"
                    + "|커버|스킨|플레이트|거치대|받침대|스탠드|충전독|충전기|케이블|쿨링팬|케이스|파우치|필름|강화유리"
                    + "|디스크드라이브|드라이브만|드라이브단품|cfizdd|패드|듀얼센스|조이콘|프로콘|컨트롤러");
    private static final Map<String, Pattern> ACCESSORIES = Map.of(
            "ps5-pro", CONSOLE_ACCESSORY, "switch-2", CONSOLE_ACCESSORY,
            "iphone-15-pro", PHONE_ACCESSORY, GALAXY_Z_FLIP7, PHONE_ACCESSORY,
            "wh-1000xm6", Pattern.compile("이어패드|쿠션|케이스|파우치|헤드밴드커버|케이블"));
    private static final Map<String, Pattern> OTHER_MODELS = Map.of(
            "ps5-pro", Pattern.compile("(?:ps5|플스5|플레이스테이션5)(?:슬림|slim)"),
            "switch-2", Pattern.compile("(?:스위치|switch)(?:oled|라이트|lite|1(?!\\d))"),
            "iphone-15-pro", Pattern.compile("(?:아이폰|iphone)(?!15(?!\\d))\\d+"),
            GALAXY_Z_FLIP7, Pattern.compile("갤럭시[as]\\d{2}|s\\d{2}(?:울트라|ultra|플러스|plus)|(?:폴드|fold)\\d|(?:플립|flip)(?!7(?!\\d))\\d+"),
            "wh-1000xm6", Pattern.compile("(?:wh1000|소니)xm(?!6(?!\\d))\\d+|wf1000xm\\d+"));
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M월 d일", Locale.KOREAN).withZone(SEOUL);
    private static final DateTimeFormatter KST = DateTimeFormatter.ofPattern("M월 d일 HH:mm", Locale.KOREAN)
            .withZone(SEOUL);
    static final Comparator<Offer> LATEST_FIRST = Comparator.comparing((Offer offer) -> offer.lastUpdateAt() == null
                    && (offer.market() != Market.DAANGN || offer.postedAt() == null))
            .thenComparing(Offer::latestAt, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(Offer::dateOnly);
    private static final List<Product> DEFAULT_PRODUCTS = List.of(
            new Product("ps5-pro", "소니 플레이스테이션 5 프로", "게임기", "PS5 Pro",
                    List.of("PS5 Pro", "플스5프로", "플스프로5", "플스프로", "플레이스테이션5프로"),
                    List.of("30주년", "호환", "매입"),
                    "플스5-프로", "ps5-pro.jpg",
                    new RetailPrice(1_298_000, "정가", "https://blog.ko.playstation.com/2026/03/27/20260327-ps/")),
            new Product("switch-2", "닌텐도 스위치 2", "게임기", "스위치2 본체",
                    List.of("닌텐도스위치2", "Nintendo Switch 2"), List.of("호환"),
                    "닌텐도-스위치2-본체", "switch-2.png",
                    new RetailPrice(758_000, "정가", "https://www.nintendo.com/kr/hardware/switch2/lineup/")),
            new Product("iphone-15-pro", "애플 아이폰 15 프로", "전자기기", "아이폰 15 프로",
                    List.of("iPhone 15 Pro"), List.of("프로맥스", "promax", "부품용", "로즈골드"),
                    "아이폰-15-프로", "iphone-15-pro.jpg",
                    new RetailPrice(1_550_000, "128GB 출시가",
                            "https://www.apple.com/kr/newsroom/2023/09/apple-unveils-iphone-15-pro-and-iphone-15-pro-max/")),
            new Product(GALAXY_Z_FLIP7, "삼성 갤럭시 Z 플립7", "전자기기", "플립7",
                    List.of("Z Flip7", "Z7플립", "SM-F766"),
                    List.of("플립7FE", "Flip7 FE", "SM-F761", "호환", "부품용", "액정불량", "파손", "고장", "매입", "JBL", "제이비엘", "보드게임"),
                    "갤럭시-z플립-7", "galaxy-z-flip7.jpg", null),
            new Product("wh-1000xm6", "소니 WH-1000XM6", "전자기기", "WH-1000XM6",
                    List.of("소니 XM6"), List.of("호환", "부품용"), null, "wh-1000xm6.jpg",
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

    enum ListingPeriod {
        ALL(null, "전체 기간", "", Offer::latestAt),
        NEW("new", "24시간 신규 등록", "등록", Offer::exactPostedAt),
        BOOSTED("boosted", "24시간 끌어올림", "끌어올림", Offer::boostedAt),
        UPDATED("24h", "24시간 이내 갱신", "갱신", Offer::lastUpdateAt);

        private final String query;
        private final String label;
        private final String event;
        private final Function<Offer, Instant> time;

        ListingPeriod(String query, String label, String event, Function<Offer, Instant> time) {
            this.query = query;
            this.label = label;
            this.event = event;
            this.time = time;
        }

        static ListingPeriod fromQuery(String query) {
            return Arrays.stream(values()).filter(period -> Objects.equals(period.query, query)).findFirst().orElse(ALL);
        }

        public String query() { return query; }
        public String label() { return label; }

        boolean includes(Offer offer, Instant now) {
            return this == ALL || Offer.withinDay(time.apply(offer), now);
        }

        Comparator<Offer> newestFirst() {
            return this == ALL ? LATEST_FIRST : Comparator.comparing(time, Comparator.reverseOrder());
        }

        String emptyMessage(List<Offer> offers) {
            if (!offers.isEmpty() && offers.stream().map(time).allMatch(Objects::isNull)) {
                return "이 목록에는 " + event + " 시각이 확인된 매물이 없어요.";
            }
            return this == BOOSTED ? "최근 24시간 안에 끌어올린 매물이 없어요."
                    : "최근 24시간 안에 " + event + "된 매물이 없어요.";
        }

        public String dateTime(Offer offer) {
            return this == ALL ? offer.dateTime() : Objects.toString(time.apply(offer), null);
        }

        public String dateLabel(Offer offer, Instant now) {
            return this == ALL || this == UPDATED ? offer.detailDateLabel(now)
                    : Offer.timedLabel(time.apply(offer), now, event);
        }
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
            if (!matchesItemTitle(title)) return false;
            if (!highGradeOnly()) return true;
            var grade = condition == null ? "" : normalized(condition);
            return HIGH_GRADE_CONDITIONS.contains(grade) || HIGH_GRADE.matcher(grade).find()
                    || HIGH_GRADE.matcher(listingKey(title).replace(" ", "")).find();
        }

        boolean matchesItemTitle(String title) {
            var key = listingKey(title);
            var name = key.replace(" ", "");
            if (name.contains("삽니다") || name.contains("구합니다") || name.contains("구매합니다") || name.contains("구해봐요")
                    || !mentionsModel(key) || EXCHANGE.matcher(DealGroups.fold(title)).find()
                    || exclude.stream().map(UsedMarket::normalized).anyMatch(name::contains)) return false;
            var otherModel = OTHER_MODELS.get(id);
            var accessory = ACCESSORIES.get(id);
            if (otherModel != null && otherModel.matcher(key).find()) return false;
            return accessory == null || (!MISSING_DEVICE.matcher(name).find() && !accessoryOnly(title, name, accessory));
        }

        boolean matchesOffer(Offer offer) {
            // A nominal asking price is not useful for comparing the preset devices.
            return offer.title() != null && (!ACCESSORIES.containsKey(id) || offer.price() >= MIN_PRESET_DEVICE_PRICE)
                    && matchesListing(offer.title(), offer.condition());
        }

        private boolean mentionsModel(String key) {
            return containsModel(key, listingKey(query))
                    || aliases.stream().map(UsedMarket::listingKey).anyMatch(alias -> containsModel(key, alias));
        }

        private boolean accessoryOnly(String title, String name, Pattern accessory) {
            var item = accessory.matcher(name);
            if (!item.find() || DEVICE.matcher(name).find()
                    || DEVICE_DETAILS.matcher(name).region(0, item.start()).find()
                    || ACCESSORY_DETAIL.matcher(name).region(item.end(), name.length()).lookingAt()) return false;

            var bundle = BUNDLE.matcher(title);
            if (!bundle.find()) return true;
            var mainItem = listingKey(title.substring(0, bundle.start()));
            return !mentionsModel(mainItem) || accessory.matcher(mainItem).find();
        }

        boolean matchesSearch(String text) {
            return normalized(name).contains(text) || normalized(query).contains(text)
                    || aliases.stream().map(UsedMarket::normalized).anyMatch(alias -> alias.contains(text));
        }
    }

    record Offer(Market market, String title, long price, String url, String condition, Instant postedAt, boolean dateOnly,
                 Instant updatedAt, String area, Instant boostedAt) {
        Offer {
            if (boostedAt != null && postedAt != null && !boostedAt.isAfter(postedAt)) boostedAt = null;
        }

        Offer(Market market, String title, long price, String url, String condition, Instant postedAt) {
            this(market, title, price, url, condition, postedAt, false, null);
        }

        Offer(Market market, String title, long price, String url, String condition, Instant postedAt, boolean dateOnly) {
            this(market, title, price, url, condition, postedAt, dateOnly, null);
        }

        Offer(Market market, String title, long price, String url, String condition, Instant postedAt, boolean dateOnly,
              Instant updatedAt) {
            this(market, title, price, url, condition, postedAt, dateOnly, updatedAt, null, null);
        }

        Instant exactPostedAt() { return dateOnly ? null : postedAt; }

        Instant lastUpdateAt() {
            return boostedAt != null && (updatedAt == null || boostedAt.isAfter(updatedAt)) ? boostedAt : updatedAt;
        }

        Instant latestAt() {
            var lastUpdate = lastUpdateAt();
            return lastUpdate == null ? postedAt : lastUpdate;
        }

        public String postedLabel() { return postedAt == null ? "" : (dateOnly ? DAY : KST).format(postedAt); }

        public String dateTime() {
            var lastUpdate = lastUpdateAt();
            if (lastUpdate != null) return lastUpdate.toString();
            if (postedAt == null) return null;
            return dateOnly ? postedAt.atZone(SEOUL).toLocalDate().toString() : postedAt.toString();
        }

        public boolean postedWithinDay(Instant now) {
            return withinDay(postedAt, now);
        }

        public boolean newListing(Instant now) { return withinDay(exactPostedAt(), now); }

        public boolean updatedWithinDay(Instant now) { return withinDay(lastUpdateAt(), now); }

        public boolean recentActivity(Instant now) {
            return newListing(now) || updatedWithinDay(now);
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
            var lastUpdate = lastUpdateAt();
            if (lastUpdate != null) {
                var time = withinDay(lastUpdate, now) ? relativeTime(lastUpdate, now) : KST.format(lastUpdate);
                return time + " " + updateLabel(lastUpdate);
            }
            return (newListing(now) ? "새 매물 " : "최근 등록 ") + ageLabel(now);
        }

        public String detailDateLabel(Instant now) {
            var lastUpdate = lastUpdateAt();
            if (lastUpdate != null) return timedLabel(lastUpdate, now, updateLabel(lastUpdate));
            var age = ageLabel(now);
            var posted = postedLabel();
            return age.equals(posted) ? posted : age + " · " + posted;
        }

        private String updateLabel(Instant lastUpdate) {
            return lastUpdate.equals(boostedAt) ? "끌어올림" : "갱신";
        }

        private static String timedLabel(Instant time, Instant now, String label) {
            var absolute = KST.format(time);
            return withinDay(time, now) ? relativeTime(time, now) + " " + label + " · " + absolute : absolute + " " + label;
        }
    }

    record Source(Market market, State state, Instant checkedAt, List<Offer> offers, LocalDate publishedOn) {
        Source(Market market, State state, Instant checkedAt, List<Offer> offers) {
            this(market, state, checkedAt, offers, null);
        }

        public boolean ready() { return state == State.READY; }

        Source matching(Product product) {
            var matching = offers.stream().filter(product::matchesOffer).toList();
            return matching.size() == offers.size() ? this : new Source(market, state, checkedAt, matching, publishedOn);
        }

        public String checkedLabel() {
            if (publishedOn != null) return DAY.format(publishedOn) + " 기준";
            return checkedAt == null ? "" : KST.format(checkedAt) + " 조회";
        }

        public String lastLookupLabel() {
            if (publishedOn != null) return checkedLabel() + " 공개 표본";
            if (checkedAt != null) return checkedLabel();
            return state == State.UNAVAILABLE ? "조회 실패" : "조회 기록 없음";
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
        this.products.forEach(apify::seedListingHistory);
    }

    List<String> kinds() {
        return products.stream().map(Product::kind).distinct().toList();
    }

    List<Product> products() {
        return products;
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
        // Saved source results can predate the current title rules.
        var matchingSources = result.sources().stream().map(source -> source.matching(product)).toList();
        var offers = matchingSources.stream().flatMap(source -> source.offers().stream()).toList();
        return new Snapshot(matchingSources, offers, result.recentSale(),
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

    private static String listingKey(String title) {
        var folded = Normalizer.normalize(title, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        // Keep separate numbers apart, e.g. Switch 21 versus Switch 2 2026.
        return LISTING_SEPARATOR.matcher(folded).replaceAll(separator -> separator.group(1) == null ? "" : " ");
    }

    private static boolean containsModel(String title, String model) {
        if (model.isEmpty()) return false;
        var endsWithNumber = Character.isDigit(model.charAt(model.length() - 1));
        for (int offset = title.indexOf(model); offset >= 0; offset = title.indexOf(model, offset + 1)) {
            var end = offset + model.length();
            if (!endsWithNumber || end == title.length() || !Character.isDigit(title.charAt(end))) return true;
        }
        return false;
    }
}
