package com.simpleeconomy.request;

import java.util.Optional;

public interface RequestHandler {

    /** Starts what was agreed, on exactly request.terms(). Runs once, after the request is gone; both players are online. */
    void onAccept(ChatRequest request);

    /** A reason to keep the request open instead, shown to whoever accepts. */
    default Optional<String> refusal(ChatRequest request) {
        return Optional.empty();
    }

    default void onEnd(ChatRequest request, EndReason reason) {
    }
}
