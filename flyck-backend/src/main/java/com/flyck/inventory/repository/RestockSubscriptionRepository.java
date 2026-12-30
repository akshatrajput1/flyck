package com.flyck.inventory.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.flyck.inventory.entity.RestockSubscription;

public interface RestockSubscriptionRepository extends JpaRepository<RestockSubscription, Long> {

    Optional<RestockSubscription> findByUserIdAndStoreIdAndSkuAndNotifiedFalse(Long userId, Long storeId, String sku);

    List<RestockSubscription> findByStoreIdAndSkuAndNotifiedFalse(Long storeId, String sku);

    List<RestockSubscription> findByUserIdAndStoreIdAndSkuInAndNotifiedFalse(
            Long userId, Long storeId, Collection<String> skus);

    void deleteByUserIdAndStoreIdAndSkuAndNotifiedFalse(Long userId, Long storeId, String sku);
}
