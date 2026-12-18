package com.example.billing.application;

import com.example.billing.domain.Money;
import java.math.BigDecimal;

/**
 * Parses a positive money amount of at most twelve integer and two fraction digits; the size is checked before the
 * value is scaled, so huge exponents are rejected cheaply.
 */
public final class AmountValidator {

    private static final int MAX_LENGTH = 64;
    private static final int MAX_INTEGER_DIGITS = 12;
    private static final int MAX_FRACTION_DIGITS = 2;

    private AmountValidator() {
    }

    public static Money requirePositiveAmount(String raw, String field) {
        BigDecimal value = requireMoneySize(parse(InputValidator.requireBounded(raw, MAX_LENGTH, field), field), field);
        Money amount = Money.ofDecimal(value);
        if (!amount.isPositive()) {
            throw BillingException.invalid(field);
        }
        return amount;
    }

    private static BigDecimal requireMoneySize(BigDecimal value, String field) {
        int integerDigits = value.precision() - value.scale();
        if (integerDigits > MAX_INTEGER_DIGITS || value.stripTrailingZeros().scale() > MAX_FRACTION_DIGITS) {
            throw BillingException.invalid(field);
        }
        return value;
    }

    private static BigDecimal parse(String trimmed, String field) {
        try {
            return new BigDecimal(trimmed);
        } catch (NumberFormatException ex) {
            throw BillingException.invalid(field, ex);
        }
    }
}
