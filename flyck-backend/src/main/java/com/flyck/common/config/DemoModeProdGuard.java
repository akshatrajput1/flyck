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

    @Value("${flyck.auto-fulfill-pos:false}")
    private boolean autoFulfillPos;

    @PostConstruct
    void verifyNotDemoInProd() {
        boolean isProd = environment.acceptsProfiles(Profiles.of("prod", "production"));
        if (demoMode && isProd) {
            throw new IllegalStateException(
                    "Refusing to start: flyck.demo-mode=true is forbidden when prod/production profile is active.");
        }
        if (autoFulfillPos && isProd) {
            throw new IllegalStateException(
                    "Refusing to start: flyck.auto-fulfill-pos=true is forbidden when prod/production profile is active.");
        }
    }
}
