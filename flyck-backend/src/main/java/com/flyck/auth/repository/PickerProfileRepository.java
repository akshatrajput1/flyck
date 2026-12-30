package com.flyck.auth.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.flyck.auth.entity.PickerProfile;

public interface PickerProfileRepository extends JpaRepository<PickerProfile, Long> {

    Optional<PickerProfile> findByUserId(Long userId);
}
