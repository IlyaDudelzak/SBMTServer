package com.skyblockm.tweaks.telemetry.sbmtserver;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaBatchUploadDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.dto.CaptchaUploadDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.entity.CaptchaClass;
import com.skyblockm.tweaks.telemetry.sbmtserver.repository.CaptchaRepository;
import com.skyblockm.tweaks.telemetry.sbmtserver.service.CaptchaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
class CaptchaBatchUploadTests {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private CaptchaRepository captchaRepository;

    @Autowired
    private CaptchaService captchaService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
        captchaRepository.deleteAll();
        captchaService.clearRejectedCache();
    }

    private CaptchaUploadDto loadSampleCaptcha(String resourceName, CaptchaClass predictedClass) throws IOException {
        byte[] colors = new ClassPathResource("captchas/" + resourceName).getContentAsByteArray();
        return new CaptchaUploadDto(colors, predictedClass, 0.5f, false);
    }

    private CaptchaUploadDto createBlankFakeCaptcha(byte fillByte) {
        byte[] colors = new byte[16384];
        Arrays.fill(colors, fillByte);
        return new CaptchaUploadDto(colors, CaptchaClass.PIGS, 0.5f, false);
    }

    @Test
    void whenUploadingBatchWithObject_shouldSucceed() throws Exception {
        List<CaptchaUploadDto> list = List.of(
                loadSampleCaptcha("sample_chests.bin", CaptchaClass.CHESTS),
                loadSampleCaptcha("sample_pigs.bin", CaptchaClass.PIGS)
        );
        CaptchaBatchUploadDto batchDto = new CaptchaBatchUploadDto(list);

        mockMvc.perform(post("/api/v1/captcha/batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(batchDto)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PROCESSED"))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.saved").value(2))
                .andExpect(jsonPath("$.rejected").value(0));
    }

    @Test
    void whenUploadingBatchWithRawArray_shouldSucceed() throws Exception {
        List<CaptchaUploadDto> list = List.of(
                loadSampleCaptcha("sample_zombies.bin", CaptchaClass.ZOMBIES)
        );

        mockMvc.perform(post("/api/v1/captcha/batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(list)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PROCESSED"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.saved").value(1));
    }

    @Test
    void whenUploadingFakeBlankCaptchas_shouldRejectAll() throws Exception {
        List<CaptchaUploadDto> list = List.of(
                createBlankFakeCaptcha((byte) 0),
                createBlankFakeCaptcha((byte) 16)
        );
        CaptchaBatchUploadDto batchDto = new CaptchaBatchUploadDto(list);

        mockMvc.perform(post("/api/v1/captcha/batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(batchDto)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSED"))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.saved").value(0))
                .andExpect(jsonPath("$.rejected").value(2));
    }

    @Test
    void whenUploadingMoreThan9Captchas_shouldReturnBadRequest() throws Exception {
        List<CaptchaUploadDto> list = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            list.add(createBlankFakeCaptcha((byte) i));
        }
        CaptchaBatchUploadDto batchDto = new CaptchaBatchUploadDto(list);

        mockMvc.perform(post("/api/v1/captcha/batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(batchDto)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void whenUploadingEmptyBatch_shouldReturnBadRequest() throws Exception {
        CaptchaBatchUploadDto batchDto = new CaptchaBatchUploadDto(List.of());

        mockMvc.perform(post("/api/v1/captcha/batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(batchDto)))
                .andExpect(status().isBadRequest());
    }
}
