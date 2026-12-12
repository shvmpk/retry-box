package com.shvmpk.retrybox;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class RetryBoxApplication {

    public static void main(String[] args) {
        SpringApplication.run(RetryBoxApplication.class, args);
    }
}
