package com.flyck.common.config;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class FlyckAsyncConfig {

    @Bean(name = "flyckMailExecutor")
    public Executor flyckMailExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}
