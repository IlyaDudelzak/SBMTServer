package com.skyblockm.tweaks.telemetry.sbmtserver;

import com.skyblockm.tweaks.telemetry.sbmtserver.controller.TelemetryController;
import com.skyblockm.tweaks.telemetry.sbmtserver.dto.TelemetryRequestDto;
import com.skyblockm.tweaks.telemetry.sbmtserver.repository.TelemetryRepository;
import com.skyblockm.tweaks.telemetry.sbmtserver.service.TelemetryService;
import com.skyblockm.tweaks.telemetry.sbmtserver.service.TelemetrySpamProtectionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(TelemetryController.class)
@Import({TelemetryService.class, TelemetrySpamProtectionService.class})
class TelemetrySpamMvcTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TelemetrySpamProtectionService spamProtectionService;

    @MockitoBean
    private TelemetryRepository telemetryRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        spamProtectionService.clearCache();
    }

    @Test
    void repeatedTelemetryForSameNickname_shouldReturn202AndSaveOnlyOnce() throws Exception {
        TelemetryRequestDto first = new TelemetryRequestDto("Notch", "1.0.0", "1.21.1", "STARTUP", Map.of());
        TelemetryRequestDto dup = new TelemetryRequestDto("notch", "1.0.0", "1.21.1", "STARTUP", Map.of("extra", 1));
        TelemetryRequestDto otherUser = new TelemetryRequestDto("Jeb", "1.0.0", "1.21.1", "STARTUP", Map.of());

        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(first)))
                .andExpect(status().isAccepted());

        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(dup)))
                .andExpect(status().isAccepted());

        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(otherUser)))
                .andExpect(status().isAccepted());

        verify(telemetryRepository, times(2)).save(any());
    }

    @Test
    void anonymousTelemetryFromSameForwardedIp_shouldBeDeduplicated() throws Exception {
        TelemetryRequestDto dto = new TelemetryRequestDto(null, "1.0.0", "1.21.1", "STARTUP", Map.of());

        mockMvc.perform(post("/api/v1/telemetry")
                        .header("X-Forwarded-For", "203.0.113.5, 10.0.0.1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(dto)))
                .andExpect(status().isAccepted());

        mockMvc.perform(post("/api/v1/telemetry")
                        .header("X-Forwarded-For", "203.0.113.5")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(dto)))
                .andExpect(status().isAccepted());

        mockMvc.perform(post("/api/v1/telemetry")
                        .header("X-Forwarded-For", "203.0.113.6")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(dto)))
                .andExpect(status().isAccepted());

        verify(telemetryRepository, times(2)).save(any());
    }
}
