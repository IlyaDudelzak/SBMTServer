package com.skyblockm.tweaks.telemetry.sbmtserver.service;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.skyblockm.tweaks.telemetry.sbmtserver.entity.CaptchaClass;
import com.skyblockm.tweaks.telemetry.sbmtserver.util.MinecraftMapPalette;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.Map;

/**
 * Сервис проверки капчи с помощью ONNX-модели (ViT-Tiny классификатор карт Minecraft).
 *
 * Контракт модели:
 * - Вход:  'input'  float32 [1, 3, 128, 128] (RGB, ImageNet mean/std)
 * - Выход: 'output' float32 [1, 3]           (логиты: [CHESTS, PIGS, ZOMBIES])
 *
 * Если уверенность модели (max softmax) ниже порога (по умолчанию 40%) или картинка
 * является вырожденной (одноцветной/пустой), капча отбрасывается как спам.
 */
@Slf4j
@Service
public class CaptchaClassifierService {

    private static final long[] INPUT_SHAPE = {1, 3, MinecraftMapPalette.MAP_HEIGHT, MinecraftMapPalette.MAP_WIDTH};
    private static final float MEAN_R = 0.485f;
    private static final float MEAN_G = 0.456f;
    private static final float MEAN_B = 0.406f;
    private static final float STD_R = 0.229f;
    private static final float STD_G = 0.224f;
    private static final float STD_B = 0.225f;

    private static final CaptchaClass[] CLASS_MAPPING = {
            CaptchaClass.CHESTS,
            CaptchaClass.PIGS,
            CaptchaClass.ZOMBIES
    };

    private final ResourceLoader resourceLoader;
    private final boolean enabled;
    private final String modelPath;
    private final float minConfidence;
    private final int minUniqueColors;
    private final int intraOpThreads;

    private OrtEnvironment environment;
    private OrtSession session;
    private String inputName = "input";

    public record ClassificationResult(
            CaptchaClass predictedClass,
            float confidence,
            float[] probabilities,
            boolean validCaptcha,
            String rejectionReason,
            boolean cacheableRejection
    ) {
    }

    @Autowired
    public CaptchaClassifierService(
            ResourceLoader resourceLoader,
            @Value("${sbmt.captcha.spam.enabled:true}") boolean enabled,
            @Value("${sbmt.captcha.classifier.model-path:classpath:models/model.onnx}") String modelPath,
            @Value("${sbmt.captcha.spam.min-confidence:0.40}") float minConfidence,
            @Value("${sbmt.captcha.spam.min-unique-colors:4}") int minUniqueColors,
            @Value("${sbmt.captcha.classifier.threads:2}") int intraOpThreads
    ) {
        this.resourceLoader = resourceLoader;
        this.enabled = enabled;
        this.modelPath = modelPath;
        this.minConfidence = minConfidence;
        this.minUniqueColors = Math.max(1, minUniqueColors);
        this.intraOpThreads = intraOpThreads;
    }

    @PostConstruct
    public void init() {
        if (!enabled) {
            log.info("Проверка капч ONNX-моделью отключена (sbmt.captcha.spam.enabled=false).");
            return;
        }

        try {
            Resource resource = resourceLoader.getResource(modelPath);
            if (!resource.exists()) {
                throw new IllegalStateException("ONNX model resource not found: " + modelPath);
            }

            byte[] modelBytes;
            try (InputStream is = resource.getInputStream()) {
                modelBytes = is.readAllBytes();
            }

            this.environment = OrtEnvironment.getEnvironment();
            try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
                int threads = intraOpThreads > 0
                        ? intraOpThreads
                        : Math.min(4, Math.max(1, Runtime.getRuntime().availableProcessors()));
                options.setIntraOpNumThreads(threads);
                options.setInterOpNumThreads(1);
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
                this.session = environment.createSession(modelBytes, options);
            }

            if (!session.getInputNames().isEmpty()) {
                this.inputName = session.getInputNames().iterator().next();
            }

            log.info("ONNX-модель проверки капч загружена: path={}, size={} bytes, input={}, minConfidence={}, minUniqueColors={}",
                    modelPath, modelBytes.length, inputName, minConfidence, minUniqueColors);
        } catch (IOException | OrtException e) {
            throw new IllegalStateException("Failed to initialize ONNX captcha classifier from " + modelPath, e);
        }
    }

    @PreDestroy
    public void shutdown() {
        if (session != null) {
            try {
                session.close();
            } catch (OrtException e) {
                log.warn("Error closing ONNX session", e);
            }
        }
    }

    /**
     * Классифицирует сырые байты карты (16384 байта) и проверяет, является ли изображение реальной капчей.
     */
    public ClassificationResult classify(byte[] colors) {
        if (!enabled) {
            return new ClassificationResult(CaptchaClass.UNKNOWN, 1.0f, new float[0], true, null, false);
        }

        if (colors == null || colors.length != MinecraftMapPalette.MAP_BYTES) {
            return new ClassificationResult(
                    CaptchaClass.UNKNOWN, 0.0f, new float[0], false, "INVALID_SIZE", true
            );
        }

        // Быстрая защита от вырожденного спама (пустые/одноцветные карты)
        int uniqueColors = MinecraftMapPalette.countUniqueRgbColors(colors);
        if (uniqueColors < minUniqueColors) {
            return new ClassificationResult(
                    CaptchaClass.UNKNOWN, 0.0f, new float[0], false, "LOW_COLOR_DIVERSITY", true
            );
        }

        if (session == null || environment == null) {
            log.error("ONNX session is not initialized; rejecting captcha safely.");
            return new ClassificationResult(
                    CaptchaClass.UNKNOWN, 0.0f, new float[0], false, "MODEL_UNAVAILABLE", false
            );
        }

        float[] inputTensorData = preprocessColors(colors);
        try (OnnxTensor inputTensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(inputTensorData), INPUT_SHAPE);
             OrtSession.Result result = session.run(Map.of(inputName, inputTensor))) {

            float[][] outputBatch = (float[][]) result.get(0).getValue();
            if (outputBatch == null || outputBatch.length == 0 || outputBatch[0].length < CLASS_MAPPING.length) {
                return new ClassificationResult(
                        CaptchaClass.UNKNOWN, 0.0f, new float[0], false, "INVALID_MODEL_OUTPUT", false
                );
            }

            float[] logits = outputBatch[0];
            float[] probs = softmax(logits);
            int bestIdx = argmax(probs);
            float confidence = probs[bestIdx];
            CaptchaClass predicted = bestIdx < CLASS_MAPPING.length
                    ? CLASS_MAPPING[bestIdx]
                    : CaptchaClass.UNKNOWN;

            boolean valid = Float.isFinite(confidence) && confidence >= minConfidence;
            return new ClassificationResult(
                    predicted,
                    confidence,
                    probs,
                    valid,
                    valid ? null : "LOW_CONFIDENCE",
                    !valid
            );
        } catch (OrtException e) {
            log.error("ONNX inference failed during captcha verification", e);
            return new ClassificationResult(
                    CaptchaClass.UNKNOWN, 0.0f, new float[0], false, "INFERENCE_ERROR", false
            );
        }
    }

    public float getMinConfidence() {
        return minConfidence;
    }

    public boolean isEnabled() {
        return enabled;
    }

    static float[] preprocessColors(byte[] colors) {
        int planeSize = MinecraftMapPalette.MAP_BYTES;
        float[] input = new float[3 * planeSize];
        for (int i = 0; i < planeSize; i++) {
            int rgb = MinecraftMapPalette.toRgb(colors[i]);
            float r = ((rgb >>> 16) & 0xFF) / 255.0f;
            float g = ((rgb >>> 8) & 0xFF) / 255.0f;
            float b = (rgb & 0xFF) / 255.0f;

            input[i] = (r - MEAN_R) / STD_R;
            input[planeSize + i] = (g - MEAN_G) / STD_G;
            input[2 * planeSize + i] = (b - MEAN_B) / STD_B;
        }
        return input;
    }

    static float[] softmax(float[] logits) {
        float max = Float.NEGATIVE_INFINITY;
        for (float v : logits) {
            if (v > max) {
                max = v;
            }
        }
        double sum = 0.0;
        double[] exps = new double[logits.length];
        for (int i = 0; i < logits.length; i++) {
            exps[i] = Math.exp(logits[i] - max);
            sum += exps[i];
        }
        float[] probs = new float[logits.length];
        for (int i = 0; i < logits.length; i++) {
            probs[i] = (float) (exps[i] / sum);
        }
        return probs;
    }

    private static int argmax(float[] values) {
        int bestIdx = 0;
        for (int i = 1; i < values.length; i++) {
            if (values[i] > values[bestIdx]) {
                bestIdx = i;
            }
        }
        return bestIdx;
    }
}
