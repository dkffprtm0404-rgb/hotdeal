package com.example.hotdeal;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
class RadarService {

    private static final Logger LOG = LoggerFactory.getLogger(RadarService.class);
    private static final Duration AUTO_INTERVAL = Duration.ofMinutes(3);
    private static final Duration MANUAL_INTERVAL = Duration.ofMinutes(1);
    private static final Duration RETENTION = Duration.ofHours(72);
    private static final int MAX_POSTS = 600;
    private static final String CACHE = "feed.json";

    record Status(List<DealGroups.Group> deals, List<DealGroups.Group> browseDeals, Instant checkedAt, String error, String cacheError,
                  boolean checking, Instant nextCheckAt, Instant nextManualAt) {}

    record Cache(int format, List<DealPost> posts, Instant checkedAt) {}

    private final WhatDealFeed feed;
    private final DealbagoFeed dealbago;
    private final LocalData data;
    private final DealPrices prices;
    private final Clock clock;
    private final boolean autoRefresh;
    private List<DealPost> posts = List.of();
    private List<DealGroups.Group> deals = List.of();
    private List<DealGroups.Group> browseDeals = List.of();
    private Instant checkedAt;
    private Instant nextCheckAt;
    private Instant nextManualAt;
    private boolean checking;
    private String error;
    private String cacheError;

    RadarService(WhatDealFeed feed, DealbagoFeed dealbago, LocalData data, DealPrices prices, Clock clock,
                 @Value("${hotdeal.auto-refresh:true}") boolean autoRefresh) {
        this.feed = feed;
        this.dealbago = dealbago;
        this.data = data;
        this.prices = prices;
        this.clock = clock;
        this.autoRefresh = autoRefresh;
        try {
            var saved = data.read(CACHE, Cache.class);
            if (saved != null) {
                if (saved.format() != 1 || saved.posts() == null || saved.checkedAt() == null) {
                    throw new IOException("지원하지 않는 목록 파일 형식입니다.");
                }
                posts = recent(saved.posts(), clock.instant());
                deals = DealGroups.combine(posts);
                browseDeals = DealGroups.combineForBrowse(deals);
                checkedAt = saved.checkedAt();
                prices.capture(posts, clock.instant());
            }
        } catch (IOException error) {
            cacheError = "저장된 목록을 읽을 수 없습니다. RSS를 다시 확인합니다.";
        }
    }

    synchronized Status status() {
        return new Status(deals, browseDeals, checkedAt, error, cacheError, checking, nextCheckAt, nextManualAt);
    }

    synchronized DealPost post(String id) {
        return posts.stream().filter(post -> post.id().equals(id)).findFirst().orElse(null);
    }

    @Scheduled(fixedDelay = 5_000)
    void checkSchedule() {
        if (autoRefresh) refresh(false);
    }

    void refresh(boolean manual) {
        List<DealPost> previous;
        synchronized (this) {
            var now = clock.instant();
            var next = manual ? nextManualAt : nextCheckAt;
            if (checking || (next != null && now.isBefore(next))) return;
            checking = true;
            nextCheckAt = now.plus(AUTO_INTERVAL);
            nextManualAt = now.plus(MANUAL_INTERVAL);
            previous = posts;
        }

        try {
            var merged = new LinkedHashMap<String, DealPost>();
            for (var post : previous) merged.put(post.id(), post);
            for (var post : feed.read()) merged.put(post.id(), post);
            try {
                for (var post : dealbago.read(clock.instant().minus(RETENTION))) {
                    merged.putIfAbsent(post.id(), post);
                }
            } catch (IOException failure) {
                LOG.warn("딜바고 RSS 확인 실패 ({})", failure.getMessage());
            }
            var refreshedAt = clock.instant();
            var fresh = recent(List.copyOf(merged.values()), refreshedAt);
            var grouped = DealGroups.combine(fresh);
            var browse = DealGroups.combineForBrowse(grouped);
            prices.capture(fresh, refreshedAt);
            String writeError = null;
            try {
                data.write(CACHE, new Cache(1, fresh, refreshedAt));
            } catch (IOException failure) {
                writeError = "로컬 목록 저장에 실패했습니다.";
            }
            synchronized (this) {
                posts = fresh;
                deals = grouped;
                browseDeals = browse;
                checkedAt = refreshedAt;
                error = null;
                cacheError = writeError;
            }
        } catch (WhatDealFeed.FeedException failure) {
            failed(failure.getMessage(), failure.retryAfter());
        } catch (IOException failure) {
            failed("왓딜 RSS에 연결하지 못했습니다.", Duration.ZERO);
        } finally {
            synchronized (this) {
                checking = false;
            }
        }
    }

    private synchronized void failed(String message, Duration retryAfter) {
        error = message;
        if (!retryAfter.isZero()) {
            var retryAt = clock.instant().plus(retryAfter);
            if (retryAt.isAfter(nextManualAt)) nextManualAt = retryAt;
            if (nextManualAt.isAfter(nextCheckAt)) nextCheckAt = nextManualAt;
        }
    }

    private static List<DealPost> recent(List<DealPost> posts, Instant now) {
        var cutoff = now.minus(RETENTION);
        return posts.stream().filter(DealPost::valid).filter(post -> !post.postedAt().isBefore(cutoff))
                .sorted(Comparator.comparing(DealPost::postedAt).reversed()).limit(MAX_POSTS).toList();
    }
}
