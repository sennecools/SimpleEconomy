package com.simpleeconomy.rewards;

import com.simpleeconomy.storage.StorageException;
import com.simpleeconomy.storage.StorageRejectedException;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;

final class StorageFailures {

    enum Kind { BUSY, UNAVAILABLE, FAILED }

    private StorageFailures() {
    }

    static <T> CompletableFuture<T> recover(CompletableFuture<T> future, Function<Kind, T> onFailure) {
        return future.handle((value, error) -> error == null ? value : onFailure.apply(classify(error)));
    }

    static Kind classify(Throwable error) {
        Throwable cause = unwrap(error);
        if (cause instanceof StorageRejectedException rejected) {
            return rejected.reason() == StorageRejectedException.Reason.BUSY ? Kind.BUSY : Kind.UNAVAILABLE;
        }
        if (cause instanceof StorageException) {
            return Kind.FAILED;
        }
        throw cause instanceof CompletionException completion ? completion : new CompletionException(cause);
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while ((current instanceof CompletionException || current instanceof ExecutionException) && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }
}
