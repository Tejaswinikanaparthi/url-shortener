package com.urlshortener.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    OpenAPI urlShortenerOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("URL Shortener")
                        .version("0.0.1")
                        .description("""
                                Modular-monolith URL shortener. Redirect is GET /{code} (302).
                                Delete requires header X-Delete-Token from the create response.
                                """));
    }
}
