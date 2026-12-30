package com.flyck.address.controller;

import java.util.List;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.address.entity.CustomerAddress;
import com.flyck.address.entity.CustomerAddress.AddressLabel;
import com.flyck.address.repository.CustomerAddressRepository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/addresses")
@RequiredArgsConstructor
public class CustomerAddressController {

    private final CustomerAddressRepository addressRepo;

    public record SaveAddressRequest(
            AddressLabel label,
            @NotBlank @Size(max = 120) String flatOrHouse,
            @NotBlank @Size(max = 200) String streetArea,
            @Size(max = 160) String landmark,
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double latitude,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double longitude,
            Boolean isDefault
            ) {}

    @GetMapping
    public List<CustomerAddress> getMyAddresses(@RequestAttribute("userId") Long userId) {
        return addressRepo.findByUserIdOrderByIsDefaultDescIdDesc(userId);
    }

    @PostMapping
    @Transactional
    public CustomerAddress saveAddress(
            @RequestAttribute("userId") Long userId,
            @Valid @RequestBody SaveAddressRequest req) {
        List<CustomerAddress> existing = addressRepo.findByUserIdOrderByIsDefaultDescIdDesc(userId);
        boolean makeDefault = existing.isEmpty() || Boolean.TRUE.equals(req.isDefault());

        if (makeDefault) {
            existing.forEach(addr -> addr.setIsDefault(false));
            addressRepo.saveAll(existing);
        }

        CustomerAddress saved = CustomerAddress.builder()
                .userId(userId)
                .label(req.label() != null ? req.label() : AddressLabel.HOME)
                .flatOrHouse(req.flatOrHouse().trim())
                .streetArea(req.streetArea().trim())
                .landmark(req.landmark() != null ? req.landmark().trim() : null)
                .latitude(req.latitude())
                .longitude(req.longitude())
                .isDefault(makeDefault)
                .build();

        return addressRepo.save(saved);
    }

    @DeleteMapping("/{id}")
    @Transactional
    public void deleteAddress(@RequestAttribute("userId") Long userId, @PathVariable Long id) {
        CustomerAddress addr = addressRepo.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new IllegalArgumentException("Address not found"));
        addressRepo.delete(addr);
    }
}
