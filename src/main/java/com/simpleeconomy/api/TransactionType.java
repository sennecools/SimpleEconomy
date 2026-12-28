package com.simpleeconomy.api;

/** Persisted by name in ledger_tx.type: append new constants only, never rename or remove. */
public enum TransactionType {
    DEPOSIT,
    WITHDRAW,
    TRANSFER,
    STARTING_GRANT,
    ADMIN_ADD,
    ADMIN_REMOVE,
    ADMIN_SET,
    DAILY_REWARD,
    INTEREST,
    COINFLIP_ESCROW,
    COINFLIP_PAYOUT,
    COINFLIP_REFUND,
    MARKET_PURCHASE,
    MARKET_BUYBACK,
    BUY_ORDER_ESCROW,
    BUY_ORDER_FILL,
    BUY_ORDER_REFUND,
    SHOP_SLOT_PURCHASE,
    SHOP_FEATURE_PURCHASE,
    LEGACY_IMPORT,
    TRADE,
    GAME_ESCROW,
    GAME_PAYOUT,
    GAME_REFUND
}
