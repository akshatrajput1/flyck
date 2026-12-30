package com.flyck.address.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.flyck.address.entity.CustomerAddress;

public interface CustomerAddressRepository extends JpaRepository<CustomerAddress, Long> {

    List<CustomerAddress> findByUserIdOrderByIsDefaultDescIdDesc(Long userId);

    Optional<CustomerAddress> findByIdAndUserId(Long id, Long userId);
}
