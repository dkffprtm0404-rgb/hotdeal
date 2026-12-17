package com.example.hotdeal;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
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

    record Dashboard(List<DealGroups.Group> deals, List<DealGroups.Group> browseDeals, Instant checkedAt, String error, String cacheError,
                     boolean checking, Instant nextCheckAt, Instant nextManualAt, KeywordService.Settings keywords,
                     Map<String, DealPrices.Hint> priceHints, Map<String, DealEvidence.Result> evidence) {}

    private final RadarService radar;
    private final KeywordService keywords;
    private final DealPrices prices;
    private final DealEvidence evidence;

    HotdealController(RadarService radar, KeywordService keywords, DealPrices prices, DealEvidence evidence) {
        this.radar = radar;
        this.keywords = keywords;
        this.prices = prices;
        this.evidence = evidence;
    }

    @GetMapping("/")
    String index(Model model, @RequestAttribute(name = LoopbackFilter.PUBLIC_VIEW, required = false) Boolean publicView) {
        model.addAttribute("publicView", Boolean.TRUE.equals(publicView));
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
        return new Dashboard(status.deals(), status.browseDeals(), status.checkedAt(), status.error(), status.cacheError(),
                status.checking(), status.nextCheckAt(), publicView ? null : status.nextManualAt(),
                publicView ? new KeywordService.Settings(0, List.of()) : keywords.view(),
                prices.view(status.deals()), evidence.view(status.deals()));
    }

    @PostMapping("/api/deals/{id}/check")
    @ResponseBody
    ResponseEntity<DealEvidence.Result> check(@PathVariable String id) {
        var post = radar.post(id);
        if (post == null) return ResponseEntity.notFound().build();
        var result = evidence.inspect(post, true);
        return result == null ? ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build() : ResponseEntity.ok(result);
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
