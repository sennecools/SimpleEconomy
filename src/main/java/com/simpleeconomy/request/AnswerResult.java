package com.simpleeconomy.request;

import java.util.Objects;
import java.util.Optional;

public record AnswerResult(AnswerStatus status, Optional<ChatRequest> request, String message) {

    public AnswerResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(message, "message");
    }
}
