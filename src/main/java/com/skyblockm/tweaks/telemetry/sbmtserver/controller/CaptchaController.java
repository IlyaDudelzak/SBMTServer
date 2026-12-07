package com.skyblockm.tweaks.telemetry.sbmtserver.controller;

import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaBase64Dto;
import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaBatchUploadDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaResponseDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaUploadDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.entity.CaptchaClass;
import com.skyblockm.tweaks.telemetry.sbmtserver.service.CaptchaService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Tag(name = "Captcha", description = "Эндпоинты для загрузки и получения капч в разных форматах")
@RestController
@RequestMapping("/api/v1/captcha")
@RequiredArgsConstructor
public class CaptchaController {

    private final CaptchaService captchaService;

    @Operation(summary = "Загрузить одну капчу")
    @PostMapping
    public ResponseEntity<Map<String, Object>> uploadCaptcha(@Valid @RequestBody CaptchaUploadDto dto) {
        CaptchaService.CaptchaUploadResult result = captchaService.processAndSaveCaptchaDetailed(dto);

        return switch (result) {
            case SAVED -> ResponseEntity.status(HttpStatus.CREATED)
                    .body(Map.of("status", "SAVED"));
            case DUPLICATE_IGNORED -> ResponseEntity.status(HttpStatus.OK)
                    .body(Map.of("status", "DUPLICATE_IGNORED"));
            case REJECTED_NOT_CAPTCHA -> ResponseEntity.status(HttpStatus.OK)
                    .body(Map.of("status", "REJECTED_NOT_CAPTCHA"));
        };
    }

    @Operation(summary = "Загрузить пачку капч (до 9 штук)")
    @PostMapping("/batch")
    public ResponseEntity<Map<String, Object>> uploadCaptchaBatch(@Valid @RequestBody CaptchaBatchUploadDto dto) {
        CaptchaService.BatchUploadResult result = captchaService.processAndSaveCaptchasDetailed(dto.captchas());

        return ResponseEntity.status(result.saved() > 0 ? HttpStatus.CREATED : HttpStatus.OK)
                .body(Map.of(
                        "status", "PROCESSED",
                        "total", result.total(),
                        "saved", result.saved(),
                        "ignored", result.ignored(),
                        "duplicates", result.duplicates(),
                        "rejected", result.rejected()
                ));
    }

    @Operation(
            summary = "Получить список капч",
            description = "Возвращает постраничный список капч с фильтрацией по сложным случаям и предсказанному классу"
    )
    @GetMapping
    public ResponseEntity<Page<CaptchaResponseDto>> getCaptchas(
            @Parameter(description = "Номер страницы (начиная с 0)")
            @RequestParam(defaultValue = "0") int page,
            @Parameter(description = "Размер страницы (1..100)")
            @RequestParam(defaultValue = "20") int size,
            @Parameter(description = "Только сложные случаи (confidence < 0.85 или UNKNOWN)")
            @RequestParam(defaultValue = "false") boolean hardCasesOnly,
            @Parameter(description = "Фильтр по предсказанному классу")
            @RequestParam(required = false) CaptchaClass predictedClass,
            @Parameter(description = "Включать ли сырые байты (colorsBase64) в ответ")
            @RequestParam(defaultValue = "false") boolean includeColors
    ) {
        return ResponseEntity.ok(
                captchaService.getCaptchas(page, size, hardCasesOnly, predictedClass, includeColors)
        );
    }

    @Operation(
            summary = "Получить капчу по ID (метаданные и опционально Base64)",
            description = "Возвращает метаданные капчи и (по умолчанию) сырые байты colors в Base64"
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Капча найдена"),
            @ApiResponse(responseCode = "404", description = "Капча не найдена", content = @Content)
    })
    @GetMapping("/{id}")
    public ResponseEntity<CaptchaResponseDto> getCaptchaById(
            @Parameter(description = "ID капчи") @PathVariable Long id,
            @Parameter(description = "Включать ли colorsBase64 в ответ")
            @RequestParam(defaultValue = "true") boolean includeColors
    ) {
        return captchaService.getCaptchaDtoById(id, includeColors)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @Operation(
            summary = "Получить капчу в виде PNG-картинки (128x128)",
            description = "Рендерит массив цветов карты Minecraft (MapState.colors) в изображение PNG 128x128"
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "PNG-изображение капчи",
                    content = @Content(
                            mediaType = MediaType.IMAGE_PNG_VALUE,
                            schema = @Schema(type = "string", format = "binary")
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Капча не найдена", content = @Content)
    })
    @GetMapping(value = "/{id}/image", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> getCaptchaImage(
            @Parameter(description = "ID капчи") @PathVariable Long id
    ) {
        return captchaService.getCaptchaPng(id)
                .map(imageBytes -> ResponseEntity.ok()
                        .contentType(MediaType.IMAGE_PNG)
                        .header(HttpHeaders.CONTENT_DISPOSITION,
                                ContentDisposition.inline().filename("captcha-" + id + ".png").build().toString())
                        .header(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, must-revalidate")
                        .body(imageBytes))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @Operation(
            summary = "Получить сырые данные капчи (16384 байта MapState.colors)",
            description = "Возвращает необработанный бинарный массив цветов карты Minecraft (application/octet-stream)"
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Сырые байты капчи (16384 байта)",
                    content = @Content(
                            mediaType = MediaType.APPLICATION_OCTET_STREAM_VALUE,
                            schema = @Schema(type = "string", format = "binary")
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Капча не найдена", content = @Content)
    })
    @GetMapping(value = "/{id}/raw", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<byte[]> getCaptchaRaw(
            @Parameter(description = "ID капчи") @PathVariable Long id
    ) {
        return captchaService.getRawColors(id)
                .map(rawBytes -> ResponseEntity.ok()
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .header(HttpHeaders.CONTENT_DISPOSITION,
                                ContentDisposition.attachment().filename("captcha-" + id + ".bin").build().toString())
                        .contentLength(rawBytes.length)
                        .body(rawBytes))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @Operation(
            summary = "Получить капчу в формате Base64",
            description = "Возвращает JSON с сырыми байтами в Base64 (rawBase64), отрендеренным PNG в Base64 (imagePngBase64) и Data URI (imageDataUri)"
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Капча в формате Base64"),
            @ApiResponse(responseCode = "404", description = "Капча не найдена", content = @Content)
    })
    @GetMapping("/{id}/base64")
    public ResponseEntity<CaptchaBase64Dto> getCaptchaBase64(
            @Parameter(description = "ID капчи") @PathVariable Long id
    ) {
        return captchaService.getCaptchaBase64(id)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
