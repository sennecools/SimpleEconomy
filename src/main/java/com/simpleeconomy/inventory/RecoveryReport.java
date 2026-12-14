package com.simpleeconomy.inventory;

public record RecoveryReport(int committed, int aborted, int returnedToInbox, int markersCleared) {
}
