package com.flyck.order.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import com.flyck.order.entity.ProcessedWebhookEvent;

public interface ProcessedWebhookEventRepository extends JpaRepository<ProcessedWebhookEvent, String> {}
