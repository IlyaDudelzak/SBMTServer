package com.skyblockm.tweaks.telemetry.sbmtserver;

import com.skyblockm.tweaks.telemetry.sbmtserver.controller.CaptchaController;
import com.skyblockm.tweaks.telemetry.sbmtserver.entity.CaptchaClass;
import com.skyblockm.tweaks.telemetry.sbmtserver.entity.CaptchaPicture;
import com.skyblockm.tweaks.telemetry.sbmtserver.repository.CaptchaRepository;
import com.skyblockm.tweaks.telemetry.sbmtserver.service.CaptchaClassifierService;
import com.skyblockm.tweaks.telemetry.sbmtserver.service.CaptchaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(CaptchaController.class)
@Import(CaptchaService.class)
class CaptchaFormatEndpointsTests {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CaptchaRepository captchaRepository;

    @MockitoBean
    private CaptchaClassifierService captchaClassifierService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private byte[] sampleColors;
    private CaptchaPicture samplePicture;

    @BeforeEach
    void setUp() {
        sampleColors = new byte[16384];
        for (int i = 0; i < sampleColors.length; i++) {
            sampleColors[i] = (byte) ((i * 7 + 13) % 248);
        }
        samplePicture = CaptchaPicture.builder()
                .id(42L)
                .colors(sampleColors)
                .exactHash("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef")
                .perceptualHash(123456789L)
                .predictedClass(CaptchaClass.PIGS)
                .confidence(0.92f)
                .solvedSuccessfully(true)
                .createdAt(Instant.parse("2026-01-01T12:00:00Z"))
                .build();
    }

    @Test
    void whenGettingCaptchaList_shouldReturnPaginatedResponse() throws Exception {
        when(captchaRepository.findAllByOrderByCreatedAtDesc(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(samplePicture)));

        mockMvc.perform(get("/api/v1/captcha")
                        .param("page", "0")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(42))
                .andExpect(jsonPath("$.content[0].predictedClass").value("PIGS"))
                .andExpect(jsonPath("$.content[0].colorsBase64").doesNotExist());
    }

    @Test
    void whenGettingCaptchaListFilteredByClassAndIncludeColors_shouldIncludeBase64() throws Exception {
        when(captchaRepository.findByPredictedClassOrderByCreatedAtDesc(eq(CaptchaClass.PIGS), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(samplePicture)));

        mockMvc.perform(get("/api/v1/captcha")
                        .param("predictedClass", "PIGS")
                        .param("includeColors", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(42))
                .andExpect(jsonPath("$.content[0].colorsBase64").value(Base64.getEncoder().encodeToString(sampleColors)));
    }

    @Test
    void whenGettingCaptchaById_shouldReturnMetadataAndBase64() throws Exception {
        when(captchaRepository.findById(42L)).thenReturn(Optional.of(samplePicture));

        mockMvc.perform(get("/api/v1/captcha/42"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.predictedClass").value("PIGS"))
                .andExpect(jsonPath("$.colorsBase64").value(Base64.getEncoder().encodeToString(sampleColors)));
    }

    @Test
    void whenGettingCaptchaImage_shouldReturnValid128x128Png() throws Exception {
        when(captchaRepository.findById(42L)).thenReturn(Optional.of(samplePicture));

        MvcResult result = mockMvc.perform(get("/api/v1/captcha/42/image"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andReturn();

        byte[] pngBytes = result.getResponse().getContentAsByteArray();
        assertTrue(pngBytes.length > 8);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(pngBytes));
        assertNotNull(image);
        assertEquals(128, image.getWidth());
        assertEquals(128, image.getHeight());
    }

    @Test
    void whenGettingCaptchaRaw_shouldReturnExact16384Bytes() throws Exception {
        when(captchaRepository.findById(42L)).thenReturn(Optional.of(samplePicture));

        MvcResult result = mockMvc.perform(get("/api/v1/captcha/42/raw"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM))
                .andExpect(header().string("Content-Length", "16384"))
                .andReturn();

        byte[] rawBytes = result.getResponse().getContentAsByteArray();
        assertArrayEquals(sampleColors, rawBytes);
    }

    @Test
    void whenGettingCaptchaBase64_shouldReturnRawAndPngBase64() throws Exception {
        when(captchaRepository.findById(42L)).thenReturn(Optional.of(samplePicture));

        MvcResult result = mockMvc.perform(get("/api/v1/captcha/42/base64"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.predictedClass").value("PIGS"))
                .andExpect(jsonPath("$.rawBase64").isNotEmpty())
                .andExpect(jsonPath("$.imagePngBase64").isNotEmpty())
                .andExpect(jsonPath("$.imageDataUri").isNotEmpty())
                .andReturn();

        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        byte[] decodedRaw = Base64.getDecoder().decode(body.get("rawBase64").asText());
        assertArrayEquals(sampleColors, decodedRaw);

        String imagePngBase64 = body.get("imagePngBase64").asText();
        assertEquals("data:image/png;base64," + imagePngBase64, body.get("imageDataUri").asText());

        byte[] decodedPng = Base64.getDecoder().decode(imagePngBase64);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(decodedPng));
        assertNotNull(image);
        assertEquals(128, image.getWidth());
        assertEquals(128, image.getHeight());
    }

    @Test
    void whenCaptchaNotFound_allFormatEndpointsShouldReturn404() throws Exception {
        when(captchaRepository.findById(999L)).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/v1/captcha/999")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/captcha/999/image")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/captcha/999/raw")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/captcha/999/base64")).andExpect(status().isNotFound());
    }
}
