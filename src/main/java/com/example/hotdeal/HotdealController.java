package com.example.hotdeal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.ResponseStatus;

@Controller
class HotdealController {

    private static final MediaType UTF8_TEXT = new MediaType("text", "plain", StandardCharsets.UTF_8);
    private static final String TOSS_PURCHASE_ERROR = "토스쇼핑 구매 링크를 가져오지 못했습니다. 잠시 뒤 다시 시도해 주세요.";

    record Dashboard(List<DealGroups.Group> deals, List<DealGroups.Group> browseDeals, Instant checkedAt, String error, String cacheError,
                     boolean checking, Instant nextCheckAt, Instant nextManualAt, KeywordService.Settings keywords,
                     Map<String, DealPrices.Hint> priceHints, Map<String, DealEvidence.Result> evidence,
                     @JsonInclude(JsonInclude.Include.NON_NULL) DealbagoTossDeals.Snapshot tossDeals) {}

    private final RadarService radar;
    private final KeywordService keywords;
    private final DealPrices prices;
    private final DealEvidence evidence;
    private final WhatDealImages images;
    private final DealbagoTossDeals tossDeals;
    private final TossSharelinks tossSharelinks;

    HotdealController(RadarService radar, KeywordService keywords, DealPrices prices, DealEvidence evidence,
                      WhatDealImages images, DealbagoTossDeals tossDeals, TossSharelinks tossSharelinks) {
        this.radar = radar;
        this.keywords = keywords;
        this.prices = prices;
        this.evidence = evidence;
        this.images = images;
        this.tossDeals = tossDeals;
        this.tossSharelinks = tossSharelinks;
    }

    @GetMapping("/")
    String index(Model model, @RequestAttribute(name = LoopbackFilter.PUBLIC_VIEW, required = false) Boolean publicView) {
        var shared = Boolean.TRUE.equals(publicView);
        model.addAttribute("publicView", shared);
        if (tossSharelinks.configured()) {
            model.addAttribute("tossAffiliate", "토스쇼핑 쉐어링크를 통한 구매 시 운영자가 수수료를 받을 수 있습니다.");
        }
        model.addAttribute("usedTabAvailable", true);
        return "index";
    }

    @GetMapping("/favicon.ico")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void favicon() {}

    @GetMapping("/api/deals")
    @ResponseBody
    Dashboard deals(@RequestAttribute(name = LoopbackFilter.PUBLIC_VIEW, required = false) Boolean publicView) {
        return dashboard(Boolean.TRUE.equals(publicView));
    }

    private Dashboard dashboard(boolean publicView) {
        var status = radar.status();
        var toss = tossDeals.view();
        var results = evidence.view(status.deals(), images.view());
        for (var deal : toss.deals()) {
            if (deal.imageUrl() != null) results.put(deal.id(), DealEvidence.withImage(null, deal.imageUrl()));
        }
        return new Dashboard(status.deals(), status.browseDeals(), status.checkedAt(), status.error(), status.cacheError(),
                status.checking(), status.nextCheckAt(), publicView ? null : status.nextManualAt(),
                publicView ? new KeywordService.Settings(0, List.of()) : keywords.view(),
                prices.view(status.deals()), results, toss);
    }

    @GetMapping("/api/toss/{productId}/purchase")
    @ResponseBody
    ResponseEntity<String> tossPurchase(@PathVariable String productId,
                                        @RequestAttribute(name = LoopbackFilter.PUBLIC_VIEW, required = false) Boolean publicView) {
        var shared = Boolean.TRUE.equals(publicView);
        if (shared && !tossDeals.isActive(productId)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(UTF8_TEXT)
                    .body("현재 하루특가 목록에서 이 상품을 찾을 수 없습니다.");
        }
        try {
            if (shared || tossSharelinks.requested()) {
                if (!tossSharelinks.configured()) {
                    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).contentType(UTF8_TEXT)
                            .body(shared ? TOSS_PURCHASE_ERROR : "쉐어링크 API 키와 회원 연동 ID를 설정해 주세요.");
                }
                var itemId = tossDeals.tossItemId(productId);
                if (itemId == null) {
                    return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(UTF8_TEXT)
                            .body("이 상품의 토스쇼핑 옵션을 확인할 수 없습니다.");
                }
                return ResponseEntity.status(HttpStatus.FOUND).location(tossSharelinks.issue(itemId)).build();
            }
            var target = tossDeals.purchaseLink(productId);
            if (target != null) return ResponseEntity.status(HttpStatus.FOUND).location(target).build();
            return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(UTF8_TEXT)
                    .body("이 상품의 토스쇼핑 구매 링크를 찾을 수 없습니다.");
        } catch (TossSharelinks.IssueFailure failure) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).contentType(UTF8_TEXT)
                    .body(shared ? TOSS_PURCHASE_ERROR : failure.getMessage());
        } catch (IOException failure) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).contentType(UTF8_TEXT).body(TOSS_PURCHASE_ERROR);
        }
    }

    @GetMapping("/api/toss/{productId}/history")
    @ResponseBody
    ResponseEntity<DealbagoTossDeals.PriceHistory> tossPriceHistory(
            @PathVariable String productId,
            @RequestAttribute(name = LoopbackFilter.PUBLIC_VIEW, required = false) Boolean publicView) {
        if (Boolean.TRUE.equals(publicView) && !tossDeals.isActive(productId)) {
            return ResponseEntity.notFound().build();
        }
        try {
            var history = tossDeals.priceHistory(productId);
            return history == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(history);
        } catch (IOException failure) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }
    }

    @PostMapping("/api/deals/{id}/check")
    @ResponseBody
    ResponseEntity<DealEvidence.Result> check(@PathVariable String id) {
        var post = radar.post(id);
        if (post == null) return ResponseEntity.notFound().build();
        var result = evidence.inspect(post, true);
        return result == null ? ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build()
                : ResponseEntity.ok(DealEvidence.withImage(result, images.view().get(id)));
    }

    @PostMapping("/api/refresh")
    @ResponseBody
    Dashboard refresh() {
        radar.refresh(true);
        return dashboard(false);
    }

    @PostMapping(value = "/api/keywords", consumes = "application/json")
    @ResponseBody
    ResponseEntity<?> changeKeywords(@RequestBody KeywordService.Change change) {
        try {
            return ResponseEntity.ok(keywords.change(change));
        } catch (KeywordService.InvalidChange error) {
            return ResponseEntity.badRequest().body(Map.of("message", error.getMessage()));
        } catch (IOException error) {
            return ResponseEntity.internalServerError().body(Map.of("message", "로컬 키워드 설정을 저장할 수 없습니다."));
        }
    }
}
