package com.shvmpk.retrybox.config;

import java.time.Clock;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class TimeConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public RandomGenerator randomGenerator() {
        // SplittableRandom is part of java.base. RandomGenerator.getDefault() resolves an
        // algorithm from the optional jdk.random module, which some minimal JRE images omit.
        return new SplittableRandom();
    }
}
