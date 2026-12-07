package com.skyblockm.tweaks.telemetry.sbmtserver.service;

import com.skyblockm.tweaks.telemetry.sbmtserver.dto.TelemetryRequestDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.repository.TelemetryRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Защита телеметрии от спама:
 * 1. Игнорирует похожие события (один и тот же ник + тип события) в пределах окна дедупликации.
 * 2. Ограничивает общий поток событий от одного ника в пределах временного окна.
 */
@Slf4j
@Service
public class TelemetrySpamProtectionService {

    private final TelemetryRepository telemetryRepository;
    private final boolean enabled;
    private final Duration duplicateWindow;
    private final Duration rateWindow;
    private final int maxEventsPerWindow;
    private final int maxCacheEntries;
    private volatile Clock clock;

    // Ключ: "<actorKey>|<normalizedEventType>" -> время последнего принятого события
    private final ConcurrentHashMap<String, Instant> recentEvents = new ConcurrentHashMap<>();
    // Ключ: "<actorKey>" -> очередь временных меток принятых событий
    private final ConcurrentHashMap<String, Deque<Instant>> actorEventTimestamps = new ConcurrentHashMap<>();

    @Autowired
    public TelemetrySpamProtectionService(
            TelemetryRepository telemetryRepository,
            @Value("${sbmt.telemetry.spam.enabled:true}") boolean enabled,
            @Value("${sbmt.telemetry.spam.duplicate-window-seconds:60}") long duplicateWindowSeconds,
            @Value("${sbmt.telemetry.spam.rate-window-seconds:60}") long rateWindowSeconds,
            @Value("${sbmt.telemetry.spam.max-events-per-window:10}") int maxEventsPerWindow,
            @Value("${sbmt.telemetry.spam.max-cache-entries:50000}") int maxCacheEntries
    ) {
        this(
                telemetryRepository,
                enabled,
                Duration.ofSeconds(Math.max(0, duplicateWindowSeconds)),
                Duration.ofSeconds(Math.max(1, rateWindowSeconds)),
                Math.max(1, maxEventsPerWindow),
                Math.max(100, maxCacheEntries),
                Clock.systemUTC()
        );
    }

    TelemetrySpamProtectionService(
            TelemetryRepository telemetryRepository,
            boolean enabled,
            Duration duplicateWindow,
            Duration rateWindow,
            int maxEventsPerWindow,
            int maxCacheEntries,
            Clock clock
    ) {
        this.telemetryRepository = telemetryRepository;
        this.enabled = enabled;
        this.duplicateWindow = duplicateWindow;
        this.rateWindow = rateWindow;
        this.maxEventsPerWindow = maxEventsPerWindow;
        this.maxCacheEntries = maxCacheEntries;
        this.clock = clock;
    }

    /**
     * Проверяет, следует ли принять событие телеметрии, и при принятии фиксирует его в окне защиты от спама.
     *
     * @return true, если событие легитимно и должно быть сохранено; false, если это спам/дубликат и его нужно игнорировать.
     */
    public boolean allowAndRecord(TelemetryRequestDto dto, String clientIp) {
        if (!enabled) {
            return true;
        }

        Instant now = clock.instant();
        cleanupIfNeeded(now);

        String trimmedUsername = normalizeUsername(dto.username());
        String normalizedEventType = dto.eventType() != null
                ? dto.eventType().trim().toUpperCase(Locale.ROOT)
                : "";
        String actorKey = buildActorKey(trimmedUsername, clientIp);
        String dedupKey = actorKey + "|" + normalizedEventType;

        // 1. Проверка дубликата (один и тот же ник + тип события за короткий промежуток времени)
        Instant duplicateCutoff = now.minus(duplicateWindow);
        boolean reservedInDedupCache = false;
        if (!duplicateWindow.isZero()) {
            Instant existingLastSeen = recentEvents.get(dedupKey);
            if (existingLastSeen != null && existingLastSeen.isAfter(duplicateCutoff)) {
                log.debug("Игнорируем спам-дубликат телеметрии (кэш): actor={}, eventType={}", actorKey, normalizedEventType);
                return false;
            }

            // Fallback-проверка в БД (на случай рестарта сервера), только при отсутствии записи в кэше и наличии ника
            if (existingLastSeen == null && trimmedUsername != null) {
                boolean existsInDb = telemetryRepository.existsByUsernameIgnoreCaseAndEventTypeIgnoreCaseAndCreatedAtAfter(
                        trimmedUsername,
                        dto.eventType().trim(),
                        duplicateCutoff
                );
                if (existsInDb) {
                    recentEvents.putIfAbsent(dedupKey, now);
                    log.debug("Игнорируем спам-дубликат телеметрии (БД): user={}, eventType={}", trimmedUsername, normalizedEventType);
                    return false;
                }
            }

            // Атомарно резервируем ключ (защита от одновременных параллельных запросов)
            AtomicBoolean duplicateFound = new AtomicBoolean(false);
            recentEvents.compute(dedupKey, (key, lastSeen) -> {
                if (lastSeen != null && lastSeen.isAfter(duplicateCutoff)) {
                    duplicateFound.set(true);
                    return lastSeen;
                }
                return now;
            });

            if (duplicateFound.get()) {
                log.debug("Игнорируем параллельный дубликат телеметрии: actor={}, eventType={}", actorKey, normalizedEventType);
                return false;
            }
            reservedInDedupCache = true;
        }

        // 2. Ограничение частоты событий с одного ника (даже при смене eventType)
        Instant rateCutoff = now.minus(rateWindow);
        AtomicBoolean rateLimitExceeded = new AtomicBoolean(false);

        actorEventTimestamps.compute(actorKey, (key, deque) -> {
            Deque<Instant> timestamps = deque != null ? deque : new ArrayDeque<>();
            while (!timestamps.isEmpty() && !timestamps.peekFirst().isAfter(rateCutoff)) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxEventsPerWindow) {
                rateLimitExceeded.set(true);
                return timestamps;
            }
            timestamps.addLast(now);
            return timestamps;
        });

        if (rateLimitExceeded.get()) {
            if (reservedInDedupCache) {
                recentEvents.remove(dedupKey, now);
            }
            log.info("Превышен лимит частоты телеметрии: actor={}, max={}/{}s",
                    actorKey, maxEventsPerWindow, rateWindow.toSeconds());
            return false;
        }

        return true;
    }

    public void clearCache() {
        recentEvents.clear();
        actorEventTimestamps.clear();
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    private String normalizeUsername(String username) {
        if (username == null) {
            return null;
        }
        String trimmed = username.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String buildActorKey(String trimmedUsername, String clientIp) {
        if (trimmedUsername != null) {
            return "user:" + trimmedUsername.toLowerCase(Locale.ROOT);
        }
        if (clientIp != null && !clientIp.isBlank()) {
            return "anon:" + clientIp.trim();
        }
        return "anon:unknown";
    }

    private void cleanupIfNeeded(Instant now) {
        if (recentEvents.size() > maxCacheEntries) {
            Instant dupCutoff = now.minus(duplicateWindow);
            recentEvents.entrySet().removeIf(entry -> !entry.getValue().isAfter(dupCutoff));
            if (recentEvents.size() > maxCacheEntries) {
                recentEvents.clear();
            }
        }

        if (actorEventTimestamps.size() > maxCacheEntries) {
            Instant rateCutoff = now.minus(rateWindow);
            for (String key : actorEventTimestamps.keySet()) {
                actorEventTimestamps.computeIfPresent(key, (k, timestamps) -> {
                    while (!timestamps.isEmpty() && !timestamps.peekFirst().isAfter(rateCutoff)) {
                        timestamps.pollFirst();
                    }
                    return timestamps.isEmpty() ? null : timestamps;
                });
            }
            if (actorEventTimestamps.size() > maxCacheEntries) {
                actorEventTimestamps.clear();
            }
        }
    }
}
