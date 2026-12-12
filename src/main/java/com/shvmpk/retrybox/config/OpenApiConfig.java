package com.shvmpk.retrybox.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI retryBoxOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("RetryBox API")
                        .version("v1")
                        .description(
                                "Reliable background job processing with PostgreSQL-backed scheduling, leases, and retries.")
                        .contact(new Contact().name("RetryBox Engineering"))
                        .license(new License().name("Proprietary")));
    }
}
