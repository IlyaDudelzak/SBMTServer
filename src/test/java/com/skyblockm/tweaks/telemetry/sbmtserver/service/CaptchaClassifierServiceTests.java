package com.skyblockm.tweaks.telemetry.sbmtserver.service;

import com.skyblockm.tweaks.telemetry.sbmtserver.entity.CaptchaClass;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class CaptchaClassifierServiceTests {

    private static CaptchaClassifierService classifier;

    @BeforeAll
    static void initClassifier() {
        classifier = new CaptchaClassifierService(
                new DefaultResourceLoader(),
                true,
                "classpath:models/model.onnx",
                0.40f,
                4,
                2
        );
        classifier.init();
    }

    @AfterAll
    static void closeClassifier() {
        if (classifier != null) {
            classifier.shutdown();
        }
    }

    @Test
    void realChestsSample_shouldBeAcceptedWithHighConfidence() throws Exception {
        byte[] colors = new ClassPathResource("captchas/sample_chests.bin").getContentAsByteArray();
        CaptchaClassifierService.ClassificationResult result = classifier.classify(colors);

        assertTrue(result.validCaptcha(), "Real CHESTS captcha should be accepted, got: " + result);
        assertEquals(CaptchaClass.CHESTS, result.predictedClass());
        assertTrue(result.confidence() >= 0.40f, "Expected confidence >= 0.40, got " + result.confidence());
        assertNull(result.rejectionReason());
    }

    @Test
    void realPigsSample_shouldBeAcceptedWithHighConfidence() throws Exception {
        byte[] colors = new ClassPathResource("captchas/sample_pigs.bin").getContentAsByteArray();
        CaptchaClassifierService.ClassificationResult result = classifier.classify(colors);

        assertTrue(result.validCaptcha(), "Real PIGS captcha should be accepted, got: " + result);
        assertEquals(CaptchaClass.PIGS, result.predictedClass());
        assertTrue(result.confidence() >= 0.40f, "Expected confidence >= 0.40, got " + result.confidence());
    }

    @Test
    void realZombiesSample_shouldBeAcceptedWithHighConfidence() throws Exception {
        byte[] colors = new ClassPathResource("captchas/sample_zombies.bin").getContentAsByteArray();
        CaptchaClassifierService.ClassificationResult result = classifier.classify(colors);

        assertTrue(result.validCaptcha(), "Real ZOMBIES captcha should be accepted, got: " + result);
        assertEquals(CaptchaClass.ZOMBIES, result.predictedClass());
        assertTrue(result.confidence() >= 0.40f, "Expected confidence >= 0.40, got " + result.confidence());
    }

    @Test
    void blankAllZeroImage_shouldBeRejected() {
        byte[] blank = new byte[16384];
        CaptchaClassifierService.ClassificationResult result = classifier.classify(blank);

        assertFalse(result.validCaptcha());
        assertEquals("LOW_COLOR_DIVERSITY", result.rejectionReason());
    }

    @Test
    void solidSingleColorImage_shouldBeRejected() {
        byte[] solid = new byte[16384];
        Arrays.fill(solid, (byte) 18);
        CaptchaClassifierService.ClassificationResult result = classifier.classify(solid);

        assertFalse(result.validCaptcha());
        assertEquals("LOW_COLOR_DIVERSITY", result.rejectionReason());
    }

    @Test
    void outOfPaletteIndicesRenderingOnlyBlack_shouldBeRejected() {
        byte[] invalidBlack = new byte[16384];
        for (int i = 0; i < invalidBlack.length; i++) {
            // Indices 0..3 and 248..255 all render as black (0x000000)
            invalidBlack[i] = (byte) (248 + (i % 8));
        }
        CaptchaClassifierService.ClassificationResult result = classifier.classify(invalidBlack);

        assertFalse(result.validCaptcha());
        assertEquals("LOW_COLOR_DIVERSITY", result.rejectionReason());
    }

    @Test
    void invalidByteLength_shouldBeRejected() {
        CaptchaClassifierService.ClassificationResult result = classifier.classify(new byte[100]);
        assertFalse(result.validCaptcha());
        assertEquals("INVALID_SIZE", result.rejectionReason());
    }

    @Test
    void strictConfidenceThreshold_shouldRejectLowConfidencePrediction() throws Exception {
        CaptchaClassifierService strictClassifier = new CaptchaClassifierService(
                new DefaultResourceLoader(),
                true,
                "classpath:models/model.onnx",
                0.99999f,
                4,
                2
        );
        strictClassifier.init();
        try {
            byte[] colors = new ClassPathResource("captchas/sample_pigs.bin").getContentAsByteArray();
            CaptchaClassifierService.ClassificationResult result = strictClassifier.classify(colors);

            assertFalse(result.validCaptcha());
            assertEquals("LOW_CONFIDENCE", result.rejectionReason());
            assertTrue(result.confidence() < 0.99999f);
        } finally {
            strictClassifier.shutdown();
        }
    }
}
