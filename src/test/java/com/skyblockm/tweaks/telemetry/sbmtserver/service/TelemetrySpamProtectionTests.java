package com.skyblockm.tweaks.telemetry.sbmtserver.service;

import com.skyblockm.tweaks.telemetry.sbmtserver.dto.TelemetryRequestDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.repository.TelemetryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class TelemetrySpamProtectionTests {

    private TelemetryRepository telemetryRepository;
    private Instant currentTime;
    private TelemetrySpamProtectionService spamProtection;
    private TelemetryService telemetryService;

    @BeforeEach
    void setUp() {
        telemetryRepository = Mockito.mock(TelemetryRepository.class);
        currentTime = Instant.parse("2026-12-07T12:00:00Z");
        Clock mutableClock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return currentTime;
            }
        };

        spamProtection = new TelemetrySpamProtectionService(
                telemetryRepository,
                true,
                Duration.ofSeconds(60),
                Duration.ofSeconds(60),
                5,
                1000,
                mutableClock
        );
        telemetryService = new TelemetryService(telemetryRepository, spamProtection);
    }

    private TelemetryRequestDto dto(String username, String eventType) {
        return new TelemetryRequestDto(username, "1.2.0", "1.21.1", eventType, Map.of("os", "Linux"));
    }

    @Test
    void sameUsernameAndEventTypeWithinWindow_shouldIgnoreDuplicate() {
        assertTrue(telemetryService.recordEvent(dto("Steve", "MOD_START"), "10.0.0.1"));
        currentTime = currentTime.plusSeconds(15);
        assertFalse(telemetryService.recordEvent(dto("Steve", "MOD_START"), "10.0.0.1"));
        currentTime = currentTime.plusSeconds(10);
        // Case-insensitive & whitespace-trimmed match
        assertFalse(telemetryService.recordEvent(dto("  steve  ", "mod_start"), "10.0.0.2"));

        verify(telemetryRepository, times(1)).save(any());
    }

    @Test
    void sameUsernameAfterDuplicateWindowExpires_shouldAllowAgain() {
        assertTrue(telemetryService.recordEvent(dto("Steve", "HEARTBEAT"), "10.0.0.1"));
        currentTime = currentTime.plusSeconds(59);
        assertFalse(telemetryService.recordEvent(dto("Steve", "HEARTBEAT"), "10.0.0.1"));

        currentTime = currentTime.plusSeconds(2); // 61s total
        assertTrue(telemetryService.recordEvent(dto("Steve", "HEARTBEAT"), "10.0.0.1"));

        verify(telemetryRepository, times(2)).save(any());
    }

    @Test
    void differentUsernamesSameEventType_shouldBothBeSaved() {
        assertTrue(telemetryService.recordEvent(dto("Steve", "MOD_START"), "10.0.0.1"));
        assertTrue(telemetryService.recordEvent(dto("Alex", "MOD_START"), "10.0.0.1"));

        verify(telemetryRepository, times(2)).save(any());
    }

    @Test
    void sameUsernameDifferentEventTypes_shouldAllowUpToRateLimitThenBlock() {
        for (int i = 1; i <= 5; i++) {
            assertTrue(telemetryService.recordEvent(dto("Spammer", "EVENT_" + i), "10.0.0.1"),
                    "Event " + i + " should be allowed");
        }
        // 6th distinct event within 60s exceeds maxEventsPerWindow=5
        assertFalse(telemetryService.recordEvent(dto("Spammer", "EVENT_6"), "10.0.0.1"));

        // After rate window passes, should recover
        currentTime = currentTime.plusSeconds(61);
        assertTrue(telemetryService.recordEvent(dto("Spammer", "EVENT_6"), "10.0.0.1"));

        verify(telemetryRepository, times(6)).save(any());
    }

    @Test
    void nullUsername_shouldDeduplicateByClientIp() {
        assertTrue(telemetryService.recordEvent(dto(null, "MOD_START"), "192.168.1.10"));
        assertFalse(telemetryService.recordEvent(dto(null, "MOD_START"), "192.168.1.10"));
        assertTrue(telemetryService.recordEvent(dto(null, "MOD_START"), "192.168.1.11"));

        verify(telemetryRepository, times(2)).save(any());
    }

    @Test
    void afterServerRestartWithEmptyCache_shouldFallbackToDatabaseDuplicateCheck() {
        when(telemetryRepository.existsByUsernameIgnoreCaseAndEventTypeIgnoreCaseAndCreatedAtAfter(
                eq("Steve"), eq("MOD_START"), any(Instant.class)
        )).thenReturn(true);

        assertFalse(telemetryService.recordEvent(dto("Steve", "MOD_START"), "10.0.0.1"));
        verify(telemetryRepository, never()).save(any());

        // Subsequent repeat hits in-memory cache without re-querying DB
        assertFalse(telemetryService.recordEvent(dto("Steve", "MOD_START"), "10.0.0.1"));
        verify(telemetryRepository, times(1))
                .existsByUsernameIgnoreCaseAndEventTypeIgnoreCaseAndCreatedAtAfter(eq("Steve"), eq("MOD_START"), any());
    }
}
