package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.command.Permissions;
import com.simpleeconomy.trade.TradeOffer;
import com.simpleeconomy.trade.TradeSession;
import com.simpleeconomy.trade.TradeTerms;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The frozen terms and the last confirm. ServerMenu never reuses this container for other terms. */
final class TradeConfirmScreen extends ShopView {
    private final TradeSessions.Link link;

    TradeConfirmScreen(ServerPlayer player, TradeSessions.Link link) {
        super(player);
        this.link = link;
    }

    @Override
    Permissions.Node permission() {
        return Permissions.TRADE;
    }

    @Override
    public Component title() {
        return ShopUi.text("Confirm trade");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    void render(EconomyRuntime runtime) {
        TradeSession session = link.session();
        session.terms().ifPresent(terms -> {
            heads(runtime, session, terms);
            coins(runtime, terms);
            side(session, terms, true);
            side(session, terms, false);
            buttons(runtime, session, terms);
        });
    }

    @Override
    public void closed(ServerPlayer viewer) {
        link.closed();
    }

    private void heads(EconomyRuntime runtime, TradeSession session, TradeTerms terms) {
        UUID you = link.viewer();
        boolean yours = session.hasConfirmed(you);
        boolean theirs = session.hasConfirmed(link.other());
        List<Component> balance = new ArrayList<>();
        // Once the exchange runs the live balance may already be the new one.
        if (session.state() == TradeSession.State.CONFIRMING) {
            long before = link.balance();
            long after = before - terms.gives(you).coins() + terms.coinsReceived(you);
            balance.add(ShopUi.text(ShopUi.money(runtime, before) + " -> " + ShopUi.money(runtime, after),
                    ChatFormatting.GOLD));
        }
        set(0, Icons.head(you, player.getScoreboardName(), ShopUi.text(yours ? "You: confirmed" : "You: your turn",
                yours ? ChatFormatting.GREEN : ChatFormatting.AQUA), balance));
        set(8, Icons.head(link.other(), link.otherName(),
                ShopUi.text(link.otherName() + (theirs ? ": confirmed" : ": not confirmed"),
                        theirs ? ChatFormatting.GREEN : ChatFormatting.GRAY),
                theirs && !yours ? List.of(ShopUi.text("Waiting for you", ChatFormatting.GRAY)) : List.of()));
    }

    private void coins(EconomyRuntime runtime, TradeTerms terms) {
        UUID you = link.viewer();
        set(1, ShopUi.button(Items.SUNFLOWER, ShopUi.text("You give "
                + ShopUi.money(runtime, terms.gives(you).coins()), ChatFormatting.GOLD)));
        set(7, Icons.button(Items.SUNFLOWER, ShopUi.text("You get "
                + ShopUi.money(runtime, terms.coinsReceived(you)), ChatFormatting.GOLD), tax(runtime, terms)));
    }

    private void side(TradeSession session, TradeTerms terms, boolean yours) {
        UUID owner = yours ? link.viewer() : link.other();
        TradeOffer offer = terms.gives(owner);
        for (int place = 0; place < link.itemPlaces(); place++) {
            set(TradeScreen.placeSlot(yours, place), offer.at(place)
                    .map(line -> TradeScreen.withFacts(link.items(owner).icon(line), List.of()))
                    .orElse(ItemStack.EMPTY));
        }
        boolean confirmed = session.hasConfirmed(owner);
        for (int row = 0; row < TradeScreen.GRID_ROWS; row++) {
            set(TradeScreen.paneSlot(yours, row), confirmed
                    ? TradeScreen.pane(Items.LIME_STAINED_GLASS_PANE, "Confirmed", ChatFormatting.GREEN)
                    : TradeScreen.pane(Items.GRAY_STAINED_GLASS_PANE, "Not confirmed", ChatFormatting.GRAY));
        }
    }

    private void buttons(EconomyRuntime runtime, TradeSession session, TradeTerms terms) {
        boolean confirming = session.state() == TradeSession.State.CONFIRMING;
        if (confirming) {
            button(45, ShopUi.button(Items.ARROW, ShopUi.text("Back to the offers", ChatFormatting.YELLOW)),
                    TradeScreen.onLeft(link::back));
        }
        if (!confirming) {
            set(49, clock("Trading..."));
        } else if (session.hasConfirmed(link.viewer())) {
            set(49, clock("Waiting for " + link.otherName()));
        } else if (session.confirmIn(link.viewer()) > 0) {
            set(49, clock("Read it first"));
        } else {
            transactionButton(49, "trade", details(runtime, terms), link::confirm);
        }
        if (!confirming) {
            // Keeps its name, because Better-UI recognises the menu by it.
            set(50, ShopUi.button(Items.GRAY_CONCRETE, ShopUi.text("Cancel trade", ChatFormatting.GRAY),
                    ShopUi.text("The trade is being finished", ChatFormatting.GRAY)));
        } else {
            button(50, ShopUi.button(Items.RED_CONCRETE, ShopUi.text("Cancel trade", ChatFormatting.RED),
                    ShopUi.text("You both keep everything")), TradeScreen.onLeft(link::cancel));
        }
    }

    private List<Component> details(EconomyRuntime runtime, TradeTerms terms) {
        UUID you = link.viewer();
        TradeOffer gives = terms.gives(you);
        TradeOffer gets = terms.gets(you);
        long received = terms.coinsReceived(you);
        List<Component> lines = new ArrayList<>();
        lines.add(ShopUi.text("You give:", ChatFormatting.AQUA));
        contents(runtime, lines, gives, you, gives.coins());
        if (gets.lines().isEmpty() && received == 0) {
            lines.add(ShopUi.text("You get nothing back", ChatFormatting.RED));
            return lines;
        }
        lines.add(ShopUi.text("You get:", ChatFormatting.GREEN));
        contents(runtime, lines, gets, link.other(), received);
        lines.addAll(tax(runtime, terms));
        lines.add(ShopUi.text("No room? See /inbox", ChatFormatting.GRAY));
        return lines;
    }

    private void contents(EconomyRuntime runtime, List<Component> lines, TradeOffer offer, UUID owner, long coins) {
        for (TradeOffer.Line line : offer.lines()) {
            lines.add(ShopUi.text(line.count() + " " + link.items(owner).name(line.item()), ChatFormatting.WHITE));
        }
        if (coins > 0) {
            lines.add(ShopUi.text(ShopUi.money(runtime, coins), ChatFormatting.GOLD));
        }
        if (offer.lines().isEmpty() && coins == 0) {
            lines.add(ShopUi.text("Nothing", ChatFormatting.GRAY));
        }
    }

    private List<Component> tax(EconomyRuntime runtime, TradeTerms terms) {
        long tax = terms.taxOnReceived(link.viewer());
        return tax > 0
                ? List.of(ShopUi.text("Tax: " + ShopUi.money(runtime, tax), ChatFormatting.GRAY))
                : List.of();
    }

    private static ItemStack clock(String text) {
        return ShopUi.button(Items.CLOCK, ShopUi.text(text, ChatFormatting.YELLOW));
    }
}
