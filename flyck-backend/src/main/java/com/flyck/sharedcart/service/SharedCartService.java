package com.flyck.sharedcart.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.flyck.auth.entity.User;
import com.flyck.auth.repository.UserRepository;
import com.flyck.cart.dto.CartQuote;
import com.flyck.cart.entity.CartItem;
import com.flyck.cart.service.PricingEngineService;
import com.flyck.catalog.entity.Product;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.common.tx.AfterCommit;
import com.flyck.inventory.entity.StoreInventory;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.order.dto.CheckoutRequest;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.service.OrderService;
import com.flyck.sharedcart.dto.SharedCartDtos.MemberInfo;
import com.flyck.sharedcart.dto.SharedCartDtos.MemberSplitShare;
import com.flyck.sharedcart.dto.SharedCartDtos.SharedCartItem;
import com.flyck.sharedcart.dto.SharedCartDtos.SharedCartSession;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class SharedCartService {

    private static final String HASH_PREFIX = "shared_cart:";
    private static final String COMMIT_LOCK_PREFIX = "shared_cart:commit_lock:";
    private static final Duration COMMIT_LOCK_TTL = Duration.ofSeconds(20);
    private static final String OP_LOCK_PREFIX = "shared_cart:op_lock:";
    private static final Duration OP_LOCK_TTL = Duration.ofSeconds(3);
    private static final Duration OP_LOCK_WAIT = Duration.ofMillis(1500);
    private static final long OP_LOCK_RETRY_MILLIS = 40L;
    private static final DefaultRedisScript<Long> RELEASE_LOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);
    private static final Duration SESSION_TTL = Duration.ofHours(24);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final StringRedisTemplate redisTemplate;
    private final UserRepository userRepo;
    private final ProductRepository productRepo;
    private final StoreInventoryRepository inventoryRepo;
    private final PricingEngineService pricingEngineService;
    private final OrderService orderService;
    private final SimpMessagingTemplate messagingTemplate;
    private final Gson gson = new Gson();

    @Value("${flyck.demo-mode:false}")
    private boolean demoMode;

    public SharedCartSession createSession(Long hostUserId, Long storeId) {
        User host = userRepo.findById(hostUserId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        String sessionId = "SC-" + randomToken(9).toUpperCase();
        String inviteCode = randomToken(12);

        SharedCartSession session = new SharedCartSession(
                sessionId,
                inviteCode,
                storeId,
                host.getId(),
                host.getName(),
                "OPEN",
                List.of(new MemberInfo(host.getId(), host.getName(), true)),
                List.of(),
                null,
                List.of(),
                null,
                Instant.now().toString()
        );
        saveAndBroadcast(session);
        return session;
    }

    public SharedCartSession getSession(String sessionId) {
        String key = HASH_PREFIX + sessionId;
        HashOperations<String, String, String> ops = redisTemplate.opsForHash();
        String metaJson = ops.get(key, "meta");
        if (metaJson == null) {
            throw new IllegalArgumentException("Shared cart session not found or expired: " + sessionId);
        }
        SharedCartSession base = gson.fromJson(metaJson, SharedCartSession.class);
        String itemsJson = ops.get(key, "items");
        String sharesJson = ops.get(key, "shares");

        List<SharedCartItem> items = itemsJson != null
                ? gson.fromJson(itemsJson, new TypeToken<List<SharedCartItem>>() {}.getType())
                : base.items();
        List<MemberSplitShare> shares = sharesJson != null
                ? gson.fromJson(sharesJson, new TypeToken<List<MemberSplitShare>>() {}.getType())
                : base.splitShares();

        return new SharedCartSession(
                base.sessionId(), base.inviteCode(), base.storeId(),
                base.hostUserId(), base.hostName(), base.status(),
                base.members(), items, base.lockedQuote(), shares,
                base.committedOrderReference(), base.updatedAtIso()
        );
    }

    public boolean isMember(String sessionId, Long userId) {
        if (sessionId == null || userId == null) {
            return false;
        }
        try {
            SharedCartSession session = getSession(sessionId);
            return session.members().stream().anyMatch(m -> userId.equals(m.userId()));
        } catch (Exception ex) {
            return false;
        }
    }

    public SharedCartSession joinSession(String sessionId, Long userId, String providedInviteCode) {
        return withSessionOperationLock(sessionId, () -> joinSessionLocked(sessionId, userId, providedInviteCode));
    }

    private SharedCartSession joinSessionLocked(String sessionId, Long userId, String providedInviteCode) {
        SharedCartSession session = getSession(sessionId);
        boolean alreadyMember = session.members().stream().anyMatch(m -> m.userId().equals(userId));
        if (!alreadyMember) {
            if (providedInviteCode == null || providedInviteCode.isBlank()
                    || session.inviteCode() == null
                    || !MessageDigest.isEqual(
                            session.inviteCode().getBytes(StandardCharsets.UTF_8),
                            providedInviteCode.trim().getBytes(StandardCharsets.UTF_8))) {
                throw new AccessDeniedException("Invalid shared cart invite code");
            }
        }
        User user = userRepo.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));

        List<MemberInfo> members = new ArrayList<>(session.members());
        if (!alreadyMember) {
            members.add(new MemberInfo(user.getId(), user.getName(), false));
        }

        SharedCartSession updated = new SharedCartSession(
                session.sessionId(), session.inviteCode(), session.storeId(),
                session.hostUserId(), session.hostName(), session.status(),
                members, session.items(), session.lockedQuote(), session.splitShares(),
                session.committedOrderReference(), Instant.now().toString()
        );
        saveAndBroadcast(updated);
        return updated;
    }

    public SharedCartSession upsertItem(String sessionId, Long userId, String sku, int quantity) {
        return withSessionOperationLock(sessionId, () -> upsertItemLocked(sessionId, userId, sku, quantity));
    }

    private SharedCartSession upsertItemLocked(String sessionId, Long userId, String sku, int quantity) {
        SharedCartSession session = getSession(sessionId);
        boolean isMember = session.members().stream().anyMatch(m -> m.userId().equals(userId));
        if (!isMember) {
            throw new AccessDeniedException("Join this shared cart session first using its invite code");
        }
        if (!"OPEN".equals(session.status())) {
            throw new IllegalStateException("Shared cart is already locked for split payment");
        }
        User actor = userRepo.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        Product product = productRepo.findBySku(sku)
                .orElseThrow(() -> new IllegalArgumentException("Product not found: " + sku));

        if (quantity > 0) {
            StoreInventory inv = inventoryRepo.findByStoreIdAndSku(session.storeId(), sku)
                    .orElseThrow(() -> new IllegalArgumentException("SKU not stocked in store"));
            if (inv.getAvailableStock() < quantity) {
                throw new IllegalStateException("Only " + inv.getAvailableStock() + " units left in stock");
            }
        }

        Map<String, SharedCartItem> itemMap = new LinkedHashMap<>();
        for (SharedCartItem item : session.items()) {
            itemMap.put(item.sku(), item);
        }
        if (quantity <= 0) {
            itemMap.remove(sku);
        } else {
            itemMap.put(sku, new SharedCartItem(
                    product.getSku(),
                    product.getName(),
                    product.getUnit(),
                    product.getSellingPrice(),
                    quantity,
                    actor.getId(),
                    actor.getName(),
                    null,
                    null
            ));
        }

        SharedCartSession updated = new SharedCartSession(
                session.sessionId(), session.inviteCode(), session.storeId(),
                session.hostUserId(), session.hostName(), "OPEN",
                session.members(), new ArrayList<>(itemMap.values()),
                null, List.of(), null, Instant.now().toString()
        );
        saveAndBroadcast(updated);
        return updated;
    }

    /**
     * Serializes concurrent read-modify-write mutations of one session hash with a short
     * Redis lock so parallel joins/item updates cannot silently drop each other's writes.
     */
    private <T> T withSessionOperationLock(String sessionId, Supplier<T> action) {
        String lockKey = OP_LOCK_PREFIX + sessionId;
        String lockToken = UUID.randomUUID().toString();
        long deadline = System.nanoTime() + OP_LOCK_WAIT.toNanos();
        boolean acquired = false;
        while (true) {
            Boolean ok = redisTemplate.opsForValue().setIfAbsent(lockKey, lockToken, OP_LOCK_TTL);
            if (Boolean.TRUE.equals(ok)) {
                acquired = true;
                break;
            }
            if (System.nanoTime() >= deadline) {
                break;
            }
            try {
                Thread.sleep(OP_LOCK_RETRY_MILLIS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (!acquired) {
            throw new IllegalStateException("Shared cart is busy; please retry shortly");
        }
        try {
            return action.get();
        } finally {
            releaseLock(lockKey, lockToken);
        }
    }

    public SharedCartSession lockAndSplitUpi(String sessionId, Long requesterId, String splitMode) {
        SharedCartSession session = getSession(sessionId);
        if (session.items().isEmpty()) {
            throw new IllegalStateException("Cannot lock an empty shared cart");
        }

        List<CartItem> pseudoItems = session.items().stream()
                .map(i -> CartItem.builder()
                        .userId(session.hostUserId())
                        .storeId(session.storeId())
                        .sku(i.sku())
                        .quantity(i.quantity())
                        .batchId(i.batchId())
                        .freshnessTag(i.freshnessTag())
                        .build())
                .toList();

        CartQuote quote = pricingEngineService.lockQuoteForItems(session.hostUserId(), pseudoItems, null, BigDecimal.ZERO);
        List<MemberInfo> members = session.members();
        List<MemberSplitShare> shares = buildShares(session, quote.grandTotal(), members, splitMode);

        SharedCartSession updated = new SharedCartSession(
                session.sessionId(), session.inviteCode(), session.storeId(),
                session.hostUserId(), session.hostName(), "PAYMENT_LOCKED",
                members, session.items(), quote, shares,
                null, Instant.now().toString()
        );
        saveAndBroadcast(updated);
        return updated;
    }

    @Transactional
    public SharedCartSession markMemberSharePaid(
            String sessionId,
            Long memberUserId,
            String deliveryAddress,
            Double deliveryLat,
            Double deliveryLng) {
        if (!demoMode) {
            throw new IllegalStateException(
                    "Client-triggered share payment confirmation is disabled in production; settle via payment webhook.");
        }
        return confirmVerifiedMemberShare(sessionId, memberUserId, deliveryAddress, deliveryLat, deliveryLng);
    }

    @Transactional
    public SharedCartSession confirmVerifiedMemberShare(
            String sessionId,
            Long memberUserId,
            String deliveryAddress,
            Double deliveryLat,
            Double deliveryLng) {
        String lockKey = COMMIT_LOCK_PREFIX + sessionId;
        String lockToken = UUID.randomUUID().toString();
        boolean lockAcquired = tryAcquireCommitLock(lockKey, lockToken);
        if (!lockAcquired) {
            throw new IllegalStateException("Shared cart checkout is already being committed; retry shortly");
        }
        boolean releaseRegistered = false;
        try {
            // Re-read AFTER the atomic Redis lock so the all-paid commit sees any
            // committedOrderReference written by a concurrent finalizer.
            SharedCartSession session = getSession(sessionId);
            if (!"PAYMENT_LOCKED".equals(session.status()) || session.lockedQuote() == null) {
                throw new IllegalStateException("Shared cart quote is not locked yet");
            }

            List<MemberSplitShare> updatedShares = new ArrayList<>();
            boolean found = false;
            for (MemberSplitShare share : session.splitShares()) {
                if (share.userId().equals(memberUserId)) {
                    found = true;
                    updatedShares.add(new MemberSplitShare(
                            share.userId(), share.name(), share.amountInr(),
                            share.upiDeepLink(), "PAID", Instant.now().toString()));
                } else {
                    updatedShares.add(share);
                }
            }
            if (!found) {
                throw new IllegalArgumentException("Member is not part of this split payment");
            }

            boolean allPaid = updatedShares.stream().allMatch(s -> "PAID".equals(s.status()));
            String orderRef = session.committedOrderReference();
            String nextStatus = session.status();

            if (allPaid && orderRef == null) {
                Order committed = orderService.checkoutFromSharedCartQuote(
                        session.hostUserId(),
                        session.lockedQuote(),
                        new CheckoutRequest(
                                deliveryAddress != null && !deliveryAddress.isBlank() ? deliveryAddress : "Shared Cart Group Pin",
                                deliveryLat != null ? deliveryLat : 21.201,
                                deliveryLng != null ? deliveryLng : 81.355,
                                PaymentMethod.ONLINE,
                                session.lockedQuote().appliedCoupon(),
                                BigDecimal.ZERO,
                                "Shared Cart " + session.sessionId() + " (" + updatedShares.size() + " payers)",
                                session.lockedQuote().quoteId()
                        )
                );
                orderRef = committed.getOrderReference();
                nextStatus = "SETTLED";
            }

            SharedCartSession updated = new SharedCartSession(
                    session.sessionId(), session.inviteCode(), session.storeId(),
                    session.hostUserId(), session.hostName(), nextStatus,
                    session.members(), session.items(), session.lockedQuote(), updatedShares,
                    orderRef, Instant.now().toString()
            );
            saveAndBroadcast(updated);
            if (lockAcquired) {
                releaseRegistered = registerLockReleaseAfterCompletion(lockKey, lockToken);
            }
            return updated;
        } finally {
            if (lockAcquired && !releaseRegistered) {
                releaseLock(lockKey, lockToken);
            }
        }
    }

    /**
     * Atomic SET NX PX lock. Returns false only when another holder owns the lock;
     * Redis errors fail closed so two finalizers can never commit concurrently.
     */
    private boolean tryAcquireCommitLock(String lockKey, String lockToken) {
        try {
            Boolean acquired = redisTemplate.opsForValue()
                    .setIfAbsent(lockKey, lockToken, COMMIT_LOCK_TTL);
            return Boolean.TRUE.equals(acquired);
        } catch (Exception ex) {
            log.error("Shared cart commit lock backend unavailable: {}", ex.getMessage());
            throw new IllegalStateException("Shared cart checkout cannot be serialized right now; retry shortly");
        }
    }

    private boolean registerLockReleaseAfterCompletion(String lockKey, String lockToken) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return false;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                releaseLock(lockKey, lockToken);
            }
        });
        return true;
    }

    private void releaseLock(String lockKey, String lockToken) {
        try {
            redisTemplate.execute(RELEASE_LOCK_SCRIPT, List.of(lockKey), lockToken);
        } catch (Exception ex) {
            log.warn("Unable to release shared cart lock for {}: {}", lockKey, ex.getMessage());
        }
    }

    private List<MemberSplitShare> buildShares(
            SharedCartSession session,
            BigDecimal grandTotal,
            List<MemberInfo> members,
            String splitMode) {
        int count = Math.max(1, members.size());
        List<MemberSplitShare> shares = new ArrayList<>();

        if ("BY_ITEM".equalsIgnoreCase(splitMode)) {
            Map<Long, BigDecimal> rawByUser = new LinkedHashMap<>();
            for (MemberInfo m : members) {
                rawByUser.put(m.userId(), BigDecimal.ZERO);
            }
            BigDecimal itemsSum = BigDecimal.ZERO;
            for (SharedCartItem item : session.items()) {
                BigDecimal line = item.unitPrice().multiply(BigDecimal.valueOf(item.quantity()));
                itemsSum = itemsSum.add(line);
                rawByUser.merge(item.addedByUserId(), line, BigDecimal::add);
            }
            BigDecimal extraFees = grandTotal.subtract(itemsSum);
            BigDecimal feePerMember = extraFees.divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
            BigDecimal running = BigDecimal.ZERO;

            for (int i = 0; i < members.size(); i++) {
                MemberInfo m = members.get(i);
                BigDecimal amt = (i == members.size() - 1)
                        ? grandTotal.subtract(running).max(BigDecimal.ZERO)
                        : rawByUser.getOrDefault(m.userId(), BigDecimal.ZERO).add(feePerMember).max(BigDecimal.ZERO);
                running = running.add(amt);
                shares.add(new MemberSplitShare(
                        m.userId(), m.name(), amt.setScale(2, RoundingMode.HALF_UP),
                        buildUpiLink(session.sessionId(), m.name(), amt),
                        "PENDING", null));
            }
            return shares;
        }

        BigDecimal perPerson = grandTotal.divide(BigDecimal.valueOf(count), 2, RoundingMode.DOWN);
        BigDecimal remainder = grandTotal.subtract(perPerson.multiply(BigDecimal.valueOf(count)));
        for (int i = 0; i < members.size(); i++) {
            MemberInfo m = members.get(i);
            BigDecimal amt = (i == 0) ? perPerson.add(remainder) : perPerson;
            shares.add(new MemberSplitShare(
                    m.userId(), m.name(), amt.setScale(2, RoundingMode.HALF_UP),
                    buildUpiLink(session.sessionId(), m.name(), amt),
                    "PENDING", null));
        }
        return shares;
    }

    private String buildUpiLink(String sessionId, String memberName, BigDecimal amount) {
        String note = URLEncoder.encode("Flyck Split " + sessionId + " - " + memberName, StandardCharsets.UTF_8);
        return "upi://pay?pa=flyck@upi&pn=FlyckQuick&am=" + amount.setScale(2, RoundingMode.HALF_UP) + "&cu=INR&tn=" + note;
    }

    private String randomToken(int byteLen) {
        byte[] buf = new byte[byteLen];
        SECURE_RANDOM.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    private void saveAndBroadcast(SharedCartSession session) {
        String key = HASH_PREFIX + session.sessionId();
        HashOperations<String, String, String> ops = redisTemplate.opsForHash();
        ops.put(key, "meta", gson.toJson(session));
        ops.put(key, "items", gson.toJson(session.items()));
        ops.put(key, "shares", gson.toJson(session.splitShares()));
        redisTemplate.expire(key, SESSION_TTL);

        String sessionId = session.sessionId();
        AfterCommit.run(() -> messagingTemplate.convertAndSend("/topic/cart." + sessionId, session));
    }
}
