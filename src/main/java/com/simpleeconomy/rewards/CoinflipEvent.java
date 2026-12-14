package com.simpleeconomy.rewards;

public sealed interface CoinflipEvent {
    record Settled(CoinflipChallenge challenge) implements CoinflipEvent {}

    record Refunded(CoinflipChallenge challenge) implements CoinflipEvent {}
}
