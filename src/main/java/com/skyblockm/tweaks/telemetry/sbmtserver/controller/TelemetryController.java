package com.skyblockm.tweaks.telemetry.sbmtserver.controller;

import com.skyblockm.tweaks.telemetry.sbmtserver.dto.TelemetryRequestDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.service.TelemetryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Telemetry", description = "Эндпоинты для сбора телеметрии мода")
@RestController
@RequestMapping("/api/v1/telemetry")
@RequiredArgsConstructor
public class TelemetryController {

    private final TelemetryService service;

    @Operation(summary = "Отправить событие телеметрии")
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED) // 202 Accepted
    public void receiveTelemetry(@Valid @RequestBody TelemetryRequestDto request) {
        service.recordEvent(request);
    }
}