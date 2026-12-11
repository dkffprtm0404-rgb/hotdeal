package com.example.hotdeal;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
class DealPrices {

    private static final String FILE = "price-history.json";
    private static final String ARCHIVE_FILE = "/verified-past-prices.json";
    private static final Duration RECENT_PRICE_WINDOW = Duration.ofDays(30);
    private static final Duration REPOST_WINDOW = Duration.ofHours(24);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final BigDecimal NEAR_LOW = new BigDecimal("1.05");
    private static final Pattern PACK_SIZE = Pattern.compile("(?<![\\d.])([1-9]\\d{0,3})\\s*(세트|박스|봉|개|팩|통|병|캔|매)(?:\\s*(입))?");
    private static final Pattern PACK_NOTE = Pattern.compile("(?:무료배송|무배|당일출고|특가|행사|한정|세일)+$");
    private static final Pattern PACK_SEPARATOR = Pattern.compile("(?:\\d(?:kg|g|ml|l|매|입|롤)[x×*]?|[×*])$");
    private static final Pattern PACK_MULTIPLIER = Pattern.compile("(\\d(?:kg|g|ml|l|매|입|롤)?)[x×*]$");
    private static final Pattern AMBIGUOUS_PACK = Pattern.compile("[+/]|골라담기|옵션별|택\\d|택일|선택|랜덤|증정|사은품|외\\d+종");
    private static final Pattern DISCOVERY_AMBIGUITY = Pattern.compile(
            "골라담기|모음전|옵션별|선택|랜덤|택\\d|택일|중택|증정|사은품|외\\d+(?:종|개)|\\d+\\+\\d+"
                    + "|(?:black|white|gray|grey|블랙|화이트|그레이)[/,](?:black|white|gray|grey|블랙|화이트|그레이)");
    private static final Pattern MEASURED_PACK = Pattern.compile(
            "[\\p{L}][\\p{L}\\d()._-]{4,}?\\d{1,5}(?:\\.\\d{1,3})?(?:kg|ml|g|l)[x×*]?\\d{1,3}"
                    + "(?:개입|개|입|병|캔|봉|팩|통)");
    private static final Pattern NAMED_MODEL = Pattern.compile(
            "(?<![a-z\\d])[a-z]{1,5}(?:-?\\d{2,5}[a-z]{1,5}\\d{0,5}|-\\d{3,6})(?![a-z\\d])");
    private static final Pattern COLOR_OPTION = Pattern.compile(
            "[|,](?:black|white|gray|graphite|silver|blue|navy|pink|green|ivory|cream|beige|red|purple"
                    + "|white-smoke|midnight-violet|desert-gold|driftwood-sand|moonstone-blue)(?:,|$)");
    private static final Pattern COLOR_MODELS = Pattern.compile("^(?:harman:luna|bose:qc-|sony:|logitech:|samsung:smr)");
    private static final Pattern CAPACITY_MODELS = Pattern.compile("^samsung:sm[safxg]\\d");
    private static final Pattern MAC_OPTION = Pattern.compile("맥전용|맥용|맥버전|mac용|formac|macedition");
    private static final Set<String> QUOTES = Set.of("KRW", "USD", "JPY", "GBP");
    private static final URI RATES = URI.create(
            "https://api.frankfurter.dev/v2/rates?base=EUR&quotes=USD,JPY,GBP,KRW&providers=ECB");

    record Condition(String title, String market, String shipping, String currency) {}
    private record ProductCondition(String product, String currency) {}
    record Pack(String title, String unit, int count) {}
    private record PackCondition(String product, String unit, String market, String currency) {}
    private record Quote(Observation observation, BigDecimal total, Pack pack) {
        int count() {
            return pack == null ? 1 : pack.count();
        }

        BigDecimal scaledTo(Quote other) {
            return total.multiply(BigDecimal.valueOf(other.count()));
        }

        int comparePrice(Quote other) {
            return scaledTo(other).compareTo(other.scaledTo(this));
        }

        BigDecimal amount() {
            return pack == null ? total : total.divide(BigDecimal.valueOf(count()), 12, RoundingMode.HALF_UP).stripTrailingZeros();
        }

        PackPrice packPrice() {
            return pack == null ? null : new PackPrice(pack.unit(), pack.count(), total);
        }
    }
    record Observation(String postId, Condition condition, BigDecimal price, Instant postedAt, Pack pack) {}
    record Saved(List<Observation> observations, List<VerifiedPrice> verified) {}
    record VerifiedPrice(DealPost post, boolean fromOriginal) {}
    record PriceChange(BigDecimal amount, BigDecimal percent) {}
    record PackPrice(String unit, int count, BigDecimal total) {}
    record RecentPrice(BigDecimal amount, Instant postedAt, String market, PriceChange change, PackPrice pack) {}
    record Comparison(String position, String currency, BigDecimal previousLow, Instant lowestAt, int observedDays,
                      boolean matchedByProduct, boolean shippingIncluded, String lowestMarket,
                      PriceChange changeFromLowest, RecentPrice recent, BigDecimal currentAmount,
                      PackPrice currentPack, PackPrice lowestPack) {}
    record Total(String market, String currency, BigDecimal amount, boolean standard) {}
    record ArchivedPrice(String market, String currency, BigDecimal amount, Instant postedAt, String payment, String url) {}
    record Hint(Comparison history, Long estimatedWon, LocalDate exchangeDate, Total total, List<ArchivedPrice> archived) {}
    private record ArchiveOffer(DealPost post, String payment, Boolean generalPrice, String evidenceUrl) {}
    private record ArchiveKey(String product, String unit, int count) {}
    private record Archive(List<Observation> generalPrices, Map<ArchiveKey, List<ArchivedPrice>> byItem) {}
    private record VerifiedKey(String item, String currency, String unit, int count) {}
    private record VerifiedQuote(VerifiedPrice source, VerifiedKey key, Observation observation, ArchivedPrice archived) {}

    record Rates(LocalDate date, Map<String, BigDecimal> perEuro) {
        Long won(BigDecimal amount, String currency) {
            var foreign = currency.equals("EUR") ? BigDecimal.ONE : perEuro.get(currency);
            var krw = perEuro.get("KRW");
            if (currency.equals("KRW") || foreign == null || krw == null) return null;
            try {
                return amount.multiply(krw).divide(foreign, 0, RoundingMode.HALF_UP).longValueExact();
            } catch (ArithmeticException overflow) {
                return null;
            }
        }
    }

    private final LocalData data;
    private final JsonMapper mapper;
    private final Clock clock;
    private final boolean autoRefresh;
    private final List<Observation> verifiedHistory;
    private final Map<ArchiveKey, List<ArchivedPrice>> archivedByItem;
    private Map<String, Observation> observations = Map.of();
    private Map<Condition, List<Observation>> comparable = Map.of();
    private Map<ProductCondition, List<Observation>> comparableProducts = Map.of();
    private Map<PackCondition, List<Observation>> comparablePacks = Map.of();
    private Map<String, VerifiedQuote> verifiedQuotes = Map.of();
    private Map<VerifiedKey, List<VerifiedQuote>> verifiedByItem = Map.of();
    private volatile Rates rates;
    private boolean savePending;

    DealPrices(LocalData data, JsonMapper mapper, Clock clock,
               @Value("${hotdeal.auto-refresh:true}") boolean autoRefresh) {
        this.data = data;
        this.mapper = mapper;
        this.clock = clock;
        this.autoRefresh = autoRefresh;
        var archive = readArchive();
        this.verifiedHistory = archive.generalPrices();
        this.archivedByItem = archive.byItem();
        var restored = List.<Observation>of();
        try {
            var saved = data.read(FILE, Saved.class);
            if (saved != null) {
                if (saved.observations() != null) restored = saved.observations();
                if (saved.verified() != null) {
                    var now = clock.instant();
                    rememberVerified(saved.verified().stream().map(row -> verifiedQuote(row, now))
                            .filter(Objects::nonNull).toList());
                }
            }
        } catch (IOException failure) {
            LoggerFactory.getLogger(DealPrices.class).warn("저장된 핫딜 가격 이력을 읽을 수 없습니다.");
        }
        remember(trim(restored, clock.instant()));
    }

    synchronized void capture(List<DealPost> posts, Instant now) {
        var updated = new LinkedHashMap<>(observations);
        for (var post : posts) {
            var observation = observe(post);
            if (observation != null) updated.put(observation.postId(), observation);
        }
        updated = trim(updated.values(), now);
        if (!updated.equals(observations)) {
            remember(updated);
            savePending = true;
        }
        var cutoff = yearBefore(now);
        if (verifiedQuotes.values().stream().anyMatch(quote -> quote.observation().postedAt().isBefore(cutoff))) {
            rememberVerified(verifiedQuotes.values().stream()
                    .filter(quote -> !quote.observation().postedAt().isBefore(cutoff)).toList());
            savePending = true;
        }
        save();
    }

    synchronized void captureVerified(List<VerifiedPrice> found, Instant now) {
        if (!found.isEmpty()) {
            var updated = new LinkedHashMap<>(verifiedQuotes);
            for (var entry : found) {
                var quote = verifiedQuote(entry, now);
                if (quote != null) updated.put(quote.observation().postId(), quote);
            }
            if (!updated.equals(verifiedQuotes)) {
                rememberVerified(updated.values());
                savePending = true;
            }
        }
        save();
    }

    synchronized VerifiedPrice verifiedPrice(String id) {
        var quote = verifiedQuotes.get(id);
        return quote == null ? null : quote.source();
    }

    private void save() {
        if (!savePending) return;
        try {
            data.write(FILE, new Saved(List.copyOf(observations.values()),
                    verifiedQuotes.values().stream().map(VerifiedQuote::source).toList()));
            savePending = false;
        } catch (IOException failure) {
            LoggerFactory.getLogger(DealPrices.class).warn("핫딜 가격 이력을 저장하지 못했습니다.");
        }
    }

    synchronized Map<String, Hint> view(List<DealGroups.Group> groups) {
        var currentRates = rates;
        if (currentRates != null && currentRates.date().isBefore(LocalDate.now(clock).minusDays(7))) currentRates = null;
        var hints = new HashMap<String, Hint>();
        for (var group : groups) {
            for (var post : group.posts()) {
                var observed = observe(post);
                var checked = verifiedQuotes.get(post.id());
                var confirmedPast = List.<VerifiedQuote>of();
                if (checked != null && matchesVerifiedPost(post, checked.source().post())) {
                    if (observed == null) observed = checked.observation();
                    confirmedPast = verifiedByItem.getOrDefault(checked.key(), List.of()).stream()
                            .filter(quote -> isPriorOffer(checked.observation(), quote.observation())).toList();
                }
                var history = observed == null ? null : compare(observed, candidates(observed), confirmedPast);
                var total = observed == null ? null : total(observed);
                var archive = mergeArchive(archiveFor(post, observed), confirmedPast);
                Long estimate = null;
                var price = DealPost.priceKey(post.price());
                if (currentRates != null && !price.isEmpty()) {
                    var parts = price.split(":", 2);
                    estimate = currentRates.won(new BigDecimal(parts[1]), parts[0]);
                }
                if (history != null || estimate != null || total != null || !archive.isEmpty()) {
                    hints.put(post.id(), new Hint(history, estimate, estimate == null ? null : currentRates.date(), total, archive));
                }
            }
        }
        return hints;
    }

    private Archive readArchive() {
        var prices = new ArrayList<Observation>();
        var byItem = new HashMap<ArchiveKey, List<ArchivedPrice>>();
        try (var input = DealPrices.class.getResourceAsStream(ARCHIVE_FILE)) {
            if (input == null) return new Archive(List.of(), Map.of());
            var entries = mapper.readValue(input, ArchiveOffer[].class);
            if (entries == null) return new Archive(List.of(), Map.of());
            for (var record : entries) {
                if (record == null || !DealPost.valid(record.post())) continue;
                var post = record.post();
                var observed = observe(post);
                if (observed == null) continue;
                var delivered = total(observed);
                if (delivered == null) continue;
                var label = record.payment();
                if (Boolean.TRUE.equals(record.generalPrice()) && delivered.standard()
                        && (label == null || label.isBlank())) {
                    prices.add(observed);
                    label = "일반 할인가";
                }
                if (label == null || label.isBlank()) continue;
                var price = new ArchivedPrice(post.market(), delivered.currency(), delivered.amount(), post.postedAt(),
                        label, archiveSource(record));
                byItem.computeIfAbsent(archiveKey(observed), ignored -> new ArrayList<>()).add(price);
            }
            return new Archive(prices, byItem);
        } catch (IOException | JacksonException failure) {
            LoggerFactory.getLogger(DealPrices.class).warn("검증된 과거 가격을 읽을 수 없습니다.");
            return new Archive(List.of(), Map.of());
        }
    }

    private List<ArchivedPrice> archiveFor(DealPost post, Observation observation) {
        if (archivedByItem.isEmpty()) return List.of();
        var model = observation == null ? DealGroups.itemKey(post) : null;
        var key = observation == null ? (model == null ? null : new ArchiveKey(model, "", 0)) : archiveKey(observation);
        if (key == null) return List.of();
        var earliest = yearBefore(post.postedAt());
        return archivedByItem.getOrDefault(key, List.of()).stream()
                .filter(price -> !price.postedAt().isBefore(earliest) && price.postedAt().isBefore(post.postedAt()))
                .sorted(Comparator.comparing(ArchivedPrice::postedAt).reversed())
                .toList();
    }

    private static String archiveSource(ArchiveOffer record) {
        var post = record.post();
        var share = WhatDealHistory.shareUri(post).toString();
        return share.equals(record.evidenceUrl()) ? share : post.url();
    }

    private static List<ArchivedPrice> mergeArchive(List<ArchivedPrice> curated, List<VerifiedQuote> discovered) {
        if (discovered.isEmpty()) return curated;
        var links = curated.stream().map(ArchivedPrice::url).collect(Collectors.toSet());
        var combined = new ArrayList<>(curated);
        for (var quote : discovered) {
            var post = quote.source().post();
            if (!links.contains(post.url()) && !links.contains(WhatDealHistory.shareUri(post).toString())) {
                combined.add(quote.archived());
            }
        }
        return combined.stream().sorted(Comparator.comparing(ArchivedPrice::postedAt).reversed()).toList();
    }

    private static ArchiveKey archiveKey(Observation observation) {
        var title = observation.condition().title();
        var product = ProductIdentity.itemKey(title);
        if (product != null) return new ArchiveKey(product, "", 0);
        var pack = pack(observation);
        return pack == null ? new ArchiveKey(title, "", 0) : new ArchiveKey(pack.title(), pack.unit(), pack.count());
    }

    @Scheduled(initialDelay = 3_000, fixedDelay = 3_600_000)
    void refreshRates() {
        if (!autoRefresh) return;
        try {
            var response = PublicPage.read(RATES, 4096, "application/json");
            if (response.status() != 200) return;
            var fetched = parseRates(mapper.readTree(response.body()));
            if (fetched != null && !fetched.date().isAfter(LocalDate.now(clock))) rates = fetched;
        } catch (IOException | JacksonException | IllegalArgumentException ignored) {
            // Previously received reference rates remain available within their date limit.
        }
    }

    static Rates parseRates(JsonNode json) {
        if (json == null || !json.isArray()) return null;
        LocalDate date = null;
        var perEuro = new HashMap<String, BigDecimal>();
        for (var row : json) {
            var quote = row.path("quote").asText();
            if (!row.path("base").asText().equals("EUR") || !QUOTES.contains(quote) || !row.path("rate").isNumber()) continue;
            var rate = row.path("rate").decimalValue();
            if (rate.signum() <= 0) return null;
            LocalDate rowDate;
            try {
                rowDate = LocalDate.parse(row.path("date").asText());
            } catch (java.time.DateTimeException invalid) {
                return null;
            }
            if (date != null && !date.equals(rowDate)) return null;
            date = rowDate;
            if (perEuro.putIfAbsent(quote, rate) != null) return null;
        }
        return date != null && perEuro.containsKey("KRW") ? new Rates(date, Map.copyOf(perEuro)) : null;
    }

    static Observation observe(DealPost post) {
        var observation = observeForVerification(post);
        return observation == null || observation.condition().shipping().isBlank() ? null : observation;
    }

    private static Observation observeForVerification(DealPost post) {
        var key = DealGroups.matchKey(post);
        if (key == null) return null;
        var price = key.price().split(":", 2);
        var condition = new Condition(key.title(), key.market(), key.shipping(), price[0]);
        return new Observation(post.id(), condition, new BigDecimal(price[1]), post.postedAt(),
                findPack(condition.title(), Normalizer.normalize(post.title(), Normalizer.Form.NFKC)));
    }

    static boolean canVerify(DealPost post) {
        var observation = observeForVerification(post);
        return observation != null && verifiedKey(observation) != null && standardPrice(observation.condition());
    }

    static boolean matchesVerifiedPost(DealPost feed, DealPost source) {
        if (!feed.id().equals(source.id()) || !feed.postedAt().equals(source.postedAt())) return false;
        var current = observeForVerification(feed);
        var confirmed = observeForVerification(source);
        if (current == null || confirmed == null || !standardPrice(current.condition())) return false;
        var key = verifiedKey(current);
        return key != null && key.equals(verifiedKey(confirmed))
                && current.price().compareTo(confirmed.price()) == 0
                && retailerKey(current.condition().market()).equals(retailerKey(confirmed.condition().market()))
                && (current.condition().shipping().isBlank()
                        || current.condition().shipping().equals(confirmed.condition().shipping()));
    }

    static boolean hasConfirmedShipping(DealPost post) {
        var observation = observe(post);
        return observation != null && standardPrice(observation.condition()) && shippingCharge(observation.condition()) != null;
    }

    static boolean isVerifiedPrior(DealPost current, DealPost past) {
        var anchor = observeForVerification(current);
        var earlier = observeForVerification(past);
        if (anchor == null || earlier == null) return false;
        var key = verifiedKey(anchor);
        return key != null && key.equals(verifiedKey(earlier)) && isPriorOffer(anchor, earlier);
    }

    private static boolean isPriorOffer(Observation current, Observation past) {
        return !past.postId().equals(current.postId()) && past.postedAt().isBefore(current.postedAt())
                && !past.postedAt().isBefore(yearBefore(current.postedAt()))
                && (past.postedAt().isBefore(current.postedAt().minus(REPOST_WINDOW)) || !sameOffer(current, past));
    }

    private static VerifiedKey verifiedKey(Observation observation) {
        var title = observation.condition().title();
        if (DISCOVERY_AMBIGUITY.matcher(title).find()) return null;
        var item = ProductIdentity.itemKey(title);
        if (item == null) {
            boolean exactModel = NAMED_MODEL.matcher(title).find()
                    && (!(title.contains("키보드") || title.contains("keyboard")) || title.contains("축") || title.contains("switch"));
            if (!exactModel && !MEASURED_PACK.matcher(title).matches()) return null;
            item = title;
        } else {
            if ((COLOR_MODELS.matcher(item).find() || CAPACITY_MODELS.matcher(item).find())
                    && !COLOR_OPTION.matcher(item).find()) return null;
            if (CAPACITY_MODELS.matcher(item).find() && !item.contains("capacity:")) return null;
            if (item.startsWith("logitech:") && MAC_OPTION.matcher(title).find()) item += "|mac";
        }
        var pack = pack(observation);
        return new VerifiedKey(item, observation.condition().currency(), pack == null ? "" : pack.unit(),
                pack == null ? 0 : pack.count());
    }

    private static VerifiedQuote verifiedQuote(VerifiedPrice source, Instant now) {
        if (source == null || !DealPost.valid(source.post()) || source.post().postedAt().isAfter(now)
                || source.post().postedAt().isBefore(yearBefore(now))) return null;
        var post = source.post();
        var observation = observe(post);
        if (observation == null) return null;
        var key = verifiedKey(observation);
        var amount = total(observation);
        if (key == null || amount == null || !amount.standard()) return null;
        var link = source.fromOriginal() ? post.url() : WhatDealHistory.shareUri(post).toString();
        return new VerifiedQuote(source, key, observation,
                new ArchivedPrice(post.market(), amount.currency(), amount.amount(), post.postedAt(), "일반 할인가", link));
    }

    private void rememberVerified(Iterable<VerifiedQuote> history) {
        var byId = new LinkedHashMap<String, VerifiedQuote>();
        for (var quote : history) byId.put(quote.observation().postId(), quote);
        verifiedQuotes = byId;
        verifiedByItem = byId.values().stream().collect(Collectors.groupingBy(VerifiedQuote::key));
    }

    static Comparison compare(Observation current, List<Observation> history) {
        return compare(current, history, List.of());
    }

    private static Comparison compare(Observation current, List<Observation> history, List<VerifiedQuote> verified) {
        var earliest = yearBefore(current.postedAt());
        var recentSince = current.postedAt().minus(RECENT_PRICE_WINDOW);
        var repostSince = current.postedAt().minus(REPOST_WINDOW);
        var terms = current.condition();
        var pack = pack(current);
        var packKey = packCondition(terms, pack);
        var product = pack == null ? productCondition(terms) : null;
        var shipping = shippingCharge(terms);
        var comparableTotal = shipping != null && standardPrice(terms);
        var quote = new Quote(current, shipping == null ? current.price() : current.price().add(shipping), pack);
        Quote minimum = null;
        Quote latest = null;
        var days = new HashSet<LocalDate>();
        var confirmedIds = verified.isEmpty() ? Set.<String>of()
                : verified.stream().map(quoteRow -> quoteRow.observation().postId()).collect(Collectors.toSet());
        var combined = verified.isEmpty() ? history : Stream.concat(
                history.stream().filter(past -> !confirmedIds.contains(past.postId())),
                verified.stream().map(VerifiedQuote::observation)).toList();
        for (var past : combined) {
            if (past.postId().equals(current.postId())
                    || past.postedAt().isBefore(earliest) || !past.postedAt().isBefore(current.postedAt())) continue;
            var previousTerms = past.condition();
            var previousPack = pack(past);
            boolean confirmed = confirmedIds.contains(past.postId());
            if (!confirmed && (pack == null ? previousPack != null : !packKey.equals(packCondition(previousTerms, previousPack)))) continue;
            var previousShipping = shipping == null ? null : shippingCharge(previousTerms);
            var previous = new Quote(past, previousShipping == null ? past.price() : past.price().add(previousShipping), previousPack);
            if (!confirmed && !previousTerms.equals(terms)) {
                if (pack == null && (product == null || !product.equals(productCondition(previousTerms)))) continue;
                var sameMarketAndShipping = terms.market().equals(previousTerms.market())
                        && terms.shipping().equals(previousTerms.shipping());
                if ((!sameMarketAndShipping || quote.count() != previous.count())
                        && (!comparableTotal || previousShipping == null || !standardPrice(previousTerms))) continue;
            }
            if (quote.count() == previous.count() && !past.postedAt().isBefore(repostSince) && sameOffer(current, past)) continue;
            days.add(past.postedAt().atZone(KST).toLocalDate());
            var againstMinimum = minimum == null ? -1 : previous.comparePrice(minimum);
            if (againstMinimum < 0 || (againstMinimum == 0 && past.postedAt().isAfter(minimum.observation().postedAt()))) {
                minimum = previous;
            }
            if (!past.postedAt().isBefore(recentSince) && (latest == null || past.postedAt().isAfter(latest.observation().postedAt())
                    || (past.postedAt().equals(latest.observation().postedAt()) && previous.comparePrice(latest) < 0))) {
                latest = previous;
            }
        }
        if (minimum == null) return null;
        int relation = quote.comparePrice(minimum);
        var position = relation < 0 ? "LOWER" : relation == 0 ? "MATCH"
                : quote.scaledTo(minimum).compareTo(minimum.scaledTo(quote).multiply(NEAR_LOW)) <= 0 ? "NEAR" : "ABOVE";
        var recent = latest == null ? null : new RecentPrice(latest.amount(), latest.observation().postedAt(),
                latest.observation().condition().market(), change(quote, latest), latest.packPrice());
        var lowest = minimum.observation();
        return new Comparison(position, terms.currency(), minimum.amount(), lowest.postedAt(), days.size(),
                !terms.equals(lowest.condition()), shipping != null, lowest.condition().market(),
                change(quote, minimum), recent, quote.amount(), quote.packPrice(), minimum.packPrice());
    }

    private static PriceChange change(Quote current, Quote reference) {
        var base = reference.scaledTo(current);
        var scaledDifference = current.scaledTo(reference).subtract(base);
        var percent = base.signum() == 0 ? null : scaledDifference.movePointRight(2).divide(base, 1, RoundingMode.HALF_UP);
        long divisor = (long) current.count() * reference.count();
        var difference = divisor == 1 ? scaledDifference
                : scaledDifference.divide(BigDecimal.valueOf(divisor), 12, RoundingMode.HALF_UP).stripTrailingZeros();
        return new PriceChange(difference, percent);
    }

    private static boolean sameOffer(Observation current, Observation previous) {
        var currentTerms = current.condition();
        var previousTerms = previous.condition();
        return retailerKey(currentTerms.market()).equals(retailerKey(previousTerms.market()))
                && currentTerms.shipping().equals(previousTerms.shipping())
                && current.price().compareTo(previous.price()) == 0;
    }

    private static String retailerKey(String market) {
        return switch (market) {
            case "롯데온" -> "롯데on";
            case "마켓컬리" -> "컬리";
            default -> market;
        };
    }

    private static Total total(Observation observed) {
        var condition = observed.condition();
        var shipping = shippingCharge(condition);
        return shipping == null ? null : new Total(condition.market(), condition.currency(), observed.price().add(shipping),
                standardPrice(condition));
    }

    private static boolean standardPrice(Condition condition) {
        return !condition.market().contains("와우") && ProductIdentity.standardPrice(condition.title());
    }

    private static BigDecimal shippingCharge(Condition condition) {
        if (condition.shipping().equals("무료")) return BigDecimal.ZERO;
        var shipping = DealPost.priceKey(condition.shipping()).split(":", 2);
        return shipping[0].equals(condition.currency()) ? new BigDecimal(shipping[1]) : null;
    }

    private List<Observation> candidates(Observation observation) {
        var condition = observation.condition();
        var exact = comparable.getOrDefault(condition, List.of());
        var packKey = packCondition(condition, pack(observation));
        if (packKey != null) {
            return Stream.concat(exact.stream(), comparablePacks.getOrDefault(packKey, List.of()).stream()).distinct().toList();
        }
        var product = productCondition(condition);
        if (product == null) return exact;
        var otherTitles = comparableProducts.getOrDefault(product, List.of());
        return Stream.concat(exact.stream(), otherTitles.stream()).distinct().toList();
    }

    private static ProductCondition productCondition(Condition condition) {
        var product = ProductIdentity.fromTitle(condition.title());
        return product == null ? null : new ProductCondition(product, condition.currency());
    }

    private static Pack pack(Observation observation) {
        var title = observation.condition().title();
        return observation.pack() != null ? observation.pack() : findPack(title, title);
    }

    private static Pack findPack(String folded, String source) {
        if (folded == null || AMBIGUOUS_PACK.matcher(folded).find()) return null;
        var title = PACK_NOTE.matcher(folded).replaceFirst("");
        var size = PACK_SIZE.matcher(source);
        Pack found = null;
        while (size.find()) {
            if (size.start() == 0) continue;
            var before = source.charAt(size.start() - 1);
            var prefix = DealGroups.fold(source.substring(0, size.start()));
            if (!Character.isWhitespace(before) && "[,(·".indexOf(before) < 0 && !PACK_SEPARATOR.matcher(prefix).find()) continue;
            var suffix = size.group(1) + size.group(2) + (size.group(3) == null ? "" : size.group(3));
            if (!title.endsWith(suffix) || title.length() == suffix.length()) continue;
            var product = PACK_MULTIPLIER.matcher(title.substring(0, title.length() - suffix.length())).replaceFirst("$1");
            found = new Pack(product, size.group(2), Integer.parseInt(size.group(1)));
        }
        return found;
    }

    private static PackCondition packCondition(Condition condition, Pack pack) {
        if (pack == null || condition.market() == null) return null;
        var product = ProductIdentity.fromTitle(pack.title());
        if (product == null) product = ProductIdentity.fromTitle(pack.title() + "1" + pack.unit());
        return product == null
                ? new PackCondition(pack.title(), pack.unit(), retailerKey(condition.market()), condition.currency())
                : new PackCondition(product, pack.unit(), null, condition.currency());
    }

    private void remember(Map<String, Observation> updated) {
        observations = updated;
        var combined = new LinkedHashMap<>(updated);
        for (var verified : verifiedHistory) combined.putIfAbsent(verified.postId(), verified);
        comparable = combined.values().stream().collect(Collectors.groupingBy(Observation::condition));
        var byProduct = new HashMap<ProductCondition, List<Observation>>();
        var byPack = new HashMap<PackCondition, List<Observation>>();
        for (var entry : combined.values()) {
            var packKey = packCondition(entry.condition(), pack(entry));
            if (packKey != null) {
                byPack.computeIfAbsent(packKey, ignored -> new ArrayList<>()).add(entry);
                continue;
            }
            var product = productCondition(entry.condition());
            if (product != null) byProduct.computeIfAbsent(product, ignored -> new ArrayList<>()).add(entry);
        }
        comparableProducts = byProduct;
        comparablePacks = byPack;
    }

    private static Instant yearBefore(Instant time) {
        return time.atZone(KST).minusYears(1).toInstant();
    }

    private static LinkedHashMap<String, Observation> trim(Iterable<Observation> entries, Instant now) {
        var cutoff = yearBefore(now);
        var recent = new ArrayList<Observation>();
        for (var entry : entries) {
            if (entry != null && entry.postId() != null && entry.condition() != null && entry.price() != null
                    && entry.price().signum() >= 0 && entry.postedAt() != null
                    && !entry.postedAt().isBefore(cutoff) && !entry.postedAt().isAfter(now)) recent.add(entry);
        }
        recent.sort(Comparator.comparing(Observation::postedAt).reversed().thenComparing(Observation::postId));
        var trimmed = new LinkedHashMap<String, Observation>();
        recent.forEach(entry -> trimmed.putIfAbsent(entry.postId(), entry));
        return trimmed;
    }
}
