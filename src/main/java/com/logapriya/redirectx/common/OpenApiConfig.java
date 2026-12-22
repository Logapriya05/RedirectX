package com.logapriya.redirectx.common;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

/** OpenAPI metadata. The spec itself is generated from the controllers and DTOs by springdoc. */
@Configuration
public class OpenApiConfig {

    @Bean
    OpenAPI redirectxOpenApi() {
        return new OpenAPI()
                .info(new Info().title("RedirectX API").version("v1")
                        .description("URL shortener with analytics. Get a token from /api/v1/auth/login, then click Authorize. "
                                + "Errors are RFC 9457 Problem Details. GET /r/{code} is the public redirect."))
                .components(new Components().addSecuritySchemes("bearer",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer"));
    }
}
