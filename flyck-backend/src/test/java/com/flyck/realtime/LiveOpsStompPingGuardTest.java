package com.flyck.realtime;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.repository.OrderRepository;
import com.flyck.realtime.controller.LiveOpsController;
import com.flyck.realtime.dto.LocationPingRequest;
import com.flyck.realtime.service.LiveOpsService;

import io.jsonwebtoken.Claims;

class LiveOpsStompPingGuardTest {

    @SuppressWarnings("unchecked")
    private static final class Fixture {
        final LiveOpsService liveOpsService = Mockito.mock(LiveOpsService.class);
        final OrderRepository orderRepo = Mockito.mock(OrderRepository.class);
        final StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        final ValueOperations<String, String> ops = Mockito.mock(ValueOperations.class);
        final LiveOpsController controller;

        Fixture() {
            Mockito.when(redis.opsForValue()).thenReturn(ops);
            controller = new LiveOpsController(liveOpsService, orderRepo, redis);
        }
    }

    private static UsernamePasswordAuthenticationToken principal(String role, long userId) {
        Claims claims = Mockito.mock(Claims.class);
        Mockito.when(claims.get("role", String.class)).thenReturn(role);
        Mockito.when(claims.get("userId", Number.class)).thenReturn(userId);
        UsernamePasswordAuthenticationToken auth =
                new UsernamePasswordAuthenticationToken("principal-" + userId, null, List.of());
        auth.setDetails(claims);
        return auth;
    }

    private static Order order(String ref, Long riderId, OrderStatus status) {
        return Order.builder()
                .id(1L).orderReference(ref).customerId(4L).storeId(1L).riderId(riderId)
                .deliveryAddress("address").deliveryLat(21.2).deliveryLng(81.3)
                .totalAmount(new java.math.BigDecimal("99.00"))
                .paymentMethod(PaymentMethod.COD).paymentStatus(PaymentStatus.PENDING)
                .status(status).deliveryOtp("1234").build();
    }

    private static LocationPingRequest ping() {
        return new LocationPingRequest(21.21, 81.31, null, null, null, null);
    }

    @Test
    void ignoresPingFromNonRiderPrincipal() {
        Fixture fx = new Fixture();
        fx.controller.handleRiderStompPing("ORD-PING", ping(), principal("CUSTOMER", 3L));
        Mockito.verifyNoInteractions(fx.redis, fx.orderRepo, fx.liveOpsService);
    }

    @Test
    void ignoresPingWhenOrderNotAssignedToThatRider() {
        Fixture fx = new Fixture();
        Mockito.when(fx.ops.setIfAbsent(Mockito.eq("stomp:ping:throttle:3"), Mockito.anyString(), Mockito.eq(Duration.ofSeconds(2))))
                .thenReturn(true);
        Mockito.when(fx.orderRepo.findByOrderReference("ORD-PING"))
                .thenReturn(Optional.of(order("ORD-PING", 99L, OrderStatus.OUT_FOR_DELIVERY)));

        fx.controller.handleRiderStompPing("ORD-PING", ping(), principal("RIDER", 3L));

        Mockito.verify(fx.liveOpsService, Mockito.never())
                .updateRiderLocation(Mockito.anyLong(), Mockito.any(LocationPingRequest.class));
    }

    @Test
    void ignoresPingWhenOrderIsNotInDeliverableState() {
        Fixture fx = new Fixture();
        Mockito.when(fx.ops.setIfAbsent(Mockito.eq("stomp:ping:throttle:3"), Mockito.anyString(), Mockito.eq(Duration.ofSeconds(2))))
                .thenReturn(true);
        Mockito.when(fx.orderRepo.findByOrderReference("ORD-PING"))
                .thenReturn(Optional.of(order("ORD-PING", 3L, OrderStatus.DELIVERED)));

        fx.controller.handleRiderStompPing("ORD-PING", ping(), principal("RIDER", 3L));

        Mockito.verify(fx.liveOpsService, Mockito.never())
                .updateRiderLocation(Mockito.anyLong(), Mockito.any(LocationPingRequest.class));
    }

    @Test
    void acceptsAssignedRiderPingAndThrottlesBursts() {
        Fixture fx = new Fixture();
        Mockito.when(fx.ops.setIfAbsent(Mockito.eq("stomp:ping:throttle:3"), Mockito.anyString(), Mockito.eq(Duration.ofSeconds(2))))
                .thenReturn(true)
                .thenReturn(false);
        Mockito.when(fx.orderRepo.findByOrderReference("ORD-PING"))
                .thenReturn(Optional.of(order("ORD-PING", 3L, OrderStatus.OUT_FOR_DELIVERY)));

        UsernamePasswordAuthenticationToken auth = principal("RIDER", 3L);
        fx.controller.handleRiderStompPing("ORD-PING", ping(), auth);
        fx.controller.handleRiderStompPing("ORD-PING", ping(), auth);

        Mockito.verify(fx.liveOpsService, Mockito.times(1))
                .updateRiderLocation(Mockito.eq(3L), Mockito.any(LocationPingRequest.class));
        assertThat(fx.controller).isNotNull();
    }
}
