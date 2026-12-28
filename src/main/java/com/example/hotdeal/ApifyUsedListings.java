package com.example.hotdeal;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.example.hotdeal.UsedMarket.Market;
import com.example.hotdeal.UsedMarket.Offer;
import com.example.hotdeal.UsedMarket.Product;
import com.example.hotdeal.UsedMarket.Source;
import com.example.hotdeal.UsedMarket.State;

@Component
class ApifyUsedListings {
    private static final Set<String> TRACKED_PRODUCTS = Set.of("ps5-pro", "galaxy-z-flip7", "iphone-15-pro", "wh-1000xm6", "switch-2");
    private static final int MANUAL_ACTOR_LIMIT = 25;
    private static final int DAILY_ACTOR_LIMIT = 50;
    private static final Duration REFRESH_INTERVAL = Duration.ofMinutes(2);
    private static final int MAX_RESPONSE_BYTES = 128 * 1024;
    private static final Map<Market, String> ACTORS = Map.of(
            Market.BUNJANG, "accountable_eel~bunjang-listing-lookup",
            Market.JOONGNA, "accountable_eel~joonggonara-listing-lookup");
    private static final String DATASET_FIELDS = "query,status,listingStatus,availability,title,url,price,currency,postedAt,updatedAt,boostedAt,region";
    static final String REFRESH_LIMIT_USD = ApifyBudget.usd(MANUAL_ACTOR_LIMIT * ACTORS.size());

    enum RefreshResult { UPDATED, NOT_DUE, LIMIT_REACHED, UNAVAILABLE }

    private record Region(String id, String name) {
        String label() {
            return switch (id) {
                case "1559", "1566" -> "일산 " + name;
                case "231" -> "마포 " + name;
                default -> name;
            };
        }
    }

    private record Search(Market market, Region region, int limit) {}

    record Snapshot(Instant checkedAt, String regionId, String regionName, Map<Market, Source> sources, Set<Market> failed,
                    Boolean daangnPublic) {
        Snapshot {
            sources = Map.copyOf(sources);
            failed = Set.copyOf(failed);
        }

        public String failedMarkets() {
            return Arrays.stream(Market.values()).filter(failed::contains).map(Market::label).collect(Collectors.joining("·"));
        }

        public boolean hasDaangn() { return sources.containsKey(Market.DAANGN); }
        public boolean hasApify() { return sources.keySet().stream().anyMatch(ACTORS::containsKey); }
    }

    @FunctionalInterface
    interface Runner {
        PublicPage.Response run(URI url, String authorization, String input) throws IOException;
    }

    private final JsonMapper mapper;
    private final LocalData localData;
    private final Clock clock;
    private final String token;
    private final String regionId;
    private final String regionName;
    private final List<Region> regions;
    private final Runner runner;
    private final DaangnUsedListings daangn;
    private final ApifyBudget budget;
    private final UsedListingHistory listingHistory;
    private final Map<String, Snapshot> snapshots = new ConcurrentHashMap<>();

    @Autowired
    ApifyUsedListings(JsonMapper mapper, LocalData localData, Clock clock,
                     Environment environment,
                     @Value("${hotdeal.used.apify-region-id:1559,1566,231}") String regionId,
                     @Value("${hotdeal.used.apify-region-name:장항2동,주엽1동,합정동}") String regionName) {
        this(mapper, localData, clock, configuredToken(environment), regionId, regionName, (url, authorization, input) ->
                PublicPage.post(url, MAX_RESPONSE_BYTES, "application/json; charset=utf-8", authorization, input, 55_000),
                DaangnBrowserPage.localReader());
    }

    ApifyUsedListings(JsonMapper mapper, LocalData localData, Clock clock, String token, String regionId, String regionName,
                     Runner runner, DaangnUsedListings.Reader daangnReader) {
        this.mapper = mapper;
        this.localData = localData;
        this.clock = clock;
        this.token = token.strip();
        this.regions = readRegions(regionId, regionName);
        this.regionId = regions.stream().map(Region::id).collect(Collectors.joining(","));
        this.regionName = regions.stream().map(Region::label).collect(Collectors.joining("·"));
        this.runner = runner;
        this.daangn = new DaangnUsedListings(mapper, daangnReader);
        this.budget = new ApifyBudget(localData, clock);
        this.listingHistory = new UsedListingHistory(localData);
        for (var id : TRACKED_PRODUCTS) {
            var snapshot = readSnapshot(id);
            if (snapshot != null) snapshots.put(id, snapshot);
        }
    }

    private static List<Region> readRegions(String regionIds, String regionNames) {
        var ids = regionIds.split(",", -1);
        var names = regionNames.split(",", -1);
        if (ids.length != names.length) return List.of();
        var regions = new LinkedHashMap<String, Region>();
        for (int i = 0; i < ids.length; i++) {
            var id = ids[i].strip();
            var name = names[i].strip();
            if (!id.matches("[0-9]{1,8}") || name.isEmpty() || name.length() > 40) return List.of();
            regions.putIfAbsent(id, new Region(id, name));
        }
        return List.copyOf(regions.values());
    }

    private static String configuredToken(Environment environment) {
        var override = environment.getProperty("hotdeal.used.apify-token");
        if (override != null) return override;
        var token = environment.getProperty("APIFY_TOKEN", "");
        if (!token.isBlank() || !System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) return token;
        // A running IDE can launch Java with an environment from before the user set APIFY_TOKEN.
        var systemRoot = System.getenv("SystemRoot");
        if (systemRoot == null || systemRoot.isBlank()) return "";
        try {
            var registry = Path.of(systemRoot, "System32", "reg.exe").toString();
            var process = new ProcessBuilder(registry, "query", "HKCU\\Environment", "/v", "APIFY_TOKEN")
                    .redirectErrorStream(true).start();
            try (var output = process.getInputStream()) {
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    return "";
                }
                if (process.exitValue() != 0) return "";
                return new String(output.readNBytes(4_096), StandardCharsets.UTF_8).lines()
                        .map(line -> line.strip().split("\\s+", 3))
                        .filter(parts -> parts.length == 3 && "APIFY_TOKEN".equalsIgnoreCase(parts[0]) && "REG_SZ".equals(parts[1]))
                        .map(parts -> parts[2].strip()).findFirst().orElse("");
            }
        } catch (IOException ignored) {
            return "";
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            return "";
        }
    }

    static boolean tracks(Product product) {
        return TRACKED_PRODUCTS.contains(product.id());
    }

    boolean configured() { return !token.isBlank(); }

    boolean supports(Product product) {
        return product.highGradeOnly() && configured();
    }

    String regionName() { return regionName; }

    Map<String, String> daangnSearchPages(Product product) {
        var pages = new LinkedHashMap<String, String>();
        for (var region : regions) {
            pages.put(region.label(), DaangnUsedListings.searchAddress(region.id(), region.name(), product.query()).toString());
        }
        return pages;
    }

    Snapshot snapshot(Product product) { return snapshots.get(product.id()); }

    void seedListingHistory(Product product) {
        var saved = snapshot(product);
        if (saved != null) observeDaangn(product, saved);
    }

    List<UsedListingHistory.Trend> listingTrends(List<Product> products, Instant now) {
        var area = regionId + ":" + regionName;
        return products.stream().map(product -> listingHistory.trend(product, area, now)).filter(Objects::nonNull)
                .sorted(Comparator.comparingDouble(UsedListingHistory.Trend::increase)
                        .thenComparingInt(UsedListingHistory.Trend::count).reversed())
                .toList();
    }

    ApifyBudget.Balance balance() { return budget.remaining(); }

    synchronized RefreshResult refresh(Product product) {
        if (!supports(product)) return RefreshResult.UNAVAILABLE;
        var previous = snapshot(product);
        if (previous != null && clock.instant().isBefore(previous.checkedAt().plus(REFRESH_INTERVAL))) return RefreshResult.NOT_DUE;
        return refresh(List.of(product), false, false);
    }

    synchronized RefreshResult refreshTracked(List<Product> catalog) {
        if (!configured()) return RefreshResult.UNAVAILABLE;
        var tracked = catalog.stream().filter(ApifyUsedListings::tracks).toList();
        if (tracked.isEmpty()) return RefreshResult.UNAVAILABLE;
        var result = refresh(tracked, true, false);
        if ((result == RefreshResult.NOT_DUE || result == RefreshResult.LIMIT_REACHED) && !regions.isEmpty()) {
            return refresh(tracked, false, true);
        }
        return result;
    }

    private RefreshResult refresh(List<Product> products, boolean automatic, boolean daangnOnly) {
        boolean scheduled = automatic || daangnOnly;
        var actorLimit = scheduled ? DAILY_ACTOR_LIMIT : MANUAL_ACTOR_LIMIT;
        var requests = new ArrayList<Search>();
        if (!daangnOnly) {
            requests.add(new Search(Market.BUNJANG, null, actorLimit));
            requests.add(new Search(Market.JOONGNA, null, actorLimit));
        }
        for (var region : regions) {
            requests.add(new Search(Market.DAANGN, region, 0));
        }
        if (requests.isEmpty()) return RefreshResult.UNAVAILABLE;
        var area = scheduled && !regions.isEmpty() ? "daangn-browser:" + regionId + ":" + regionName : null;
        var reserve = budget.reserve(requests.stream().mapToInt(Search::limit).sum(), automatic, area);
        if (reserve != ApifyBudget.Reservation.APPROVED) return switch (reserve) {
            case NOT_DUE -> RefreshResult.NOT_DUE;
            case LIMIT_REACHED -> RefreshResult.LIMIT_REACHED;
            default -> RefreshResult.UNAVAILABLE;
        };
        var searches = new LinkedHashMap<Product, List<String>>();
        for (var product : products) {
            var query = product.query();
            searches.put(product, product.highGradeOnly()
                    ? List.of(query + " S급", query + " 미개봉", query) : List.of(query));
        }
        var terms = searches.values().stream().flatMap(List::stream).distinct().toList();
        var results = new EnumMap<Market, List<JsonNode>>(Market.class);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = new LinkedHashMap<Search, CompletableFuture<JsonNode>>();
            for (var request : requests) pending.put(request,
                    CompletableFuture.supplyAsync(() -> load(request, terms, scheduled), executor));
            pending.forEach((request, task) -> results.computeIfAbsent(request.market(), ignored -> new ArrayList<>()).add(task.join()));
        }
        var checkedAt = clock.instant();
        searches.forEach((product, productTerms) -> save(product, productTerms, results, checkedAt, products.size() > 1));
        return RefreshResult.UPDATED;
    }

    private void save(Product product, List<String> terms, Map<Market, List<JsonNode>> results, Instant checkedAt, boolean batch) {
        var previous = snapshot(product);
        var sources = new EnumMap<Market, Source>(Market.class);
        var failed = EnumSet.noneOf(Market.class);
        if (previous != null) {
            sources.putAll(previous.sources());
            failed.addAll(previous.failed());
            if (!sameArea(previous)) sources.remove(Market.DAANGN);
        }
        results.forEach((market, responses) -> {
            var matches = mapper.createArrayNode();
            boolean incomplete = false;
            for (var rows : responses) {
                if (rows == null || !rows.isArray()) {
                    incomplete = true;
                    continue;
                }
                for (var row : rows) {
                    if (batch && !terms.contains(row.path("query").asText())) continue;
                    if ("ERROR".equals(row.path("status").asText())) incomplete = true;
                    matches.add(row);
                }
            }
            var source = parse(market, product, checkedAt, matches);
            if (source.ready()) sources.put(market, source);
            if (!source.ready() || incomplete) failed.add(market);
            else failed.remove(market);
        });
        var snapshot = new Snapshot(checkedAt, regionId, regionName, sources, failed, true);
        snapshots.put(product.id(), snapshot);
        try {
            localData.write(cacheFile(product.id()), snapshot);
        } catch (IOException ignored) {
            LoggerFactory.getLogger(ApifyUsedListings.class).warn("Apify 중고 매물 조회 결과를 저장하지 못했습니다.");
        }
        if (results.containsKey(Market.DAANGN)) observeDaangn(product, snapshot);
    }

    private void observeDaangn(Product product, Snapshot snapshot) {
        if (snapshot.failed().contains(Market.DAANGN)) return;
        listingHistory.observe(product, regionId + ":" + regionName, snapshot.sources().get(Market.DAANGN), clock.instant());
    }

    private static String cacheFile(String id) { return "used-apify-" + ("galaxy-z-flip7".equals(id) ? "flip7" : id) + ".json"; }

    private Snapshot readSnapshot(String id) {
        try {
            var saved = localData.read(cacheFile(id), Snapshot.class);
            if (saved == null || saved.checkedAt() == null || saved.checkedAt().isAfter(clock.instant())) return null;
            var regional = saved.sources().get(Market.DAANGN);
            if (regional == null) return saved;
            var sources = new EnumMap<Market, Source>(Market.class);
            sources.putAll(saved.sources());
            if (sameArea(saved)) {
                var offers = regional.offers().stream().map(ApifyUsedListings::restoreDaangnBoost).toList();
                sources.put(Market.DAANGN, new Source(regional.market(), regional.state(), regional.checkedAt(), offers,
                        regional.publishedOn()));
            } else {
                sources.remove(Market.DAANGN);
            }
            return new Snapshot(saved.checkedAt(), saved.regionId(), saved.regionName(), sources, saved.failed(), saved.daangnPublic());
        } catch (IOException ignored) {
            LoggerFactory.getLogger(ApifyUsedListings.class).warn("Apify 중고 매물 조회 결과를 읽지 못했습니다.");
            return null;
        }
    }

    private static Offer restoreDaangnBoost(Offer offer) {
        // Older public Daangn snapshots stored boostedAt as updatedAt.
        if (offer.boostedAt() != null || offer.updatedAt() == null) return offer;
        return new Offer(offer.market(), offer.title(), offer.price(), offer.url(), offer.condition(), offer.postedAt(),
                offer.dateOnly(), offer.updatedAt(), offer.area(), offer.updatedAt());
    }

    private boolean sameArea(Snapshot snapshot) {
        return Boolean.TRUE.equals(snapshot.daangnPublic()) && regionId.equals(snapshot.regionId()) && regionName.equals(snapshot.regionName());
    }

    private JsonNode load(Search request, List<String> terms, boolean scheduled) {
        var region = request.region();
        if (region != null) return daangn.search(region.id(), region.name(), terms);
        try {
            var input = new LinkedHashMap<String, Object>();
            input.put("searches", terms);
            input.put("sortBy", "newest");
            input.put("maxListingsPerSearch", scheduled ? 3 : 4);
            input.put("maxResults", scheduled ? terms.size() * 3 : 10);
            input.put("maxConcurrency", scheduled ? 2 : 1);
            var address = URI.create("https://api.apify.com/v2/acts/" + ACTORS.get(request.market()) + "/run-sync-get-dataset-items"
                    + "?memory=1024&timeout=45&restartOnError=false&forcePermissionLevel=LIMITED_PERMISSIONS"
                    + "&maxTotalChargeUsd=" + ApifyBudget.usd(request.limit()) + "&limit=" + (scheduled ? 32 : 15)
                    + "&fields=" + DATASET_FIELDS);
            var response = runner.run(address, "Bearer " + token, mapper.writeValueAsString(input));
            if (response.status() == 200 || response.status() == 201) {
                return mapper.readTree(response.body());
            }
        } catch (IOException | JacksonException | IllegalArgumentException ignored) {
            // Keep the last successful results if the Actor is temporarily unavailable.
        }
        return null;
    }

    static Source parse(Market market, Product product, Instant checkedAt, JsonNode rows) {
        if (rows == null || !rows.isArray()) return unavailable(market);
        var offers = new LinkedHashMap<String, Offer>();
        boolean searched = false;
        boolean queryFailed = false;
        for (var row : rows) {
            var status = row.path("status").asText();
            if ("NOT_FOUND".equals(status)) {
                searched = true;
                continue;
            }
            if (!"OK".equals(status)) {
                queryFailed = true;
                continue;
            }
            searched = true;
            var listingStatus = market == Market.DAANGN ? "Ongoing" : "for_sale";
            if (!listingStatus.equalsIgnoreCase(row.path("listingStatus").asText())
                    || !"available".equals(row.path("availability").asText())
                    || !"KRW".equals(row.path("currency").asText("KRW"))) continue;
            var title = row.path("title").asText().strip();
            var price = UsedListingSources.positiveInteger(row.path("price"));
            var url = UsedListingSources.listingUrl(market, row.path("url").asText());
            if (url == null || price == 0 || title.isEmpty() || title.length() > 300) continue;
            var condition = "";
            if (market == Market.DAANGN && product.highGradeOnly()) {
                condition = DaangnUsedListings.declaredGrade(title, row.path("condition").asText());
                if (condition.isEmpty()) continue;
            }
            if (!product.matchesListing(title, condition)) continue;
            var time = UsedListingSources.timestampAtOrBefore(row.path("postedAt"), checkedAt);
            // The Bunjang and Joongna Actors return the marketplace's latest activity in postedAt.
            var postedAt = market == Market.DAANGN ? time : null;
            var boostedAt = UsedListingSources.timestampAtOrBefore(row.path("boostedAt"), checkedAt);
            var updatedAt = market == Market.DAANGN ? boostedAt
                    : UsedListingSources.timestampAtOrBefore(row.path("updatedAt"), checkedAt);
            if (updatedAt == null && market != Market.DAANGN) updatedAt = time;
            if (postedAt != null && updatedAt != null && !updatedAt.isAfter(postedAt)) updatedAt = null;
            var area = market == Market.DAANGN ? row.path("region").asText("").strip() : "";
            offers.putIfAbsent(url, new Offer(market, title, price, url, condition, postedAt, false, updatedAt,
                    area.isEmpty() || area.length() > 80 ? null : area, boostedAt));
        }
        return searched && (!queryFailed || !offers.isEmpty())
                ? new Source(market, State.READY, checkedAt, List.copyOf(offers.values())) : unavailable(market);
    }

    private static Source unavailable(Market market) {
        return new Source(market, State.UNAVAILABLE, null, List.of());
    }
}
