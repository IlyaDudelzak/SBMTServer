package com.skyblockm.tweaks.telemetry.sbmtserver.service;

import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaResponseDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.dto.StatsResponseDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.entity.CaptchaClass;
import com.skyblockm.tweaks.telemetry.sbmtserver.entity.CaptchaPicture;
import com.skyblockm.tweaks.telemetry.sbmtserver.entity.TelemetryEvent;
import com.skyblockm.tweaks.telemetry.sbmtserver.repository.CaptchaRepository;
import com.skyblockm.tweaks.telemetry.sbmtserver.repository.TelemetryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class DashboardService {

    private final TelemetryRepository telemetryRepository;
    private final CaptchaRepository captchaRepository;
    private final ModReleaseService modReleaseService;
    private final CaptchaService captchaService;

    private static final float LOW_CONFIDENCE_THRESHOLD = 0.85f;

    @Transactional(readOnly = true)
    public StatsResponseDto getStats() {
        long totalTelemetry = telemetryRepository.count();
        long totalCaptchas = captchaRepository.count();
        long hardCases = captchaRepository.countByConfidenceLessThanOrPredictedClass(
                LOW_CONFIDENCE_THRESHOLD, CaptchaClass.UNKNOWN
        );

        Map<String, Long> byModVersion = new LinkedHashMap<>();
        for (Object[] row : telemetryRepository.countByModVersion()) {
            if (row != null && row.length >= 2 && row[0] != null && row[1] != null) {
                byModVersion.put(row[0].toString(), ((Number) row[1]).longValue());
            }
        }

        Map<String, Long> byEventType = new LinkedHashMap<>();
        for (Object[] row : telemetryRepository.countByEventType()) {
            if (row != null && row.length >= 2 && row[0] != null && row[1] != null) {
                byEventType.put(row[0].toString(), ((Number) row[1]).longValue());
            }
        }

        Map<String, Long> byCaptchaClass = new LinkedHashMap<>();
        for (Object[] row : captchaRepository.countByPredictedClass()) {
            if (row != null && row.length >= 2 && row[0] != null && row[1] != null) {
                byCaptchaClass.put(row[0].toString(), ((Number) row[1]).longValue());
            }
        }

        ModReleaseService.ModVersionsInfo versions = modReleaseService.getVersions();

        return new StatsResponseDto(
                totalTelemetry,
                totalCaptchas,
                hardCases,
                byModVersion,
                byEventType,
                byCaptchaClass,
                versions.stable() != null ? versions.stable().version() : "—",
                versions.stable() != null ? versions.stable().releaseUrl() : "",
                versions.nightly() != null ? versions.nightly().version() : "—",
                versions.nightly() != null ? versions.nightly().releaseUrl() : ""
        );
    }

    @Transactional(readOnly = true)
    public Page<TelemetryEvent> getTelemetry(int page, int size) {
        PageRequest pageRequest = PageRequest.of(page, Math.min(size, 100), Sort.by(Sort.Direction.DESC, "createdAt"));
        return telemetryRepository.findAllByOrderByCreatedAtDesc(pageRequest);
    }

    @Transactional(readOnly = true)
    public Page<CaptchaResponseDto> getCaptchas(int page, int size, boolean hardCasesOnly) {
        PageRequest pageRequest = PageRequest.of(page, Math.min(size, 100), Sort.by(Sort.Direction.DESC, "createdAt"));
        Page<CaptchaPicture> entities;
        if (hardCasesOnly) {
            entities = captchaRepository.findByConfidenceLessThanOrPredictedClassOrderByCreatedAtDesc(
                    LOW_CONFIDENCE_THRESHOLD, CaptchaClass.UNKNOWN, pageRequest
            );
        } else {
            entities = captchaRepository.findAllByOrderByCreatedAtDesc(pageRequest);
        }
        return entities.map(entity -> CaptchaResponseDto.fromEntity(entity, true));
    }

    @Transactional(readOnly = true)
    public byte[] renderCaptchaPng(Long id) {
        return captchaService.renderCaptchaPng(id);
    }
}
