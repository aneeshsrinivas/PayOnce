package com.payonce.reconciliation;

import com.payonce.processor.PaymentProcessor.ProcessorResponse;
import com.payonce.processor.PaymentProcessor.NormalizedStatus;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class FinancialReconciliationWorkerTest {
    private final UUID id = UUID.randomUUID();
    private final UUID payment = UUID.randomUUID();
    private FinancialReconciliationWorker.Candidate candidate(String status) {
        return new FinancialReconciliationWorker.Candidate(id, UUID.randomUUID(), payment, status, "op", "ref", 10000, "INR");
    }
    private ProcessorResponse response(NormalizedStatus status, String op, long amount) {
        return new ProcessorResponse(status, "MOCK", op, "ref", amount, "INR", "ok", id.toString(), payment.toString());
    }
    @Test void consistentRefund() {
        assertEquals("CONSISTENT", FinancialReconciliationWorker.classify(candidate("SUCCEEDED"), response(NormalizedStatus.SUCCEEDED, "op", 10000), true));
    }
    @Test void unresolvedRefund() {
        assertEquals("PROCESSOR_SUCCESS_LOCAL_UNRESOLVED", FinancialReconciliationWorker.classify(candidate("SUBMITTING"), response(NormalizedStatus.SUCCEEDED, "op", 10000), true));
    }
    @Test void mismatchedOperation() {
        assertEquals("OPERATION_ID_MISMATCH", FinancialReconciliationWorker.classify(candidate("SUCCEEDED"), response(NormalizedStatus.SUCCEEDED, "legacy", 10000), true));
    }
    @Test void mismatchedAmount() {
        assertEquals("EVIDENCE_MISMATCH", FinancialReconciliationWorker.classify(candidate("SUCCEEDED"), response(NormalizedStatus.SUCCEEDED, "op", 9999), true));
    }
    @Test void missingIsNotFailure() {
        assertEquals("PROCESSOR_NOT_FOUND_REVIEW", FinancialReconciliationWorker.classify(candidate("SUCCEEDED"), new ProcessorResponse(NormalizedStatus.UNKNOWN, "MOCK", null, null, 0, null, "HTTP_404"), true));
    }
    @Test void transportIsNotAbsence() {
        assertEquals("PROCESSOR_UNAVAILABLE", FinancialReconciliationWorker.classify(candidate("SUCCEEDED"), new ProcessorResponse(NormalizedStatus.UNKNOWN, "MOCK", null, null, 0, null, "timeout"), true));
    }
}
