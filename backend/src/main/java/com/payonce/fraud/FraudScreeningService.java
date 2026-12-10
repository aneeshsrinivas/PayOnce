package com.payonce.fraud;

import org.springframework.stereotype.Service;

/**
 * Pre-payment fraud screening interface.
 * Stage 2 uses deterministic development rules; Stage 4 adds evaluated ML scoring.
 */
public interface FraudScreeningService {
    enum Decision { ALLOW, HOLD }
    record ScreeningResult(Decision decision, String reason) {}

    ScreeningResult screen(String stallId, long amountPaise, String payerHash);
}

@Service
class RulesFraudScreeningService implements FraudScreeningService {
    @Override
    public ScreeningResult screen(String stallId, long amountPaise, String payerHash) {
        if (payerHash != null && payerHash.startsWith("suspect_")) {
            return new ScreeningResult(Decision.HOLD, "DEV_RULE_SUSPECT_PAYER_HASH");
        }
        return new ScreeningResult(Decision.ALLOW, "DEV_RULE_ALLOW");
    }
}
