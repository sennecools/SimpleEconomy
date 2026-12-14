package com.simpleeconomy.economy;

import com.simpleeconomy.api.AccountSnapshot;
import com.simpleeconomy.api.TransactionResult;

import java.util.Objects;
import java.util.Optional;

public record AccountResult(TransactionResult.Status status, Optional<AccountSnapshot> account) {

    public AccountResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(account, "account");
        if ((status == TransactionResult.Status.SUCCESS) != account.isPresent()) {
            throw new IllegalArgumentException("account must be present exactly when status is SUCCESS");
        }
    }

    static AccountResult failed(TransactionResult.Status status) {
        return new AccountResult(status, Optional.empty());
    }
}
