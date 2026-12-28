package com.simpleeconomy.request;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/** request: the new one, or the open one that is in the way. answer: only with MATCHED. */
public record SendResult(SendStatus status, Optional<ChatRequest> request, Duration retryAfter,
                         Optional<AnswerResult> answer) {

    public SendResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(retryAfter, "retryAfter");
        Objects.requireNonNull(answer, "answer");
        if (answer.isPresent() != (status == SendStatus.MATCHED)) {
            throw new IllegalArgumentException("MATCHED, and only MATCHED, carries an answer: " + status);
        }
    }
}
