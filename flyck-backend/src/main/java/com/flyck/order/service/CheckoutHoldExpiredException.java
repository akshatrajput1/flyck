package com.flyck.order.service;

/**
 * The 5-minute FEFO checkout hold is no longer active. Callers cancel the pending order
 * after the surrounding transaction rolls back, then surface a 409.
 */
public class CheckoutHoldExpiredException extends RuntimeException {

    public CheckoutHoldExpiredException(String orderReference) {
        super(orderReference);
    }
}
