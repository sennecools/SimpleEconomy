package com.simpleeconomy.inventory;

import java.util.List;

/** Keeps every item text below the 65,535 bytes that an NBT string in a handoff marker can hold. */
public final class ItemDataLimits {
    public static final int MAX_ITEM_BYTES = 60_000;
    public static final int MAX_SIDE_BYTES = 256 * 1024;

    private ItemDataLimits() {}

    public static boolean accepts(List<ItemKey> side) {
        long total = 0;
        for (ItemKey item : side) {
            long bytes = modifiedUtf8Bytes(item.snbt());
            total += bytes;
            if (bytes > MAX_ITEM_BYTES || total > MAX_SIDE_BYTES) {
                return false;
            }
        }
        return true;
    }

    static long modifiedUtf8Bytes(String text) {
        long bytes = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            bytes += c >= 0x0001 && c <= 0x007F ? 1 : c <= 0x07FF ? 2 : 3;
        }
        return bytes;
    }
}
