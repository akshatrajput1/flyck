package com.flyck.realtime.config;

import java.security.Principal;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

import com.flyck.auth.security.JwtService;
import com.flyck.order.repository.OrderRepository;
import com.flyck.sharedcart.service.SharedCartService;

import io.jsonwebtoken.Claims;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private static final Pattern STORE_TOPIC = Pattern.compile("^/topic/stores/(\\d+)/orders$");
    private static final Pattern STORE_INVENTORY_TOPIC = Pattern.compile("^/topic/stores/(\\d+)/inventory$");
    private static final Pattern ADMIN_REPLENISHMENT_TOPIC = Pattern.compile("^/topic/admin/replenishment$");
    private static final Pattern ADMIN_SUPPORT_TOPIC = Pattern.compile("^/topic/admin/support$");
    private static final Pattern ORDER_TOPIC = Pattern.compile("^/topic/orders/([A-Za-z0-9-]+)(/location)?$");
    private static final Pattern CART_TOPIC = Pattern.compile("^/topic/cart\\.([A-Za-z0-9_-]+)$");
    private static final Pattern RIDER_PING_APP = Pattern.compile("^/app/rider/([A-Za-z0-9-]+)/ping$");
    private static final Pattern CART_APP = Pattern.compile("^/app/cart/([A-Za-z0-9_-]+)(/.*)?$");

    private final JwtService jwtService;
    private final OrderRepository orderRepo;
    private final SharedCartService sharedCartService;

    @Value("${flyck.cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173}")
    private List<String> allowedOrigins = List.of("http://localhost:5173", "http://127.0.0.1:5173");

    public WebSocketConfig(JwtService jwtService, OrderRepository orderRepo) {
        this(jwtService, orderRepo, null);
    }

    @Autowired
    public WebSocketConfig(
            JwtService jwtService,
            OrderRepository orderRepo,
            @Lazy SharedCartService sharedCartService) {
        this.jwtService = jwtService;
        this.orderRepo = orderRepo;
        this.sharedCartService = sharedCartService;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic");
        registry.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        String[] patterns = allowedOrigins.stream()
                .map(String::trim)
                .filter(s -> !s.isBlank() && !"*".equals(s))
                .toArray(String[]::new);
        registry.addEndpoint("/ws")
                .setAllowedOrigins(patterns);
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                StompHeaderAccessor accessor =
                        MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
                if (accessor == null) {
                    return message;
                }

                StompCommand command = accessor.getCommand();
                if (StompCommand.CONNECT.equals(command) || StompCommand.STOMP.equals(command)) {
                    String authHeader = accessor.getFirstNativeHeader("Authorization");
                    if (authHeader == null) {
                        authHeader = accessor.getFirstNativeHeader("authorization");
                    }
                    if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                        throw new AccessDeniedException("A valid token is required to connect");
                    }
                    String token = authHeader.substring(7).trim();
                    Claims claims;
                    try {
                        claims = jwtService.extractAllClaims(token);
                    } catch (Exception ex) {
                        throw new AccessDeniedException("A valid token is required to connect");
                    }
                    String typ = claims.get("typ", String.class);
                    if ((typ != null && !"access".equals(typ)) || !jwtService.isClaimsActive(claims)) {
                        throw new AccessDeniedException("Token is expired or revoked");
                    }
                    String role = claims.get("role", String.class);
                    var authorities = role != null
                            ? List.of(new SimpleGrantedAuthority("ROLE_" + role))
                            : List.<SimpleGrantedAuthority>of();
                    var auth = new UsernamePasswordAuthenticationToken(claims.getSubject(), null, authorities);
                    auth.setDetails(claims);
                    accessor.setUser(auth);
                } else if (StompCommand.SEND.equals(command)) {
                    if (!canSend(accessor.getUser(), accessor.getDestination())) {
                        throw new AccessDeniedException("Not allowed to publish to this destination");
                    }
                } else if (StompCommand.SUBSCRIBE.equals(command)) {
                    if (!canSubscribe(accessor.getUser(), accessor.getDestination())) {
                        throw new AccessDeniedException("Not allowed to subscribe to this topic");
                    }
                }
                return message;
            }
        });
    }

    /**
     * Allow-list: anything not matched exactly, including wildcards, is refused.
     */
    boolean canSubscribe(Principal principal, String destination) {
        Claims claims = extractClaims(principal);
        if (destination == null || claims == null) {
            return false;
        }
        String role = claims.get("role", String.class);
        Number userId = claims.get("userId", Number.class);
        Number storeId = claims.get("storeId", Number.class);

        Matcher store = STORE_TOPIC.matcher(destination);
        if (store.matches()) {
            return "ADMIN".equals(role) || ("PICKER".equals(role) && storeId != null
                    && store.group(1).equals(String.valueOf(storeId.longValue())));
        }

        Matcher storeInventory = STORE_INVENTORY_TOPIC.matcher(destination);
        if (storeInventory.matches()) {
            // Authenticated storefront users, pickers, and admins can listen for live restock flips
            return role != null;
        }

        if (ADMIN_REPLENISHMENT_TOPIC.matcher(destination).matches()) {
            return "ADMIN".equals(role);
        }

        if (ADMIN_SUPPORT_TOPIC.matcher(destination).matches()) {
            return "ADMIN".equals(role);
        }

        Matcher cart = CART_TOPIC.matcher(destination);
        if (cart.matches()) {
            if (userId == null) {
                return false;
            }
            if ("ADMIN".equals(role)) {
                return true;
            }
            return "CUSTOMER".equals(role) && sharedCartService != null
                    && sharedCartService.isMember(cart.group(1), userId.longValue());
        }

        Matcher order = ORDER_TOPIC.matcher(destination);
        if (!order.matches() || userId == null) {
            return false;
        }
        Long uid = userId.longValue();
        return orderRepo.findByOrderReference(order.group(1))
                .map(o -> "ADMIN".equals(role) || uid.equals(o.getCustomerId()) || uid.equals(o.getRiderId()))
                .orElse(false);
    }

    boolean canSend(Principal principal, String destination) {
        Claims claims = extractClaims(principal);
        if (destination == null || claims == null) {
            return false;
        }
        String role = claims.get("role", String.class);
        Number userId = claims.get("userId", Number.class);
        if (userId == null) {
            return false;
        }
        Long uid = userId.longValue();

        Matcher riderPing = RIDER_PING_APP.matcher(destination);
        if (riderPing.matches()) {
            if ("ADMIN".equals(role)) {
                return true;
            }
            if (!"RIDER".equals(role)) {
                return false;
            }
            return orderRepo.findByOrderReference(riderPing.group(1))
                    .map(o -> uid.equals(o.getRiderId()))
                    .orElse(false);
        }

        Matcher cartApp = CART_APP.matcher(destination);
        if (cartApp.matches()) {
            if ("ADMIN".equals(role)) {
                return true;
            }
            return "CUSTOMER".equals(role) && sharedCartService != null
                    && sharedCartService.isMember(cartApp.group(1), uid);
        }

        return false;
    }

    private Claims extractClaims(Principal principal) {
        if (!(principal instanceof UsernamePasswordAuthenticationToken auth)
                || !(auth.getDetails() instanceof Claims claims)) {
            return null;
        }
        return claims;
    }
}
