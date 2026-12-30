package com.flyck.sharedcart;

import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

public final class SharedCartCheckoutGuard {

    private SharedCartCheckoutGuard() {
    }

    /**
     * Local demo may still mark a shared-cart quote paid with a synthetic SPLIT transaction.
     * Production must not: that path never collects money.
     */
    public static void rejectSyntheticPaidCheckoutInProd(Environment environment) {
        if (environment != null && environment.acceptsProfiles(Profiles.of("prod", "production"))) {
            throw new IllegalStateException(
                    "Shared-cart checkout cannot mark an order paid with a synthetic SPLIT transaction in production. Use cash on delivery or Razorpay.");
        }
    }
}
