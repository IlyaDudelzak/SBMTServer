package com.skyblockm.tweaks.telemetry.sbmtserver.service;

import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaBase64Dto;
import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaResponseDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaUploadDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.entity.CaptchaClass;
import com.skyblockm.tweaks.telemetry.sbmtserver.entity.CaptchaPicture;
import com.skyblockm.tweaks.telemetry.sbmtserver.repository.CaptchaRepository;
import com.skyblockm.tweaks.telemetry.sbmtserver.util.MinecraftMapPalette;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
public class CaptchaService {

    private final CaptchaRepository captchaRepository;
    private final CaptchaClassifierService captchaClassifierService;
    private final Duration rejectedCacheTtl;
    private final int maxRejectedCacheEntries;

    // Кэш недавно отброшенных спам-хешей, чтобы не прогонять ONNX повторно при спам-флуде одной картинкой
    private final ConcurrentHashMap<String, Instant> rejectedHashes = new ConcurrentHashMap<>();

    // Порог уверенности: всё, что ниже 0.85 — считаем "сложным случаем" и сохраняем приоритетно
    private static final float LOW_CONFIDENCE_THRESHOLD = 0.85f;

    // Максимальное отличие в битах (из 64) для признания картинок визуальными дубликатами
    private static final int MAX_HAMMING_DISTANCE = 3;

    public enum CaptchaUploadResult {
        SAVED,
        DUPLICATE_IGNORED,
        REJECTED_NOT_CAPTCHA
    }

    public record BatchUploadResult(int total, int saved, int duplicates, int rejected) {
        public int ignored() {
            return duplicates + rejected;
        }
    }

    @Autowired
    public CaptchaService(
            CaptchaRepository captchaRepository,
            CaptchaClassifierService captchaClassifierService,
            @Value("${sbmt.captcha.spam.rejected-cache-ttl-seconds:600}") long rejectedCacheTtlSeconds,
            @Value("${sbmt.captcha.spam.max-rejected-cache-entries:10000}") int maxRejectedCacheEntries
    ) {
        this.captchaRepository = captchaRepository;
        this.captchaClassifierService = captchaClassifierService;
        this.rejectedCacheTtl = Duration.ofSeconds(Math.max(0, rejectedCacheTtlSeconds));
        this.maxRejectedCacheEntries = Math.max(100, maxRejectedCacheEntries);
    }

    /**
     * Принимает капчу от мода, проверяет на реальность капчи и дубликаты и решает, нужно ли сохранять её в БД.
     *
     * @return true, если картинка была сохранена, false — если отброшена как дубликат или не-капча.
     */
    @Transactional
    public boolean processAndSaveCaptcha(CaptchaUploadDto dto) {
        return processAndSaveCaptchaDetailed(dto) == CaptchaUploadResult.SAVED;
    }

    /**
     * Принимает капчу от мода с детализированным результатом обработки.
     */
    @Transactional
    public CaptchaUploadResult processAndSaveCaptchaDetailed(CaptchaUploadDto dto) {
        byte[] colors = dto.colors();

        // 1. Считаем точный SHA-256 хеш
        String exactHash = calculateSha256(colors);
        if (captchaRepository.existsByExactHash(exactHash)) {
            log.debug("Точный дубликат капчи (SHA-256: {}), пропускаем.", exactHash);
            return CaptchaUploadResult.DUPLICATE_IGNORED;
        }

        // 2. Быстрая проверка кэша недавно отброшенных спам-картинок
        if (isRecentlyRejected(exactHash)) {
            log.debug("Повторно отброшена спам-картинка из кэша (SHA-256: {}).", exactHash);
            return CaptchaUploadResult.REJECTED_NOT_CAPTCHA;
        }

        // 3. Проверка ONNX-моделью, что это действительно реальная капча (уверенность >= 40%)
        CaptchaClassifierService.ClassificationResult verification = captchaClassifierService.classify(colors);
        if (!verification.validCaptcha()) {
            if (verification.cacheableRejection()) {
                cacheRejectedHash(exactHash);
            }
            log.info("Капча отброшена защитой от спама: reason={}, modelClass={}, modelConfidence={}",
                    verification.rejectionReason(), verification.predictedClass(), verification.confidence());
            return CaptchaUploadResult.REJECTED_NOT_CAPTCHA;
        }

        // 4. Считаем 64-битный перцептивный хеш (устойчивый к сдвигу цвета/яркости)
        long pHash = calculatePerceptualHash(colors);

        // 5. Проверяем, является ли этот случай интересным для дообучения нейросети
        boolean isHardCase = dto.predictedClass() == CaptchaClass.UNKNOWN
                || dto.confidence() < LOW_CONFIDENCE_THRESHOLD
                || Boolean.FALSE.equals(dto.solvedSuccessfully());

        // 6. Проверяем визуальные дубликаты (с учетом небольшого цветового сдвига)
        boolean isVisualDuplicate = captchaRepository.existsVisualDuplicate(pHash, MAX_HAMMING_DISTANCE);

        // Если это визуальный дубликат И нейронка в нем уверена — не засоряем базу
        if (isVisualDuplicate && !isHardCase) {
            log.debug("Визуальный дубликат (pHash: {}, conf: {}), пропускаем.", pHash, dto.confidence());
            return CaptchaUploadResult.DUPLICATE_IGNORED;
        }

        // 7. Сохраняем новую уникальную или сложную картинку
        CaptchaPicture picture = CaptchaPicture.builder()
                .colors(colors)
                .exactHash(exactHash)
                .perceptualHash(pHash)
                .predictedClass(dto.predictedClass())
                .confidence(dto.confidence())
                .solvedSuccessfully(dto.solvedSuccessfully())
                .build();

        captchaRepository.save(picture);
        log.info("Сохранена новая капча: id={}, class={}, confidence={}, modelClass={}, modelConfidence={}, hardCase={}",
                picture.getId(), picture.getPredictedClass(), picture.getConfidence(),
                verification.predictedClass(), verification.confidence(), isHardCase);

        return CaptchaUploadResult.SAVED;
    }

    /**
     * Принимает пачку капч (до 9 штук), обрабатывает каждую и сохраняет уникальные/сложные.
     *
     * @return количество сохраненных капч.
     */
    @Transactional
    public int processAndSaveCaptchas(List<CaptchaUploadDto> dtoList) {
        return processAndSaveCaptchasDetailed(dtoList).saved();
    }

    /**
     * Принимает пачку капч (до 9 штук) и возвращает подробную статистику обработки.
     */
    @Transactional
    public BatchUploadResult processAndSaveCaptchasDetailed(List<CaptchaUploadDto> dtoList) {
        if (dtoList == null || dtoList.isEmpty()) {
            return new BatchUploadResult(0, 0, 0, 0);
        }
        int saved = 0;
        int duplicates = 0;
        int rejected = 0;
        for (CaptchaUploadDto dto : dtoList) {
            CaptchaUploadResult result = processAndSaveCaptchaDetailed(dto);
            switch (result) {
                case SAVED -> saved++;
                case DUPLICATE_IGNORED -> duplicates++;
                case REJECTED_NOT_CAPTCHA -> rejected++;
            }
        }
        return new BatchUploadResult(dtoList.size(), saved, duplicates, rejected);
    }

    public void clearRejectedCache() {
        rejectedHashes.clear();
    }

    /**
     * Получить картинку по ID (например, для просмотра или скачивания).
     */
    @Transactional(readOnly = true)
    public Optional<CaptchaPicture> getById(Long id) {
        return captchaRepository.findById(id);
    }

    /**
     * Получить страницу капч с фильтрацией по сложным случаям и классу.
     */
    @Transactional(readOnly = true)
    public Page<CaptchaResponseDto> getCaptchas(
            int page,
            int size,
            boolean hardCasesOnly,
            CaptchaClass predictedClass,
            boolean includeColors
    ) {
        int safePage = Math.max(0, page);
        int safeSize = Math.clamp(size, 1, 100);
        PageRequest pageRequest = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt"));

        Page<CaptchaPicture> entities;
        if (predictedClass != null) {
            if (hardCasesOnly && predictedClass != CaptchaClass.UNKNOWN) {
                entities = captchaRepository.findByPredictedClassAndConfidenceLessThanOrderByCreatedAtDesc(
                        predictedClass, LOW_CONFIDENCE_THRESHOLD, pageRequest
                );
            } else {
                entities = captchaRepository.findByPredictedClassOrderByCreatedAtDesc(predictedClass, pageRequest);
            }
        } else if (hardCasesOnly) {
            entities = captchaRepository.findByConfidenceLessThanOrPredictedClassOrderByCreatedAtDesc(
                    LOW_CONFIDENCE_THRESHOLD, CaptchaClass.UNKNOWN, pageRequest
            );
        } else {
            entities = captchaRepository.findAllByOrderByCreatedAtDesc(pageRequest);
        }

        return entities.map(entity -> CaptchaResponseDto.fromEntity(entity, includeColors));
    }

    /**
     * Получить DTO капчи по ID.
     */
    @Transactional(readOnly = true)
    public Optional<CaptchaResponseDto> getCaptchaDtoById(Long id, boolean includeColors) {
        return captchaRepository.findById(id)
                .map(entity -> CaptchaResponseDto.fromEntity(entity, includeColors));
    }

    /**
     * Получить сырые байты (16384 байта MapState.colors) по ID капчи.
     */
    @Transactional(readOnly = true)
    public Optional<byte[]> getRawColors(Long id) {
        return captchaRepository.findById(id)
                .map(CaptchaPicture::getColors)
                .filter(colors -> colors != null && colors.length > 0);
    }

    /**
     * Получить капчу в формате PNG-изображения (128x128) по ID.
     */
    @Transactional(readOnly = true)
    public Optional<byte[]> getCaptchaPng(Long id) {
        byte[] png = renderCaptchaPng(id);
        return png.length > 0 ? Optional.of(png) : Optional.empty();
    }

    /**
     * Получить капчу в формате Base64 (сырые байты + PNG + Data URI) по ID.
     */
    @Transactional(readOnly = true)
    public Optional<CaptchaBase64Dto> getCaptchaBase64(Long id) {
        return captchaRepository.findById(id).map(entity -> {
            byte[] colors = entity.getColors();
            String rawBase64 = (colors != null && colors.length > 0)
                    ? Base64.getEncoder().encodeToString(colors)
                    : null;

            byte[] pngBytes = renderCaptchaPng(colors);
            String imagePngBase64 = pngBytes.length > 0
                    ? Base64.getEncoder().encodeToString(pngBytes)
                    : null;
            String imageDataUri = imagePngBase64 != null
                    ? "data:image/png;base64," + imagePngBase64
                    : null;

            return new CaptchaBase64Dto(
                    entity.getId(),
                    entity.getExactHash(),
                    entity.getPerceptualHash(),
                    entity.getPredictedClass(),
                    entity.getConfidence(),
                    entity.getSolvedSuccessfully(),
                    entity.getCreatedAt(),
                    rawBase64,
                    imagePngBase64,
                    imageDataUri
            );
        });
    }

    /**
     * Отрендерить капчу в PNG-байты (128x128) по ID.
     */
    @Transactional(readOnly = true)
    public byte[] renderCaptchaPng(Long id) {
        CaptchaPicture picture = captchaRepository.findById(id).orElse(null);
        if (picture == null) {
            return new byte[0];
        }
        return renderCaptchaPng(picture.getColors());
    }

    /**
     * Отрендерить сырые байты карты Minecraft (16384 байта) в PNG (128x128).
     */
    public byte[] renderCaptchaPng(byte[] colors) {
        if (colors == null || colors.length != MinecraftMapPalette.MAP_BYTES) {
            return new byte[0];
        }

        BufferedImage image = new BufferedImage(
                MinecraftMapPalette.MAP_WIDTH, MinecraftMapPalette.MAP_HEIGHT, BufferedImage.TYPE_INT_RGB
        );

        for (int y = 0; y < MinecraftMapPalette.MAP_HEIGHT; y++) {
            for (int x = 0; x < MinecraftMapPalette.MAP_WIDTH; x++) {
                image.setRGB(x, y, MinecraftMapPalette.toRgb(colors[y * MinecraftMapPalette.MAP_WIDTH + x]));
            }
        }

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", baos);
            return baos.toByteArray();
        } catch (IOException e) {
            log.error("Failed to render captcha PNG", e);
            return new byte[0];
        }
    }

    /**
     * Получить список всех "проблемных" капч, где нейронка сомневалась или выдала UNKNOWN.
     */
    @Transactional(readOnly = true)
    public List<CaptchaPicture> getHardCasesForTraining() {
        return captchaRepository.findByConfidenceLessThanOrPredictedClassOrderByCreatedAtDesc(
                LOW_CONFIDENCE_THRESHOLD,
                CaptchaClass.UNKNOWN
        );
    }

    /**
     * Вычисляет 64-битный перцептивный хеш (aHash) для карты 128x128.
     * Отбрасывает младшие 2 бита яркости каждого пикселя, чтобы игнорировать цветовой шум сервера.
     */
    public long calculatePerceptualHash(byte[] colors) {
        double[] blockAverages = new double[64];
        double totalSum = 0;

        // Разбиваем карту 128x128 на 64 блока (сетка 8x8, каждый блок по 16x16 пикселей)
        for (int blockY = 0; blockY < 8; blockY++) {
            for (int blockX = 0; blockX < 8; blockX++) {
                int sum = 0;
                for (int y = 0; y < 16; y++) {
                    int rowOffset = (blockY * 16 + y) * 128 + (blockX * 16);
                    for (int x = 0; x < 16; x++) {
                        int unsignedByte = colors[rowOffset + x] & 0xFF;
                        // В MapState младшие 2 бита — это оттенок (0..3), старшие 6 бит — ID базового цвета
                        int baseColorId = unsignedByte >>> 2;
                        sum += baseColorId;
                    }
                }
                double blockAvg = sum / 256.0;
                blockAverages[blockY * 8 + blockX] = blockAvg;
                totalSum += blockAvg;
            }
        }

        double globalAvg = totalSum / 64.0;
        long hash = 0L;

        for (int i = 0; i < 64; i++) {
            if (blockAverages[i] >= globalAvg) {
                hash |= (1L << i);
            }
        }
        return hash;
    }

    private boolean isRecentlyRejected(String exactHash) {
        if (rejectedCacheTtl.isZero()) {
            return false;
        }
        Instant expiresAt = rejectedHashes.get(exactHash);
        if (expiresAt == null) {
            return false;
        }
        if (Instant.now().isAfter(expiresAt)) {
            rejectedHashes.remove(exactHash, expiresAt);
            return false;
        }
        return true;
    }

    private void cacheRejectedHash(String exactHash) {
        if (rejectedCacheTtl.isZero()) {
            return;
        }
        Instant now = Instant.now();
        if (rejectedHashes.size() >= maxRejectedCacheEntries) {
            rejectedHashes.entrySet().removeIf(entry -> now.isAfter(entry.getValue()));
            if (rejectedHashes.size() >= maxRejectedCacheEntries) {
                rejectedHashes.clear();
            }
        }
        rejectedHashes.put(exactHash, now.plus(rejectedCacheTtl));
    }

    /**
     * Вычисляет SHA-256 в виде hex-строки (64 символа).
     */
    private String calculateSha256(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(data);
            return HexFormat.of().formatHex(hashBytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}
