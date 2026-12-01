package com.hdb.simulator;

import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

@SpringBootApplication
@EnableConfigurationProperties(MockSettings.class)
public class EsignApplication {
    public static void main(String[] args) {
        SpringApplication.run(EsignApplication.class, args);
    }

    @Bean Clock clock() { return Clock.systemUTC(); }
    @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
    @Bean(destroyMethod = "shutdownNow") ScheduledExecutorService mockScheduler() {
        return Executors.newScheduledThreadPool(2, task -> {
            Thread thread = new Thread(task, "mock-signing-callback");
            thread.setDaemon(true);
            return thread;
        });
    }
}
