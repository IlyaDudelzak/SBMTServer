package com.skyblockm.tweaks.telemetry.sbmtserver.service;

import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaBase64Dto;
import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaResponseDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaUploadDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.entity.CaptchaClass;
import com.skyblockm.tweaks.telemetry.sbmtserver.entity.CaptchaPicture;
import com.skyblockm.tweaks.telemetry.sbmtserver.repository.CaptchaRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class CaptchaService {

    private final CaptchaRepository captchaRepository;

    // Порог уверенности: всё, что ниже 0.85 — считаем "сложным случаем" и сохраняем приоритетно
    private static final float LOW_CONFIDENCE_THRESHOLD = 0.85f;

    // Максимальное отличие в битах (из 64) для признания картинок визуальными дубликатами
    private static final int MAX_HAMMING_DISTANCE = 3;

    private static final int[][] BASE_COLORS = {
            {0, 0, 0}, {127, 178, 56}, {247, 233, 163}, {199, 199, 199}, {255, 0, 0},
            {160, 160, 255}, {167, 167, 167}, {0, 124, 0}, {255, 255, 255}, {164, 168, 184},
            {151, 109, 77}, {112, 112, 112}, {64, 64, 255}, {143, 119, 72}, {255, 252, 245},
            {216, 127, 51}, {178, 76, 216}, {102, 153, 216}, {229, 229, 51}, {127, 204, 25},
            {242, 127, 165}, {76, 76, 76}, {153, 153, 153}, {76, 127, 153}, {127, 63, 178},
            {51, 76, 178}, {102, 76, 51}, {102, 127, 51}, {153, 51, 51}, {25, 25, 25},
            {250, 238, 77}, {92, 219, 213}, {74, 128, 255}, {0, 217, 58}, {129, 86, 49},
            {112, 2, 0}, {209, 177, 161}, {159, 82, 36}, {149, 87, 108}, {112, 108, 138},
            {186, 133, 36}, {103, 117, 53}, {160, 77, 78}, {57, 41, 35}, {135, 107, 98},
            {87, 92, 92}, {122, 73, 88}, {76, 62, 92}, {76, 50, 35}, {76, 82, 42},
            {142, 60, 46}, {37, 22, 16}, {189, 48, 49}, {148, 63, 97}, {92, 25, 29},
            {22, 126, 134}, {58, 142, 140}, {86, 44, 62}, {20, 180, 133}, {100, 100, 100},
            {216, 175, 147}, {127, 167, 150}
    };

    private static final float[] MULTIPLIERS = {0.705f, 0.862f, 1.0f, 0.529f};
    private static final int[] COLOR_PALETTE = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            int baseColorId = i >>> 2;
            int shadeId = i & 3;

            if (baseColorId < BASE_COLORS.length) {
                int[] base = BASE_COLORS[baseColorId];
                float mult = MULTIPLIERS[shadeId];
                int r = Math.clamp(Math.round(base[0] * mult), 0, 255);
                int g = Math.clamp(Math.round(base[1] * mult), 0, 255);
                int b = Math.clamp(Math.round(base[2] * mult), 0, 255);
                COLOR_PALETTE[i] = (r << 16) | (g << 8) | b;
            } else {
                COLOR_PALETTE[i] = 0;
            }
        }
    }

    /**
     * Принимает капчу от мода, проверяет на дубликаты и решает, нужно ли сохранять её в БД.
     *
     * @return true, если картинка была сохранена, false — если отброшена как дубликат.
     */
    @Transactional
    public boolean processAndSaveCaptcha(CaptchaUploadDto dto) {
        byte[] colors = dto.colors();

        // 1. Считаем точный SHA-256 хеш
        String exactHash = calculateSha256(colors);
        if (captchaRepository.existsByExactHash(exactHash)) {
            log.debug("Точный дубликат капчи (SHA-256: {}), пропускаем.", exactHash);
            return false;
        }

        // 2. Считаем 64-битный перцептивный хеш (устойчивый к сдвигу цвета/яркости)
        long pHash = calculatePerceptualHash(colors);

        // 3. Проверяем, является ли этот случай интересным для дообучения нейросети
        boolean isHardCase = dto.predictedClass() == CaptchaClass.UNKNOWN
                || dto.confidence() < LOW_CONFIDENCE_THRESHOLD
                || Boolean.FALSE.equals(dto.solvedSuccessfully());

        // 4. Проверяем визуальные дубликаты (с учетом небольшого цветового сдвига)
        boolean isVisualDuplicate = captchaRepository.existsVisualDuplicate(pHash, MAX_HAMMING_DISTANCE);

        // Если это визуальный дубликат И нейронка в нем уверена — не засоряем базу
        if (isVisualDuplicate && !isHardCase) {
            log.debug("Визуальный дубликат (pHash: {}, conf: {}), пропускаем.", pHash, dto.confidence());
            return false;
        }

        // 5. Сохраняем новую уникальную или сложную картинку
        CaptchaPicture picture = CaptchaPicture.builder()
                .colors(colors)
                .exactHash(exactHash)
                .perceptualHash(pHash)
                .predictedClass(dto.predictedClass())
                .confidence(dto.confidence())
                .solvedSuccessfully(dto.solvedSuccessfully())
                .build();

        captchaRepository.save(picture);
        log.info("Сохранена новая капча: id={}, class={}, confidence={}, hardCase={}",
                picture.getId(), picture.getPredictedClass(), picture.getConfidence(), isHardCase);

        return true;
    }

    /**
     * Принимает пачку капч (до 9 штук), обрабатывает каждую и сохраняет уникальные/сложные.
     *
     * @return количество сохраненных капч.
     */
    @Transactional
    public int processAndSaveCaptchas(List<CaptchaUploadDto> dtoList) {
        if (dtoList == null || dtoList.isEmpty()) {
            return 0;
        }
        int savedCount = 0;
        for (CaptchaUploadDto dto : dtoList) {
            if (processAndSaveCaptcha(dto)) {
                savedCount++;
            }
        }
        return savedCount;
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
        if (colors == null || colors.length != 16384) {
            return new byte[0];
        }

        BufferedImage image = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);

        for (int y = 0; y < 128; y++) {
            for (int x = 0; x < 128; x++) {
                int colorIndex = colors[y * 128 + x] & 0xFF;
                image.setRGB(x, y, COLOR_PALETTE[colorIndex]);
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