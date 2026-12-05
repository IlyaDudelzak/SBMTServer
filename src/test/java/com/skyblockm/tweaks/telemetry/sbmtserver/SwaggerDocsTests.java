package com.skyblockm.tweaks.telemetry.sbmtserver;

import com.skyblockm.tweaks.telemetry.sbmtserver.repository.CaptchaRepository;
import com.skyblockm.tweaks.telemetry.sbmtserver.repository.TelemetryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
                + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
                + "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration,"
                + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration"
})
class SwaggerDocsTests {

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private CaptchaRepository captchaRepository;

    @MockitoBean
    private TelemetryRepository telemetryRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void openApiDocs_shouldExposeAllApplicationEndpoints() throws Exception {
        MvcResult result = mockMvc.perform(get("/api-docs"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode openApi = objectMapper.readTree(result.getResponse().getContentAsString());
        JsonNode paths = openApi.get("paths");

        List<String> expectedPaths = List.of(
                "/api/v1/captcha",
                "/api/v1/captcha/batch",
                "/api/v1/captcha/{id}",
                "/api/v1/captcha/{id}/image",
                "/api/v1/captcha/{id}/raw",
                "/api/v1/captcha/{id}/base64",
                "/api/v1/telemetry",
                "/api/v1/version",
                "/api/v1/version/latest",
                "/api/v1/version/nightly",
                "/dashboard",
                "/dashboard/api/stats",
                "/dashboard/api/telemetry",
                "/dashboard/api/captchas",
                "/dashboard/api/captchas/{id}/image"
        );

        for (String path : expectedPaths) {
            assertTrue(paths.has(path), "OpenAPI /api-docs is missing expected path: " + path + ". Found: " + paths.propertyNames());
        }

        // Verify both GET and POST exist on /api/v1/captcha
        assertTrue(paths.get("/api/v1/captcha").has("get"));
        assertTrue(paths.get("/api/v1/captcha").has("post"));
    }

    @Test
    void swaggerUiPath_shouldBeAccessible() throws Exception {
        mockMvc.perform(get("/docs"))
                .andExpect(status().is3xxRedirection());
    }
}
