package com.flyck.common.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;

/**
 * Prevents accidentally booting production with demo payment endpoints or demo users enabled.
 */
@Component
@RequiredArgsConstructor
public class DemoModeProdGuard {

    private final Environment environment;

    @Value("${flyck.demo-mode:false}")
    private boolean demoMode;

    @PostConstruct
    void verifyNotDemoInProd() {
        if (demoMode && environment.acceptsProfiles(Profiles.of("prod", "production"))) {
            throw new IllegalStateException(
                    "Refusing to start: flyck.demo-mode=true is forbidden when prod/production profile is active.");
        }
    }
}
