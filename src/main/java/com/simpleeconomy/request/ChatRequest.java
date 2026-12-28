package com.simpleeconomy.request;

import java.util.Objects;
import java.util.UUID;

/** Never changes. The phrase is what the target reads; terms are data that only the type understands. */
public record ChatRequest(UUID id, String type, UUID sender, UUID target, String terms, String phrase,
                          long expiresAtMillis) {

    public ChatRequest {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(sender, "sender");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(terms, "terms");
        Objects.requireNonNull(phrase, "phrase");
    }
}
