package com.example.hotdeal;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.channels.OverlappingFileLockException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

final class ApifyBudget {
    static final int WEEKLY_LIMIT = 1_200;
    private static final int MONTHLY_LIMIT = 5_000;
    private static final Duration WEEK = Duration.ofDays(7);
    private static final Duration MONTH = Duration.ofDays(31);
    private static final Duration DAILY_INTERVAL = Duration.ofDays(1);
    private static final String BUDGET_FILE = "used-apify-budget.json";
    private static final String LOCK_FILE = "used-apify-budget.lock";

    enum Reservation { APPROVED, NOT_DUE, LIMIT_REACHED, UNAVAILABLE }

    record Charge(Instant reservedAt, int milliUsd) {
        Charge {
            if (reservedAt == null || milliUsd <= 0) throw new IllegalArgumentException("잘못된 Apify 예약 금액입니다.");
        }
    }

    record Ledger(List<Charge> charges, Instant lastAutomaticAt, String lastDaangnArea) {
        Ledger { charges = List.copyOf(charges); }
    }

    record Balance(int weekly, int monthly) {
        public String remainingUsd() { return usd(Math.min(weekly, monthly)); }
    }

    private final LocalData localData;
    private final Clock clock;

    ApifyBudget(LocalData localData, Clock clock) {
        this.localData = localData;
        this.clock = clock;
    }

    Reservation reserve(int milliUsd, boolean automatic) {
        return reserve(milliUsd, automatic, null);
    }

    Reservation reserve(int milliUsd, boolean automatic, String daangnArea) {
        try {
            return localData.withLock(LOCK_FILE, () -> {
                var now = clock.instant();
                var ledger = read();
                if (automatic && ledger.lastAutomaticAt() != null
                        && now.isBefore(ledger.lastAutomaticAt().plus(DAILY_INTERVAL))) return Reservation.NOT_DUE;
                if (!automatic && daangnArea != null && daangnArea.equals(ledger.lastDaangnArea())) return Reservation.NOT_DUE;
                var balance = remaining(ledger, now);
                if (milliUsd > balance.weekly() || milliUsd > balance.monthly()) return Reservation.LIMIT_REACHED;
                var recent = new ArrayList<>(ledger.charges().stream()
                        .filter(charge -> charge.reservedAt().isAfter(now.minus(MONTH))).toList());
                if (milliUsd > 0) recent.add(new Charge(now, milliUsd));
                localData.write(BUDGET_FILE, new Ledger(recent, automatic ? now : ledger.lastAutomaticAt(),
                        daangnArea == null ? ledger.lastDaangnArea() : daangnArea));
                return Reservation.APPROVED;
            });
        } catch (IOException | OverlappingFileLockException ignored) {
            return Reservation.UNAVAILABLE;
        }
    }

    Balance remaining() {
        try {
            return remaining(read(), clock.instant());
        } catch (IOException ignored) {
            return null;
        }
    }

    private Ledger read() throws IOException {
        var saved = localData.read(BUDGET_FILE, Ledger.class);
        return saved == null ? new Ledger(List.of(), null, null) : saved;
    }

    private static Balance remaining(Ledger ledger, Instant now) {
        return new Balance(remaining(ledger, now.minus(WEEK), WEEKLY_LIMIT),
                remaining(ledger, now.minus(MONTH), MONTHLY_LIMIT));
    }

    private static int remaining(Ledger ledger, Instant since, int limit) {
        var used = ledger.charges().stream().filter(charge -> charge.reservedAt().isAfter(since))
                .mapToLong(Charge::milliUsd).sum();
        return (int) Math.max(0L, limit - used);
    }

    static String usd(int milliUsd) {
        return BigDecimal.valueOf(milliUsd, 3).stripTrailingZeros().toPlainString();
    }
}
