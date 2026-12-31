package com.flyck.order.controller;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.auth.entity.RiderProfile;
import com.flyck.auth.repository.RiderProfileRepository;
import com.flyck.order.dto.RiderOrderResponse;
import com.flyck.order.entity.Order;
import com.flyck.order.service.OrderService;
import com.flyck.store.entity.DarkStore;
import com.flyck.store.repository.DarkStoreRepository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/rider")
@RequiredArgsConstructor
public class RiderOrderController {

    private final OrderService orderService;
    private final RiderProfileRepository riderRepo;
    private final DarkStoreRepository storeRepo;

    @GetMapping("/profile")
    public RiderProfile getRiderProfile(@RequestAttribute("userId") Long riderId) {
        return riderRepo.findByUserId(riderId)
                .orElseThrow(() -> new IllegalArgumentException("Rider profile not found"));
    }

    @GetMapping({"/orders", "/deliveries"})
    public List<RiderOrderResponse> getAssignedOrders(@RequestAttribute("userId") Long riderId) {
        List<Order> orders = orderService.getRiderActiveDeliveries(riderId);
        Map<Long, DarkStore> storesById = storeRepo.findAllById(
                orders.stream().map(Order::getStoreId).collect(Collectors.toSet())
        ).stream().collect(Collectors.toMap(DarkStore::getId, Function.identity()));
        return orders.stream()
                .map(o -> RiderOrderResponse.from(o, storesById.get(o.getStoreId())))
                .toList();
    }

    @PostMapping("/orders/{orderRef}/pickup")
    public ResponseEntity<RiderOrderResponse> pickupOrder(
            @PathVariable String orderRef,
            @RequestAttribute("userId") Long riderId) {
        Order order = orderService.markPickedUpByRider(orderRef, riderId);
        DarkStore store = storeRepo.findById(order.getStoreId()).orElse(null);
        return ResponseEntity.ok(RiderOrderResponse.from(order, store));
    }

    @PostMapping("/orders/{orderRef}/regenerate-otp")
    public ResponseEntity<RiderOrderResponse> regenerateDeliveryOtp(
            @PathVariable String orderRef,
            @RequestAttribute("userId") Long riderId) {
        Order order = orderService.regenerateDeliveryOtp(orderRef, riderId, false);
        DarkStore store = storeRepo.findById(order.getStoreId()).orElse(null);
        return ResponseEntity.ok(RiderOrderResponse.from(order, store));
    }

    public record DeliveryConfirmationRequest(
            @NotBlank @Size(max = 12) String otp,
            @Size(max = 256) String deliveryPhotoKey) {}

    @PostMapping("/orders/{orderRef}/deliver")
    public ResponseEntity<RiderOrderResponse> confirmDelivery(
            @PathVariable String orderRef,
            @Valid @RequestBody DeliveryConfirmationRequest req,
            @RequestAttribute("userId") Long riderId) {
        Order order = orderService.markDelivered(orderRef, riderId, req.otp(), req.deliveryPhotoKey());
        DarkStore store = storeRepo.findById(order.getStoreId()).orElse(null);
        return ResponseEntity.ok(RiderOrderResponse.from(order, store));
    }
}
