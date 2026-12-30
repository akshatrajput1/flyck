package com.flyck;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

import com.flyck.ai.dto.AiCommerceDtos.GoalPlan;
import com.flyck.ai.dto.AiCommerceDtos.GoalToCartResponse;
import com.flyck.ai.dto.AiCommerceDtos.ProductMatchDto;
import com.flyck.ai.service.AiCommerceService;
import com.flyck.ai.service.SsrfSafeScraperService;
import com.flyck.auth.entity.User;
import com.flyck.auth.entity.User.Role;
import com.flyck.auth.security.AuthRateLimiter;
import com.flyck.auth.security.JwtService;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.inventory.controller.InventoryController;
import com.flyck.inventory.dto.ConfirmOrderRequest;
import com.flyck.inventory.repository.InventoryLedgerRepository;
import com.flyck.inventory.repository.PurchaseOrderRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.inventory.service.InventoryService;
import com.flyck.order.controller.OrderController;
import com.flyck.order.dto.PaymentWebhookRequest;
import com.flyck.order.entity.Order;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.service.OrderService;
import com.flyck.realtime.config.WebSocketConfig;
import com.flyck.realtime.service.OsrmRoutingService;
import com.flyck.sharedcart.controller.SharedCartController;
import com.flyck.sharedcart.dto.SharedCartDtos.MemberInfo;
import com.flyck.sharedcart.dto.SharedCartDtos.SharedCartSession;
import com.flyck.sharedcart.service.SharedCartService;
import com.flyck.storage.LocalDevMediaStorageService;
import com.flyck.storage.MediaController;
import com.flyck.storage.MediaController.PresignRequest;
import com.flyck.store.repository.DarkStoreRepository;
import com.flyck.support.controller.SupportController;
import com.flyck.support.controller.SupportController.VideoChallengeRequest;
import com.flyck.support.entity.SupportTicket;
import com.flyck.support.entity.SupportTicket.TicketStatus;
import com.flyck.support.repository.SupportTicketRepository;
import com.flyck.support.service.ImageForensicsService;
import org.springframework.transaction.support.TransactionTemplate;

class FlyckSecurityAndDomainTests {

    private static String generateRandomBase64Key() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    @Test
    void jwtRejectsWeakOrNonBase64AndAccepts256BitBase64() {
        JwtService weakSvc = new JwtService(new MockEnvironment().withProperty("spring.profiles.active", "prod"));
        ReflectionTestUtils.setField(weakSvc, "secretKey", "not-base64-and-short!!!");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(weakSvc, "initKey"))
                .isInstanceOf(IllegalStateException.class);

        JwtService shortDecoded = new JwtService(new MockEnvironment());
        ReflectionTestUtils.setField(shortDecoded, "secretKey", "c2hvcnQ=");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(shortDecoded, "initKey"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 bytes");

        JwtService validSvc = new JwtService(new MockEnvironment());
        ReflectionTestUtils.setField(validSvc, "secretKey", generateRandomBase64Key());
        ReflectionTestUtils.setField(validSvc, "jwtExpirationMs", 60000L);
        ReflectionTestUtils.invokeMethod(validSvc, "initKey");

        User user = User.builder().id(7L).email("akshat@flyck.dev").role(Role.CUSTOMER).build();
        String token = validSvc.generateToken(user, null);
        assertThat(validSvc.isTokenValid(token)).isTrue();
        assertThat(validSvc.extractAllClaims(token).get("userId", Number.class).longValue()).isEqualTo(7L);

        String refreshToken = validSvc.generateRefreshToken(user, null);
        assertThat(validSvc.isTokenValid(refreshToken)).isFalse(); // refresh token cannot be used as access token
    }

    @Test
    void webhookRejectsInvalidHmacExpiredTimestampAndAcceptsValidHmac() {
        OrderService orderService = Mockito.mock(OrderService.class);
        OrderRepository orderRepo = Mockito.mock(OrderRepository.class);
        DarkStoreRepository storeRepo = Mockito.mock(DarkStoreRepository.class);
        OsrmRoutingService osrm = Mockito.mock(OsrmRoutingService.class);
        MockEnvironment prodEnv = new MockEnvironment().withProperty("spring.profiles.active", "prod");
        OrderController controller = new OrderController(orderService, orderRepo, storeRepo, osrm, prodEnv);
        String secret = generateRandomBase64Key();
        ReflectionTestUtils.setField(controller, "webhookSecret", secret);

        String rawJson = "{\"orderReference\":\"ORD-1234\",\"transactionId\":\"TXN-1\",\"status\":\"SUCCESS\",\"amount\":199.00}";
        byte[] rawBytes = rawJson.getBytes(StandardCharsets.UTF_8);

        // Missing signature & secret rejected
        assertThat(controller.paymentWebhookRaw(null, null, null, null, rawBytes).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        // Static X-Webhook-Secret rejected in prod (must use HMAC + timestamp)
        assertThat(controller.paymentWebhookRaw(null, null, secret, null, rawBytes).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        // Stale timestamp rejected (replay protection)
        String staleTs = String.valueOf(Instant.now().minusSeconds(600).getEpochSecond());
        String staleSig = OrderController.computeHmacSha256Hex(secret, staleTs, rawBytes);
        assertThat(controller.paymentWebhookRaw(staleSig, staleTs, null, null, rawBytes).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        // Tampered signature rejected
        String freshTs = String.valueOf(Instant.now().getEpochSecond());
        assertThat(controller.paymentWebhookRaw("deadbeef", freshTs, null, null, rawBytes).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        // Valid HMAC + fresh timestamp accepted
        Order mockOrder = Order.builder()
                .id(1L).orderReference("ORD-1234").customerId(1L).storeId(1L)
                .totalAmount(new BigDecimal("199.00")).deliveryOtp("1234").build();
        Mockito.when(orderService.processPaymentWebhook(Mockito.any(), Mockito.any())).thenReturn(mockOrder);
        String goodSig = OrderController.computeHmacSha256Hex(secret, freshTs, rawBytes);
        assertThat(controller.paymentWebhookRaw("sha256=" + goodSig, freshTs, null, "idemp-1", rawBytes).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    void ssrfFilterBlocksPrivateLoopbackPortsUserinfoAndIpv6Embedded() throws Exception {
        SsrfSafeScraperService scraper = new SsrfSafeScraperService();

        assertThatThrownBy(() -> scraper.validatePublicHttpUrl("http://localhost:8080/actuator"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> scraper.validatePublicHttpUrl("http://127.0.0.1/secret"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> scraper.validatePublicHttpUrl("http://169.254.169.254/latest/meta-data"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> scraper.validatePublicHttpUrl("http://10.0.0.5/internal"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> scraper.validatePublicHttpUrl("http://192.168.1.10/admin"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> scraper.validatePublicHttpUrl("https://user:pass@example.com/recipe"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> scraper.validatePublicHttpUrl("https://example.com:8443/recipe"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(scraper.isBlockedAddress(InetAddress.getByName("172.16.0.1"))).isTrue();
        assertThat(scraper.isBlockedAddress(InetAddress.getByName("64:ff9b::127.0.0.1"))).isTrue();
        assertThat(scraper.isBlockedAddress(InetAddress.getByName("2002:7f00:0001::"))).isTrue();
        assertThat(scraper.isBlockedAddress(InetAddress.getByName("8.8.8.8"))).isFalse();
    }

    @Test
    void greedyKnapsackRespectsBudgetCapAndMaximizesProtein() {
        AiCommerceService aiService = new AiCommerceService(null, null, null);
        GoalPlan plan = new GoalPlan(3, "VEG", 110, new BigDecimal("650.00"), List.of(), "3-day veg prep, 110g protein/day, under 650");

        List<ProductMatchDto> candidates = List.of(
                new ProductMatchDto("PNT-PINT", "Pintola Peanut Butter", "Pintola", "Breakfast", "350g",
                        new BigDecimal("210"), new BigDecimal("179"), 105.0, "VEG", 10, null, true, "Sponsored", 0.8, 0.88),
                new ProductMatchDto("PNR-AMUL", "Amul Fresh Paneer", "Amul", "Dairy", "200g",
                        new BigDecimal("98"), new BigDecimal("89"), 38.0, "VEG", 10, null, false, null, 0.85, 0.85),
                new ProductMatchDto("CURD-EPIG", "Greek Yogurt", "Epigamia", "Dairy", "400g",
                        new BigDecimal("145"), new BigDecimal("129"), 36.0, "VEG", 10, null, true, "Sponsored", 0.78, 0.86)
        );

        GoalToCartResponse result = aiService.runGreedyKnapsack(plan, candidates);
        assertThat(result.budgetRespected()).isTrue();
        assertThat(result.totalCostInr()).isLessThanOrEqualTo(new BigDecimal("650.00"));
        assertThat(result.totalProteinGrams()).isGreaterThan(300.0);
    }

    @Test
    void phashDetectsNearDuplicateImagesWithinHammingDistance4() throws Exception {
        BufferedImage imgA = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);
        Graphics2D gA = imgA.createGraphics();
        gA.setColor(Color.DARK_GRAY);
        gA.fillRect(0, 0, 128, 128);
        gA.setColor(Color.GREEN);
        gA.fillOval(20, 20, 88, 88);
        gA.dispose();

        BufferedImage imgB = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);
        Graphics2D gB = imgB.createGraphics();
        gB.setColor(Color.DARK_GRAY);
        gB.fillRect(0, 0, 128, 128);
        gB.setColor(Color.GREEN);
        gB.fillOval(20, 20, 88, 88);
        gB.setColor(Color.WHITE);
        gB.fillRect(2, 2, 4, 4);
        gB.dispose();

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(imgA, "png", baos);
        assertThat(baos.size()).isGreaterThan(0);

        String hexA = ImageForensicsService.computePhashHex(imgA);
        String hexB = ImageForensicsService.computePhashHex(imgB);
        int dist = ImageForensicsService.hammingDistanceHex(new BigInteger(hexA, 16), hexB);
        assertThat(dist).isLessThanOrEqualTo(ImageForensicsService.PHASH_DUPLICATE_THRESHOLD);
    }

    @Test
    void stompInterceptorEnforcesAuthOrderAndSharedCartMembership() {
        JwtService jwtService = new JwtService(new MockEnvironment());
        ReflectionTestUtils.setField(jwtService, "secretKey", generateRandomBase64Key());
        ReflectionTestUtils.setField(jwtService, "jwtExpirationMs", 60000L);
        ReflectionTestUtils.invokeMethod(jwtService, "initKey");

        OrderRepository orderRepo = Mockito.mock(OrderRepository.class);
        Order order = Order.builder().orderReference("ORD-9999").customerId(1L).riderId(3L).storeId(1L).build();
        Mockito.when(orderRepo.findByOrderReference("ORD-9999")).thenReturn(java.util.Optional.of(order));

        SharedCartService sharedCartService = Mockito.mock(SharedCartService.class);
        Mockito.when(sharedCartService.isMember("SC-MINE", 99L)).thenReturn(true);
        Mockito.when(sharedCartService.isMember("SC-OTHER", 99L)).thenReturn(false);

        WebSocketConfig wsConfig = new WebSocketConfig(jwtService, orderRepo, sharedCartService);
        ChannelRegistration reg = new ChannelRegistration();
        wsConfig.configureClientInboundChannel(reg);
        @SuppressWarnings("unchecked")
        List<ChannelInterceptor> interceptors = (List<ChannelInterceptor>) ReflectionTestUtils.getField(reg, "interceptors");
        ChannelInterceptor interceptor = interceptors.get(0);
        MessageChannel dummyChannel = Mockito.mock(MessageChannel.class);

        // 1. CONNECT without Authorization header must fail
        StompHeaderAccessor noAuthConnect = StompHeaderAccessor.create(StompCommand.CONNECT);
        noAuthConnect.setLeaveMutable(true);
        Message<byte[]> noAuthMsg = MessageBuilder.createMessage(new byte[0], noAuthConnect.getMessageHeaders());
        assertThatThrownBy(() -> interceptor.preSend(noAuthMsg, dummyChannel))
                .isInstanceOf(AccessDeniedException.class);

        // 2. CONNECT with valid CUSTOMER JWT succeeds and sets Principal
        User cust = User.builder().id(99L).email("other@flyck.dev").role(Role.CUSTOMER).build();
        String custToken = jwtService.generateToken(cust, null);
        StompHeaderAccessor authConnect = StompHeaderAccessor.create(StompCommand.CONNECT);
        authConnect.addNativeHeader("Authorization", "Bearer " + custToken);
        authConnect.setLeaveMutable(true);
        interceptor.preSend(MessageBuilder.createMessage(new byte[0], authConnect.getMessageHeaders()), dummyChannel);
        assertThat(authConnect.getUser()).isNotNull();

        // 3. SUBSCRIBE to another customer's order topic is rejected
        StompHeaderAccessor subAccessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        subAccessor.setUser(authConnect.getUser());
        subAccessor.setDestination("/topic/orders/ORD-9999");
        subAccessor.setLeaveMutable(true);
        assertThatThrownBy(() -> interceptor.preSend(
                MessageBuilder.createMessage(new byte[0], subAccessor.getMessageHeaders()), dummyChannel))
                .isInstanceOf(AccessDeniedException.class);

        // 4. SUBSCRIBE to another customer's shared cart topic is rejected
        StompHeaderAccessor otherCartSub = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        otherCartSub.setUser(authConnect.getUser());
        otherCartSub.setDestination("/topic/cart.SC-OTHER");
        otherCartSub.setLeaveMutable(true);
        assertThatThrownBy(() -> interceptor.preSend(
                MessageBuilder.createMessage(new byte[0], otherCartSub.getMessageHeaders()), dummyChannel))
                .isInstanceOf(AccessDeniedException.class);

        // 5. SUBSCRIBE to own shared cart topic succeeds
        StompHeaderAccessor ownCartSub = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        ownCartSub.setUser(authConnect.getUser());
        ownCartSub.setDestination("/topic/cart.SC-MINE");
        ownCartSub.setLeaveMutable(true);
        assertThat(interceptor.preSend(
                MessageBuilder.createMessage(new byte[0], ownCartSub.getMessageHeaders()), dummyChannel))
                .isNotNull();

        // 6. SEND to rider ping topic as CUSTOMER is rejected
        StompHeaderAccessor sendAccessor = StompHeaderAccessor.create(StompCommand.SEND);
        sendAccessor.setUser(authConnect.getUser());
        sendAccessor.setDestination("/app/rider/ORD-9999/ping");
        sendAccessor.setLeaveMutable(true);
        assertThatThrownBy(() -> interceptor.preSend(
                MessageBuilder.createMessage(new byte[0], sendAccessor.getMessageHeaders()), dummyChannel))
                .isInstanceOf(AccessDeniedException.class);

        // 7. SEND to rider ping topic as assigned RIDER succeeds
        User rider = User.builder().id(3L).email("rider1@flyck.dev").role(Role.RIDER).build();
        String riderToken = jwtService.generateToken(rider, null);
        StompHeaderAccessor riderConnect = StompHeaderAccessor.create(StompCommand.CONNECT);
        riderConnect.addNativeHeader("Authorization", "Bearer " + riderToken);
        riderConnect.setLeaveMutable(true);
        interceptor.preSend(MessageBuilder.createMessage(new byte[0], riderConnect.getMessageHeaders()), dummyChannel);

        StompHeaderAccessor riderSend = StompHeaderAccessor.create(StompCommand.SEND);
        riderSend.setUser(riderConnect.getUser());
        riderSend.setDestination("/app/rider/ORD-9999/ping");
        riderSend.setLeaveMutable(true);
        Message<?> allowed = interceptor.preSend(
                MessageBuilder.createMessage(new byte[0], riderSend.getMessageHeaders()), dummyChannel);
        assertThat(allowed).isNotNull();
        Map<String, Object> headers = allowed.getHeaders();
        assertThat(headers).isNotNull();
    }

    @Test
    void rateLimiterBlocksExcessiveAuthAttempts() {
        AuthRateLimiter limiter = new AuthRateLimiter();
        for (int i = 0; i < 20; i++) {
            assertThat(limiter.allow("login:1.2.3.4:test@flyck.dev")).isTrue();
        }
        assertThat(limiter.allow("login:1.2.3.4:test@flyck.dev")).isFalse();
        limiter.reset("login:1.2.3.4:test@flyck.dev");
        assertThat(limiter.allow("login:1.2.3.4:test@flyck.dev")).isTrue();
    }

    @Test
    void orderRouteEndpointBlocksIdorFromUnrelatedCustomer() {
        OrderService orderService = Mockito.mock(OrderService.class);
        OrderRepository orderRepo = Mockito.mock(OrderRepository.class);
        DarkStoreRepository storeRepo = Mockito.mock(DarkStoreRepository.class);
        OsrmRoutingService osrm = Mockito.mock(OsrmRoutingService.class);
        OrderController controller = new OrderController(orderService, orderRepo, storeRepo, osrm);

        Order order = Order.builder().orderReference("ORD-IDOR").customerId(1L).riderId(3L).storeId(1L).build();
        Mockito.when(orderRepo.findByOrderReference("ORD-IDOR")).thenReturn(java.util.Optional.of(order));

        ResponseEntity<?> res = controller.getOrderStreetRoute("ORD-IDOR", 999L, "CUSTOMER");
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void sharedCartBlocksNonMemberReadAndNonHostLock() {
        SharedCartService svc = Mockito.mock(SharedCartService.class);
        SharedCartController controller = new SharedCartController(svc);
        SharedCartSession session = new SharedCartSession(
                "SC-TEST", "INV1-SECRET", 1L, 1L, "Host", "OPEN",
                List.of(new MemberInfo(1L, "Host", true), new MemberInfo(2L, "Member", false)),
                List.of(), null, List.of(), null, "2026-01-01T00:00:00Z");
        Mockito.when(svc.getSession("SC-TEST")).thenReturn(session);

        assertThatThrownBy(() -> controller.get("SC-TEST", 999L, "CUSTOMER"))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.lockAndSplit("SC-TEST", 2L, "CUSTOMER", "EQUAL"))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void inventoryControllerFailsClosedForPickerWithoutStoreIdAndBlocksConfirm() {
        InventoryController controller = new InventoryController(
                Mockito.mock(InventoryService.class),
                Mockito.mock(StoreInventoryRepository.class),
                Mockito.mock(InventoryLedgerRepository.class),
                Mockito.mock(PurchaseOrderRepository.class));

        assertThatThrownBy(() -> controller.getStock("PICKER", 1L, 2L, "SKU-1"))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.getLedger("PICKER", null, 0, 20))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.getPurchaseOrders("PICKER", null, 0, 20))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.confirm("PICKER", new ConfirmOrderRequest("ORD-1")))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void mediaControllerBlocksDisallowedCategoriesEmptyContentTypeAndUnsignedPrivateReads() throws Exception {
        LocalDevMediaStorageService storage = new LocalDevMediaStorageService(
                System.getProperty("java.io.tmpdir"), generateRandomBase64Key(), 8080, new MockEnvironment());
        MediaController controller = new MediaController(storage);

        assertThatThrownBy(() -> controller.createPresignedPut(new PresignRequest("../../../etc", "a.jpg", "image/jpeg")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.createPresignedPut(new PresignRequest("packed-bags", "evil.exe", "application/octet-stream")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.createPresignedPut(
                new PresignRequest("catalog", "a.jpg", "image/jpeg"), 1L, "CUSTOMER", null))
                .isInstanceOf(AccessDeniedException.class);

        MockHttpServletRequest putReq = new MockHttpServletRequest("PUT", "/api/v1/media/upload");
        ResponseEntity<?> emptyCtRes = controller.uploadLocalDev(
                "refund-claims/1/test.jpg", "image/jpeg", Instant.now().plusSeconds(60).getEpochSecond(),
                "sig", putReq, new byte[]{1, 2, 3, 4});
        assertThat(emptyCtRes.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        MockHttpServletRequest getReq = new MockHttpServletRequest("GET", "/api/v1/media/files/refund-claims/1/secret.jpg");
        ResponseEntity<?> privateReadRes = controller.readLocalDevFile(null, null, "CUSTOMER", getReq);
        assertThat(privateReadRes.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void supportControllerRejectsVideoChallengeOnClosedTicket() {
        SupportTicketRepository ticketRepo = Mockito.mock(SupportTicketRepository.class);
        SupportController controller = new SupportController(
                ticketRepo,
                Mockito.mock(OrderRepository.class),
                Mockito.mock(ProductRepository.class),
                Mockito.mock(LocalDevMediaStorageService.class),
                Mockito.mock(ImageForensicsService.class),
                Mockito.mock(TransactionTemplate.class));

        SupportTicket rejected = SupportTicket.builder()
                .ticketRef("SUP-1").customerId(5L).status(TicketStatus.REJECTED).build();
        Mockito.when(ticketRepo.lockByTicketRef("SUP-1")).thenReturn(java.util.Optional.of(rejected));

        assertThatThrownBy(() -> controller.submitVideoChallenge(
                "SUP-1", 5L, new VideoChallengeRequest("refund-videos/5/clip.webm")))
                .isInstanceOf(IllegalStateException.class);
    }
}
