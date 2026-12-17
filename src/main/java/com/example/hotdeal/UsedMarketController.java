package com.example.hotdeal;

import java.util.Comparator;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

import com.example.hotdeal.UsedMarket.Offer;
import com.example.hotdeal.UsedMarket.Source;
import com.example.hotdeal.UsedMarket.State;
import com.example.hotdeal.UsedMarket.Summary;

@Controller
class UsedMarketController {
    private static final Comparator<Offer> NEWEST = Comparator.comparing(Offer::postedAt,
            Comparator.nullsLast(Comparator.reverseOrder()));
    private static final Comparator<Offer> CHEAPEST = Comparator.comparingLong(Offer::price).thenComparing(NEWEST);
    private static final Comparator<Summary> RECENT_PRODUCT = Comparator.comparing(Summary::latest,
            Comparator.nullsLast(Comparator.reverseOrder()));
    private static final Comparator<Summary> CHEAP_PRODUCT = Comparator.comparing(Summary::lowest,
            Comparator.nullsLast(Comparator.naturalOrder()));
    private final UsedMarket used;

    UsedMarketController(UsedMarket used) {
        this.used = used;
    }

    @GetMapping("/used")
    String catalog(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String kind,
                   @RequestParam(defaultValue = "latest") String sort, Model model) {
        var trimmed = q.strip();
        var search = trimmed.substring(0, Math.min(trimmed.length(), 100));
        var kinds = used.kinds();
        var selected = kinds.contains(kind) ? kind : "";
        model.addAttribute("search", search);
        model.addAttribute("kind", selected);
        model.addAttribute("kinds", kinds);
        var byPrice = "price".equals(sort);
        model.addAttribute("sort", byPrice ? "price" : "latest");
        model.addAttribute("products", used.summaries(search, selected).stream()
                .sorted(byPrice ? CHEAP_PRODUCT : RECENT_PRODUCT).toList());
        return "used";
    }

    @GetMapping("/used/{id}")
    String detail(@PathVariable String id, @RequestParam(defaultValue = "") String market,
                  @RequestParam(defaultValue = "latest") String sort, Model model) {
        var product = used.product(id);
        if (product == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var snapshot = used.lookup(product);
        var sources = snapshot.sources();
        var selected = sources.stream().filter(source -> source.market().key().equals(market)).findFirst().orElse(null);
        var visibleSources = selected == null ? sources : List.of(selected);
        var cheapestFirst = "price".equals(sort);
        var visible = visibleSources.stream().flatMap(source -> source.offers().stream())
                .sorted(cheapestFirst ? CHEAPEST : NEWEST).toList();
        var emptyMessage = "아직 공개 시세에서 이 상품의 매물을 확인하지 못했어요.";
        if (visibleSources.stream().anyMatch(Source::ready)) {
            emptyMessage = selected == null ? "확인한 목록에 판매 중인 매물이 없어요." : "확인한 목록에 해당 장터의 매물이 없어요.";
        } else if (visibleSources.stream().anyMatch(source -> source.state() == State.UNAVAILABLE)) {
            emptyMessage = "지금은 매물을 조회할 수 없어요.";
        }

        model.addAttribute("product", product);
        model.addAttribute("sources", sources);
        model.addAttribute("market", selected == null ? "" : selected.market().key());
        model.addAttribute("sort", cheapestFirst ? "price" : "latest");
        model.addAttribute("offers", visible);
        model.addAttribute("emptyMessage", emptyMessage);
        var prices = snapshot.offers().stream().map(Offer::price).sorted().toList();
        model.addAttribute("listingCount", prices.size());
        model.addAttribute("lowest", prices.isEmpty() ? null : prices.getFirst());
        model.addAttribute("median", median(prices));
        var published = sources.stream().filter(source -> source.publishedOn() != null).findFirst();
        model.addAttribute("publishedPage", published.isPresent() ? UsedListingSources.pricePage(product) : null);
        model.addAttribute("basis", published.or(() -> sources.stream().filter(Source::ready).findFirst())
                .map(Source::checkedLabel).orElse(""));
        return "used";
    }

    private static Long median(List<Long> sorted) {
        if (sorted.isEmpty()) return null;
        var low = sorted.get((sorted.size() - 1) / 2);
        var high = sorted.get(sorted.size() / 2);
        return low + (high - low) / 2;
    }
}
