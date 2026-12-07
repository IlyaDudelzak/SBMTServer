package com.skyblockm.tweaks.telemetry.sbmtserver.service;

import com.skyblockm.tweaks.telemetry.sbmtserver.dto.TelemetryRequestDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.entity.TelemetryEvent;
import com.skyblockm.tweaks.telemetry.sbmtserver.repository.TelemetryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class TelemetryService {

    private final TelemetryRepository repository;
    private final TelemetrySpamProtectionService spamProtectionService;

    public boolean recordEvent(TelemetryRequestDto dto) {
        return recordEvent(dto, null);
    }

    public boolean recordEvent(TelemetryRequestDto dto, String clientIp) {
        if (!spamProtectionService.allowAndRecord(dto, clientIp)) {
            log.debug("Событие телеметрии проигнорировано защитой от спама: username={}, eventType={}",
                    dto.username(), dto.eventType());
            return false;
        }

        TelemetryEvent event = TelemetryEvent.builder()
                .username(dto.username())
                .modVersion(dto.modVersion())
                .mcVersion(dto.mcVersion())
                .eventType(dto.eventType())
                .rawPayload(dto.payload() != null ? dto.payload().toString() : null)
                .build();

        repository.save(event);
        return true;
    }
}
