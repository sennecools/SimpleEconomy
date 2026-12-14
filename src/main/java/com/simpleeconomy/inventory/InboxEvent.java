package com.simpleeconomy.inventory;

import java.util.UUID;

public sealed interface InboxEvent {
    record ItemsAdded(UUID account, int lines) implements InboxEvent {}
}
