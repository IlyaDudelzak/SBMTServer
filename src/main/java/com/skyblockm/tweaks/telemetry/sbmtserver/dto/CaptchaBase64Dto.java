package com.skyblockm.tweaks.telemetry.sbmtserver.dto;

import com.skyblockm.tweaks.telemetry.sbmtserver.entity.CaptchaClass;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "Капча в формате Base64 (сырые байты карты и отрендеренное PNG-изображение)")
public record CaptchaBase64Dto(
        Long id,
        String exactHash,
        Long perceptualHash,
        CaptchaClass predictedClass,
        Float confidence,
        Boolean solvedSuccessfully,
        Instant createdAt,
        @Schema(description = "Сырые 16384 байта MapState.colors, закодированные в Base64")
        String rawBase64,
        @Schema(description = "Отрендеренное 128x128 PNG-изображение, закодированное в Base64")
        String imagePngBase64,
        @Schema(description = "Data URI (data:image/png;base64,...) для прямой вставки в тег <img>")
        String imageDataUri
) {}
