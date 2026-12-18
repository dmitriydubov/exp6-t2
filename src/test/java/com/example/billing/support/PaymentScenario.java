package com.example.billing.support;

import java.util.UUID;

/**
 * Data of the card through the HTTP API: plan PAY_M (MONTHLY, 60.25 per seat), an organization and its subscription
 * for two seats from 2027-03-01 with the OPEN initial invoice S of 120.50.
 */
public final class PaymentScenario {

    private PaymentScenario() {
    }

    public static InvoiceRef openInvoice(ApiClient api) {
        api.post("/api/plans", "{\"code\":\"PAY_M\",\"name\":\"Pay monthly\",\"tier\":\"GROWTH\",\"cycle\":\"MONTHLY\","
                + "\"basePrice\":\"60.25\",\"includedUnits\":100,\"overageUnitPrice\":\"0.10\"}");
        ApiClient.Reply account = api.post("/api/accounts",
                "{\"externalRef\":\"org-" + UUID.randomUUID() + "\",\"name\":\"Org A\"}");
        ApiClient.Reply subscription = api.post("/api/subscriptions", "{\"accountId\":\"" + account.text("id")
                + "\",\"planCode\":\"PAY_M\",\"seats\":2,\"startDate\":\"2027-03-01\"}");
        return new InvoiceRef(subscription.json().get("initialInvoice").get("id").asString(), account.text("id"),
                subscription.json().get("subscription").get("id").asString());
    }

    public record InvoiceRef(String id, String accountId, String subscriptionId) {

        public String paymentsPath() {
            return "/api/invoices/" + id + "/payments";
        }
    }
}
