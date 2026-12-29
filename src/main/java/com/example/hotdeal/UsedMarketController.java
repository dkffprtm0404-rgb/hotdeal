package com.example.hotdeal;

import static com.example.hotdeal.UsedMarket.LATEST_FIRST;

import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.example.hotdeal.UsedMarket.ListingPeriod;
import com.example.hotdeal.UsedMarket.Market;
import com.example.hotdeal.UsedMarket.Offer;
import com.example.hotdeal.UsedMarket.Source;
import com.example.hotdeal.UsedMarket.State;
import com.example.hotdeal.UsedMarket.Summary;

@Controller
class UsedMarketController {
    private static final DateTimeFormatter DEAL_CHECK_TIME = DateTimeFormatter.ofPattern("M월 d일 HH:mm")
            .withZone(UsedMarket.SEOUL);
    private static final Comparator<Summary> RECENT_PRODUCT = Comparator.comparing(Summary::latestOffer,
            Comparator.nullsLast(LATEST_FIRST));
    private static final Comparator<Summary> CHEAP_PRODUCT = Comparator.comparing(Summary::lowest,
            Comparator.nullsLast(Comparator.naturalOrder()));

    record DealTrendCard(UsedDealTrends.Trend trend, Map<Market, String> searchPages) {
        public String defaultSearch() { return searchPages.get(Market.JOONGNA); }
    }

    private final UsedMarket used;
    private final ApifyUsedListings apify;
    private final RadarService radar;
    private final Clock clock;

    UsedMarketController(UsedMarket used, ApifyUsedListings apify, RadarService radar, Clock clock) {
        this.used = used;
        this.apify = apify;
        this.radar = radar;
        this.clock = clock;
    }

    @GetMapping("/used")
    String catalog(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String kind,
                   @RequestParam(defaultValue = "latest") String sort,
                   @RequestParam(defaultValue = "photos") String view,
                   @RequestAttribute(name = LoopbackFilter.PUBLIC_VIEW, required = false) Boolean publicView, Model model) {
        var trimmed = q.strip();
        var search = trimmed.substring(0, Math.min(trimmed.length(), 100));
        var kinds = used.kinds();
        var selected = kinds.contains(kind) ? kind : "";
        model.addAttribute("search", search);
        model.addAttribute("kind", selected);
        model.addAttribute("kinds", kinds);
        model.addAttribute("catalogView", "compare".equals(view) ? "compare" : "photos");
        var byPrice = "price".equals(sort);
        model.addAttribute("sort", byPrice ? "price" : "latest");
        var localView = !Boolean.TRUE.equals(publicView);
        var products = used.summaries(search, selected, localView).stream()
                .sorted(byPrice ? CHEAP_PRODUCT : RECENT_PRODUCT).toList();
        var now = clock.instant();
        model.addAttribute("products", products);
        model.addAttribute("now", now);
        var feed = radar.status();
        var trends = UsedDealTrends.find(feed.deals(), used.products(), now);
        model.addAttribute("dealTrendRows", trends.stream().map(UsedMarketController::dealTrendCard).toList());
        model.addAttribute("dealCheckedAt", feed.checkedAt());
        model.addAttribute("dealCheckedLabel", feed.checkedAt() == null ? "" : DEAL_CHECK_TIME.format(feed.checkedAt()));
        if (localView) {
            var tracked = products.stream().map(Summary::product).filter(ApifyUsedListings::tracks).toList();
            if (!tracked.isEmpty()) model.addAttribute("listingTrends", apify.listingTrends(tracked, now));
        }
        return "used";
    }

    private static DealTrendCard dealTrendCard(UsedDealTrends.Trend trend) {
        var searchPages = new EnumMap<Market, String>(Market.class);
        for (var market : Market.values()) {
            var url = trend.product() == null ? UsedListingSources.searchPage(market, trend.name())
                    : UsedListingSources.searchPage(market, trend.product());
            searchPages.put(market, url);
        }
        return new DealTrendCard(trend, searchPages);
    }

    @GetMapping("/used/{id}")
    String detail(@PathVariable String id, @RequestParam(defaultValue = "") String market,
                  @RequestParam(defaultValue = "latest") String sort, @RequestParam(defaultValue = "") String period,
                  @RequestAttribute(name = LoopbackFilter.PUBLIC_VIEW, required = false) Boolean publicView, Model model) {
        var product = used.product(id);
        if (product == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var localView = !Boolean.TRUE.equals(publicView);
        var snapshot = used.lookup(product, localView);
        var sources = snapshot.sources();
        var selected = sources.stream().filter(source -> source.market().key().equals(market)).findFirst().orElse(null);
        var daangnSearchPages = localView && ApifyUsedListings.tracks(product) ? apify.daangnSearchPages(product) : Map.of();
        var visibleSources = selected == null ? sources : List.of(selected);
        var cheapestFirst = "price".equals(sort);
        var listingPeriod = ListingPeriod.fromQuery(period);
        var latestFirst = listingPeriod.newestFirst();
        var now = clock.instant();
        var inPeriod = snapshot.offers().stream().filter(offer -> listingPeriod.includes(offer, now)).toList();
        var visible = inPeriod.stream().filter(offer -> selected == null || selected.market() == offer.market())
                .sorted(cheapestFirst ? Comparator.comparingLong(Offer::price).thenComparing(latestFirst) : latestFirst).toList();
        var emptyMessage = "아직 공개 시세에서 이 상품의 매물을 확인하지 못했어요.";
        if (visibleSources.stream().anyMatch(Source::ready)) {
            if (listingPeriod != ListingPeriod.ALL) {
                var sourceOffers = visibleSources.stream().flatMap(source -> source.offers().stream()).toList();
                emptyMessage = listingPeriod.emptyMessage(sourceOffers);
            } else if (product.highGradeOnly()) {
                emptyMessage = "확인한 목록에 S급·미개봉급 매물이 없어요.";
            } else {
                emptyMessage = selected == null ? "확인한 목록에 판매 중인 매물이 없어요." : "확인한 목록에 해당 장터의 매물이 없어요.";
            }
        } else if (visibleSources.stream().anyMatch(source -> source.state() == State.UNAVAILABLE)) {
            emptyMessage = "지금은 매물을 조회할 수 없어요.";
        }
        if (selected != null && selected.market() == Market.DAANGN && listingPeriod == ListingPeriod.ALL && !daangnSearchPages.isEmpty()) {
            emptyMessage = "자동 조회에서 매물을 확인하지 못했어요. 동네별 당근 검색에서 확인할 수 있어요.";
        }

        model.addAttribute("product", product);
        model.addAttribute("sources", sources);
        model.addAttribute("market", selected == null ? "" : selected.market().key());
        model.addAttribute("period", listingPeriod.query());
        model.addAttribute("listingPeriod", listingPeriod);
        model.addAttribute("listingPeriods", ListingPeriod.values());
        model.addAttribute("sort", cheapestFirst ? "price" : "latest");
        model.addAttribute("offers", visible);
        model.addAttribute("marketCounts", inPeriod.stream().collect(Collectors.groupingBy(Offer::market, Collectors.counting())));
        model.addAttribute("now", now);
        model.addAttribute("refreshMillis", used.refreshMillis(product, localView));
        model.addAttribute("emptyMessage", emptyMessage);
        var prices = visible.stream().map(Offer::price).sorted().toList();
        model.addAttribute("listingCount", snapshot.offers().size());
        model.addAttribute("lowest", prices.isEmpty() ? null : prices.getFirst());
        model.addAttribute("median", median(prices));
        model.addAttribute("recentSale", snapshot.recentSale());
        var published = sources.stream().filter(source -> source.publishedOn() != null).findFirst();
        model.addAttribute("publishedPage", published.isPresent() || snapshot.recentSale() != null
                ? UsedListingSources.pricePage(product) : null);
        model.addAttribute("joongnaLatest", snapshot.joongnaLatest() != null);
        model.addAttribute("apifySnapshot", snapshot.apify());
        model.addAttribute("apifyEnabled", localView && apify.supports(product));
        model.addAttribute("apifyRegion", apify.regionName());
        model.addAttribute("apifyCostLimit", ApifyUsedListings.REFRESH_LIMIT_USD);
        model.addAttribute("apifyBalance", localView && ApifyUsedListings.tracks(product) && apify.configured() ? apify.balance() : null);
        var searchPages = new EnumMap<Market, String>(Market.class);
        for (var source : sources) {
            if (source.market() == Market.DAANGN && !daangnSearchPages.isEmpty()) continue;
            searchPages.put(source.market(), UsedListingSources.searchPage(source.market(), product));
        }
        model.addAttribute("searchPages", searchPages);
        model.addAttribute("daangnSearchPages", daangnSearchPages);
        return "used";
    }

    @PostMapping("/used/{id}/apify")
    String refreshApify(@PathVariable String id,
                        @RequestAttribute(name = LoopbackFilter.PUBLIC_VIEW, required = false) Boolean publicView,
                        RedirectAttributes redirect) {
        if (Boolean.TRUE.equals(publicView)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var product = used.product(id);
        if (product == null || !apify.supports(product)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var result = apify.refresh(product);
        switch (result) {
            case NOT_DUE -> redirect.addFlashAttribute("apifyMessage", "최근 조회 후 2분이 지나면 다시 조회할 수 있어요.");
            case LIMIT_REACHED -> redirect.addFlashAttribute("apifyMessage", "남은 Apify 한도가 부족해 조회를 멈췄어요.");
            case UNAVAILABLE -> redirect.addFlashAttribute("apifyMessage", "Apify 사용 한도를 확인하지 못했어요.");
            case UPDATED -> { }
        }
        return "redirect:/used/" + product.id() + "#used-listings";
    }

    private static Long median(List<Long> sorted) {
        if (sorted.isEmpty()) return null;
        var low = sorted.get((sorted.size() - 1) / 2);
        var high = sorted.get(sorted.size() / 2);
        return low + (high - low) / 2;
    }
}
