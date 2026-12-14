package com.simpleeconomy.ui;

public final class ItemDecodeException extends Exception {
    private static final long serialVersionUID = 1L;

    public ItemDecodeException(String message) {
        super(message);
    }

    public ItemDecodeException(String message, Throwable cause) {
        super(message, cause);
    }
}
