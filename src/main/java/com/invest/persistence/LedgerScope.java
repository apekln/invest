package com.invest.persistence;

import java.util.Currency;
import java.util.Objects;

/** 仅接受已认证、已授权的服务端上下文；不能直接信任客户端提供的 ownerId。 */
public record LedgerScope(String ownerId, String accountId, String securityId, Currency currency) {
    public LedgerScope {
        validate(ownerId, "ownerId");
        validate(accountId, "accountId");
        validate(securityId, "securityId");
        Objects.requireNonNull(currency, "currency");
    }

    private static void validate(String value, String name) {
        if (value == null || value.isBlank() || value.length() > 64) {
            throw new IllegalArgumentException(name + " is invalid");
        }
    }
}
