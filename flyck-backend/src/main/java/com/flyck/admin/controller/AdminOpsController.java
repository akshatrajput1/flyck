package com.flyck.admin.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.common.metrics.FlyckMetrics;

import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminOpsController {

    private final FlyckMetrics flyckMetrics;

    @GetMapping("/ops-metrics")
    public FlyckMetrics.OpsMetricsSnapshot getOpsMetrics() {
        return flyckMetrics.snapshot();
    }
}
