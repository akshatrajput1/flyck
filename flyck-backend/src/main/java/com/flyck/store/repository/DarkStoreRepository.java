package com.flyck.store.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.flyck.store.entity.DarkStore;

public interface DarkStoreRepository extends JpaRepository<DarkStore, Long> {

    List<DarkStore> findByActiveTrue();
}
