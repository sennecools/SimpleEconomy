package com.simpleeconomy.trade;

import com.simpleeconomy.core.Money;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.inventory.TakeRequest;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Predicate;

/** What one player gives. A line only points at an inventory slot; the item stays there until the exchange. */
public record TradeOffer(long coins, List<TradeOffer.Line> lines) {

    public static final int MAX_PLACES = 9;
    public static final int INVENTORY_SLOTS = 36;
    public static final TradeOffer EMPTY = new TradeOffer(0, List.of());

    /** The place is the position in the offer grid and does not move while the line exists. */
    public record Line(int place, int slot, ItemKey item, int count) {
        public Line {
            Objects.checkIndex(place, MAX_PLACES);
            Objects.checkIndex(slot, INVENTORY_SLOTS);
            Objects.requireNonNull(item, "item");
            if (count <= 0) {
                throw new IllegalArgumentException("count must be positive: " + count);
            }
        }
    }

    public TradeOffer {
        Money.requireNonNegative(coins);
        lines = lines.stream().sorted(Comparator.comparingInt(Line::place)).toList();
        if (lines.stream().map(Line::place).distinct().count() != lines.size()
                || lines.stream().map(Line::slot).distinct().count() != lines.size()) {
            throw new IllegalArgumentException("a place or slot is used twice: " + lines.size() + " lines");
        }
    }

    public boolean isEmpty() {
        return coins == 0 && lines.isEmpty();
    }

    public Optional<Line> at(int place) {
        return find(line -> line.place() == place);
    }

    public Optional<Line> inSlot(int slot) {
        return find(line -> line.slot() == slot);
    }

    public List<TakeRequest> takes() {
        return lines.stream().map(line -> new TakeRequest(line.item(), line.count(), OptionalInt.of(line.slot()))).toList();
    }

    TradeOffer withCoins(long amount) {
        return new TradeOffer(amount, lines);
    }

    /** Replaces the line at the same place. */
    TradeOffer with(Line line) {
        List<Line> next = new ArrayList<>(without(line.place()).lines);
        next.add(line);
        return new TradeOffer(coins, next);
    }

    TradeOffer without(int place) {
        return new TradeOffer(coins, lines.stream().filter(line -> line.place() != place).toList());
    }

    private Optional<Line> find(Predicate<Line> matching) {
        return lines.stream().filter(matching).findFirst();
    }
}
