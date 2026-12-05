package com.skyblockm.tweaks.telemetry.sbmtserver.config;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;
import org.springframework.context.annotation.Configuration;

@Configuration
@OpenAPIDefinition(
        info = @Info(
                title = "SBMTServer API",
                version = "1.0",
                description = "REST API для сбора телеметрии, управления капчами и мониторинга SkyBlockM Tweaks"
        )
)
public class OpenApiConfig {
}
