package com.flyck.realtime.service;

import java.util.List;

import org.springframework.context.annotation.Lazy;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.flyck.auth.entity.PickerProfile;
import com.flyck.auth.entity.RiderProfile;
import com.flyck.auth.repository.PickerProfileRepository;
import com.flyck.auth.repository.RiderProfileRepository;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.service.OrderService;
import com.flyck.realtime.dto.LocationPingRequest;
import com.flyck.realtime.dto.RiderLocationEvent;
import com.flyck.store.service.StoreCatalogService;

@Service
public class LiveOpsService {

    private static final String RIDER_GEO_KEY = "riders:geo";

    private final RiderProfileRepository riderRepo;
    private final PickerProfileRepository pickerRepo;
    private final OrderRepository orderRepo;
    private final StoreCatalogService storeCatalogService;
    private final OrderEventPublisher eventPublisher;
    private final StringRedisTemplate redisTemplate;
    private final OrderService orderService;

    public LiveOpsService(
            RiderProfileRepository riderRepo,
            PickerProfileRepository pickerRepo,
            OrderRepository orderRepo,
            StoreCatalogService storeCatalogService,
            OrderEventPublisher eventPublisher,
            StringRedisTemplate redisTemplate,
            @Lazy OrderService orderService) {
        this.riderRepo = riderRepo;
        this.pickerRepo = pickerRepo;
        this.orderRepo = orderRepo;
        this.storeCatalogService = storeCatalogService;
        this.eventPublisher = eventPublisher;
        this.redisTemplate = redisTemplate;
        this.orderService = orderService;
    }

    @Transactional
    public RiderProfile setRiderOnlineStatus(Long riderId, boolean online) {
        RiderProfile profile = riderRepo.findByUserId(riderId)
                .orElseThrow(() -> new IllegalArgumentException("Rider profile not found"));

        if (!online && Boolean.TRUE.equals(profile.getBusy())) {
            throw new IllegalStateException("Cannot go offline while delivering an active order");
        }

        profile.setOnline(online);
        RiderProfile saved = riderRepo.save(profile);

        if (!online) {
            redisTemplate.opsForGeo().remove(RIDER_GEO_KEY, riderId.toString());
        } else {
            orderService.assignNextStrandedOrder(saved);
        }
        return saved;
    }

    public List<RiderLocationEvent> updateRiderLocation(Long riderId, LocationPingRequest ping) {
        redisTemplate.opsForGeo().add(
                RIDER_GEO_KEY,
                new Point(ping.longitude(), ping.latitude()),
                riderId.toString()
        );

        List<Order> activeOrders = orderRepo.findByRiderIdAndStatusInOrderByCreatedAtAsc(
                riderId, List.of(OrderStatus.PACKED, OrderStatus.OUT_FOR_DELIVERY)
        );

        return activeOrders.stream()
                .filter(order -> ping.activeOrderReference() == null
                        || ping.activeOrderReference().isBlank()
                        || ping.activeOrderReference().equals(order.getOrderReference()))
                .map(order -> {
                    double distanceKm = Math.round(
                            storeCatalogService.calculateDistanceKm(
                                    ping.latitude(), ping.longitude(),
                                    order.getDeliveryLat(), order.getDeliveryLng()
                            ) * 100.0
                    ) / 100.0;
                    int etaMinutes = (ping.etaSeconds() != null && ping.etaSeconds() > 0)
                            ? Math.max(1, (int) Math.ceil(ping.etaSeconds() / 60.0))
                            : Math.max(1, (int) Math.ceil(distanceKm * 4));

                    RiderLocationEvent event = new RiderLocationEvent(
                            order.getOrderReference(),
                            riderId,
                            ping.latitude(),
                            ping.longitude(),
                            distanceKm,
                            etaMinutes
                    );
                    eventPublisher.publishRiderLocation(event);
                    return event;
                })
                .toList();
    }

    @Transactional
    public PickerProfile setPickerShift(Long pickerId, boolean onShift) {
        PickerProfile profile = pickerRepo.findByUserId(pickerId)
                .orElseThrow(() -> new IllegalArgumentException("Picker profile not found"));
        profile.setOnShift(onShift);
        return pickerRepo.save(profile);
    }
}
