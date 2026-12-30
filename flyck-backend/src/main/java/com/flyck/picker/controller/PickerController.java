package com.flyck.picker.controller;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.auth.entity.PickerProfile;
import com.flyck.auth.repository.PickerProfileRepository;
import com.flyck.order.dto.PickerManifestDto;
import com.flyck.order.dto.PickerOrderResponse;
import com.flyck.order.dto.SubstituteItemRequest;
import com.flyck.order.service.OrderService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/picker")
@RequiredArgsConstructor
public class PickerController {

    private final PickerProfileRepository pickerRepo;
    private final OrderService orderService;

    public record VerifyBatchRequest(@NotBlank @Size(max = 64) String batchCode) {}

    public record PackOrderRequest(@Size(max = 256) String packedBagPhotoKey) {}

    @GetMapping("/profile")
    public PickerProfile getProfile(@RequestAttribute("userId") Long userId) {
        return pickerRepo.findByUserId(userId)
                .orElseThrow(() -> new IllegalStateException("Picker profile not found"));
    }

    @PostMapping("/shift")
    public PickerProfile toggleShift(
            @RequestAttribute("userId") Long userId,
            @RequestParam boolean onShift) {
        PickerProfile profile = getProfile(userId);
        profile.setOnShift(onShift);
        return pickerRepo.save(profile);
    }

    @GetMapping("/orders")
    public List<PickerOrderResponse> getStoreQueue(@RequestAttribute("userId") Long userId) {
        PickerProfile profile = getProfile(userId);
        return orderService.getStoreQueueForPicker(profile.getAssignedStoreId()).stream()
                .map(PickerOrderResponse::from)
                .toList();
    }

    @GetMapping("/orders/{orderRef}/manifest")
    public PickerManifestDto getOrderManifest(
            @RequestAttribute("userId") Long userId,
            @PathVariable String orderRef) {
        PickerProfile profile = getProfile(userId);
        return orderService.getPickerManifest(orderRef, profile.getAssignedStoreId());
    }

    @PostMapping("/orders/{orderRef}/start")
    public PickerOrderResponse startPicking(
            @RequestAttribute("userId") Long userId,
            @PathVariable String orderRef) {
        PickerProfile profile = getProfile(userId);
        return PickerOrderResponse.from(orderService.startPicking(orderRef, userId, profile.getAssignedStoreId()));
    }

    @PostMapping("/orders/{orderRef}/items/{itemId}/toggle")
    public PickerOrderResponse togglePicked(
            @RequestAttribute("userId") Long userId,
            @PathVariable String orderRef,
            @PathVariable Long itemId) {
        PickerProfile profile = getProfile(userId);
        return PickerOrderResponse.from(orderService.toggleItemPicked(orderRef, itemId, profile.getAssignedStoreId()));
    }

    @PostMapping("/orders/{orderRef}/items/{itemId}/verify-batch")
    public PickerOrderResponse verifyBatch(
            @RequestAttribute("userId") Long userId,
            @PathVariable String orderRef,
            @PathVariable Long itemId,
            @Valid @RequestBody VerifyBatchRequest req) {
        PickerProfile profile = getProfile(userId);
        return PickerOrderResponse.from(
                orderService.verifyItemBatch(orderRef, itemId, profile.getAssignedStoreId(), req.batchCode()));
    }

    @PostMapping("/orders/{orderRef}/items/{itemId}/substitute")
    public PickerOrderResponse substituteOrRefundItem(
            @RequestAttribute("userId") Long userId,
            @PathVariable String orderRef,
            @PathVariable Long itemId,
            @Valid @RequestBody SubstituteItemRequest req) {
        PickerProfile profile = getProfile(userId);
        return PickerOrderResponse.from(orderService.resolveUnavailablePickItem(
                orderRef,
                itemId,
                profile.getAssignedStoreId(),
                req.replacementSku(),
                req.refundUnavailable()
        ));
    }

    @PostMapping("/orders/{orderRef}/pack")
    public PickerOrderResponse packOrder(
            @RequestAttribute("userId") Long userId,
            @PathVariable String orderRef,
            @Valid @RequestBody(required = false) PackOrderRequest req) {
        PickerProfile profile = getProfile(userId);
        String photoKey = req != null ? req.packedBagPhotoKey() : null;
        return PickerOrderResponse.from(
                orderService.markPackedAndAssignRider(orderRef, userId, profile.getAssignedStoreId(), photoKey));
    }
}
