package com.example.billing.adapter.web;

import com.example.billing.adapter.web.PaymentApiViews.PaymentRequest;
import com.example.billing.adapter.web.PaymentApiViews.PaymentView;
import com.example.billing.application.CreatePaymentCommand;
import com.example.billing.application.PaymentQueryService;
import com.example.billing.application.PaymentService;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for paying invoices through the payment gateway and reading payments.
 */
@RestController
@RequestMapping("/api")
public class PaymentController {

    private final PaymentService payments;
    private final PaymentQueryService queries;

    public PaymentController(PaymentService payments, PaymentQueryService queries) {
        this.payments = payments;
        this.queries = queries;
    }

    @PostMapping("/invoices/{invoiceId}/payments")
    public ResponseEntity<PaymentView> pay(
            @PathVariable("invoiceId") String invoiceId,
            @RequestBody PaymentRequest request
    ) {
        return PaymentViewMapper.toResponse(payments.pay(new CreatePaymentCommand(invoiceId, request.idempotencyKey())));
    }

    @GetMapping("/invoices/{invoiceId}/payments")
    public List<PaymentView> listByInvoice(@PathVariable("invoiceId") String invoiceId) {
        return PaymentViewMapper.toPaymentViews(queries.listByInvoice(invoiceId));
    }

    @GetMapping("/payments/{paymentId}")
    public PaymentView get(@PathVariable("paymentId") String paymentId) {
        return PaymentViewMapper.toPaymentView(queries.getById(paymentId), false);
    }
}
