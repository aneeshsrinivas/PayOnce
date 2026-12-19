package com.payonce.processor;

import org.springframework.stereotype.Component;

@Component
public class PaymentProcessorRegistry {

    public static final String DEFAULT_PROVIDER = "MOCK";

    private final MockPaymentProcessorAdapter mockAdapter;
    private final HyperswitchPaymentProcessorAdapter hyperswitchAdapter;

    public PaymentProcessorRegistry(
            MockPaymentProcessorAdapter mockAdapter,
            HyperswitchPaymentProcessorAdapter hyperswitchAdapter) {
        this.mockAdapter = mockAdapter;
        this.hyperswitchAdapter = hyperswitchAdapter;
    }

    public PaymentProcessor resolve(String provider) {
        if (provider == null || provider.isBlank() || DEFAULT_PROVIDER.equalsIgnoreCase(provider)) {
            return mockAdapter;
        }
        if (HyperswitchPaymentProcessorAdapter.PROVIDER_ID.equalsIgnoreCase(provider)) {
            return hyperswitchAdapter;
        }
        throw new IllegalArgumentException("Unsupported payment processor provider: " + provider);
    }

    public boolean isHyperswitchConfigured() {
        return hyperswitchAdapter.isConfigured();
    }
}
