package com.skyblockm.tweaks.telemetry.sbmtserver;

import com.skyblockm.tweaks.telemetry.sbmtserver.controller.CaptchaController;
import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaBatchUploadDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaUploadDto;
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
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(CaptchaController.class)
@Import(CaptchaService.class)
class CaptchaSpamProtectionTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CaptchaService captchaService;

    @MockitoBean
    private CaptchaRepository captchaRepository;

    @MockitoBean
    private CaptchaClassifierService captchaClassifierService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        captchaService.clearRejectedCache();
    }

    private CaptchaUploadDto createPayload(byte seed) {
        byte[] colors = new byte[16384];
        for (int i = 0; i < colors.length; i++) {
            colors[i] = (byte) ((seed * 37 + i) % 240 + 4);
        }
        return new CaptchaUploadDto(colors, CaptchaClass.PIGS, 0.7f, true);
    }

    @Test
    void singleUpload_whenClassifierConfidenceBelow40Percent_shouldRejectAndNotSave() throws Exception {
        CaptchaUploadDto dto = createPayload((byte) 1);
        when(captchaRepository.existsByExactHash(any())).thenReturn(false);
        when(captchaClassifierService.classify(any())).thenReturn(
                new CaptchaClassifierService.ClassificationResult(
                        CaptchaClass.PIGS, 0.39f, new float[]{0.30f, 0.39f, 0.31f},
                        false, "LOW_CONFIDENCE", true
                )
        );

        mockMvc.perform(post("/api/v1/captcha")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(dto)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED_NOT_CAPTCHA"));

        verify(captchaRepository, never()).save(any());

        // Second submission of the exact same rejected spam image should hit rejected cache without re-running ONNX
        mockMvc.perform(post("/api/v1/captcha")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(dto)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED_NOT_CAPTCHA"));

        verify(captchaClassifierService, times(1)).classify(any());
    }

    @Test
    void singleUpload_whenClassifierAccepts_shouldSave() throws Exception {
        CaptchaUploadDto dto = createPayload((byte) 2);
        when(captchaRepository.existsByExactHash(any())).thenReturn(false);
        when(captchaRepository.existsVisualDuplicate(anyLong(), anyInt())).thenReturn(false);
        when(captchaRepository.save(any(CaptchaPicture.class))).thenAnswer(inv -> inv.getArgument(0));
        when(captchaClassifierService.classify(any())).thenReturn(
                new CaptchaClassifierService.ClassificationResult(
                        CaptchaClass.PIGS, 0.88f, new float[]{0.05f, 0.88f, 0.07f},
                        true, null, false
                )
        );

        mockMvc.perform(post("/api/v1/captcha")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(dto)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("SAVED"));

        verify(captchaRepository, times(1)).save(any());
    }

    @Test
    void singleUpload_whenExactDuplicate_shouldSkipClassifier() throws Exception {
        CaptchaUploadDto dto = createPayload((byte) 3);
        when(captchaRepository.existsByExactHash(any())).thenReturn(true);

        mockMvc.perform(post("/api/v1/captcha")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(dto)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DUPLICATE_IGNORED"));

        verify(captchaClassifierService, never()).classify(any());
        verify(captchaRepository, never()).save(any());
    }

    @Test
    void batchUpload_withValidDuplicateAndRejected_shouldReportBreakdown() throws Exception {
        CaptchaUploadDto validDto = createPayload((byte) 10);
        CaptchaUploadDto dupDto = createPayload((byte) 11);
        CaptchaUploadDto spamDto = createPayload((byte) 12);

        when(captchaRepository.existsByExactHash(any()))
                .thenReturn(false, true, false);
        when(captchaRepository.existsVisualDuplicate(anyLong(), anyInt())).thenReturn(false);
        when(captchaRepository.save(any(CaptchaPicture.class))).thenAnswer(inv -> inv.getArgument(0));
        when(captchaClassifierService.classify(any()))
                .thenReturn(new CaptchaClassifierService.ClassificationResult(
                        CaptchaClass.CHESTS, 0.91f, new float[]{0.91f, 0.05f, 0.04f}, true, null, false
                ))
                .thenReturn(new CaptchaClassifierService.ClassificationResult(
                        CaptchaClass.ZOMBIES, 0.36f, new float[]{0.32f, 0.32f, 0.36f}, false, "LOW_CONFIDENCE", true
                ));

        CaptchaBatchUploadDto batch = new CaptchaBatchUploadDto(List.of(validDto, dupDto, spamDto));

        mockMvc.perform(post("/api/v1/captcha/batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(batch)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PROCESSED"))
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.saved").value(1))
                .andExpect(jsonPath("$.ignored").value(2))
                .andExpect(jsonPath("$.duplicates").value(1))
                .andExpect(jsonPath("$.rejected").value(1));
    }
}
