package com.flyck.auth.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import com.flyck.auth.entity.RiderProfile;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;

public interface RiderProfileRepository extends JpaRepository<RiderProfile, Long> {

    Optional<RiderProfile> findByUserId(Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM RiderProfile r WHERE r.userId = :userId")
    Optional<RiderProfile> lockByUserId(@Param("userId") Long userId);

    List<RiderProfile> findByOnlineTrueAndBusyFalse();

    // Redis GEO set "riders:geo" stores userId values (see LiveOpsService), so candidates are user IDs only.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(
            @QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("""
        SELECT r FROM RiderProfile r
        WHERE r.online = true AND r.busy = false
          AND r.userId IN :candidateIds
        """)
    List<RiderProfile> lockFirstAvailableAmong(
            @Param("candidateIds") Collection<Long> candidateIds,
            Pageable pageable
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(
            @QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("""
        SELECT r FROM RiderProfile r
        WHERE r.online = true AND r.busy = false
        ORDER BY r.id ASC
        """)
    List<RiderProfile> lockAnyAvailableRider(Pageable pageable);
}
