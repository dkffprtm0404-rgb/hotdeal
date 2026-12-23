package com.example.hotdeal;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import static com.example.hotdeal.ApifyBudget.Reservation.APPROVED;
import static com.example.hotdeal.ApifyBudget.Reservation.LIMIT_REACHED;
import static com.example.hotdeal.ApifyBudget.Reservation.NOT_DUE;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ApifyBudgetTests {
    private static final Instant NOW = Instant.parse("2026-12-22T07:00:00Z");

    @Test
    void countsManualAndDailyReservationsTogetherAcrossRestarts(@TempDir Path directory) {
        var data = new LocalData(directory.toString(), JsonMapper.builder().build());
        for (int day = 0; day < 7; day++) {
            assertEquals(APPROVED, at(data, day).reserve(150, true));
            assertEquals(NOT_DUE, at(data, day).reserve(150, true));
        }
        assertEquals(APPROVED, at(data, 6).reserve(75, false));
        assertEquals(APPROVED, at(data, 6).reserve(75, false));
        assertEquals(LIMIT_REACHED, at(data, 6).reserve(75, false));
        assertEquals(0, at(data, 6).remaining().weekly());
        assertEquals(APPROVED, at(data, 7).reserve(150, true));
    }

    @Test
    void enforcesTheMonthLimitEvenAfterTheWeeklyLimitResets(@TempDir Path directory) {
        var data = new LocalData(directory.toString(), JsonMapper.builder().build());
        for (int week = 0; week < 4; week++) assertEquals(APPROVED, at(data, 7 * week).reserve(1_200, false));
        assertEquals(1_200, at(data, 28).remaining().weekly());
        assertEquals(LIMIT_REACHED, at(data, 28).reserve(225, false));
        assertEquals(APPROVED, at(data, 28).reserve(200, false));
        assertEquals(0, at(data, 30).remaining().monthly());
        assertEquals(APPROVED, at(data, 31).reserve(1_000, false));
    }

    private static ApifyBudget at(LocalData data, int days) {
        return new ApifyBudget(data, Clock.fixed(NOW.plus(Duration.ofDays(days)), ZoneOffset.UTC));
    }
}
