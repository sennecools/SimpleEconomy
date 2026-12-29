package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.market.ListingGroup;
import com.simpleeconomy.market.ListingRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

import java.util.List;

/** The one-offs behind one market icon; each keeps its slot, so a click never lands on another listing. */
final class MarketVariantsScreen extends ShopView {
    private static final int PAGE_SIZE = 36;

    private final List<ListingRecord> variants;
    private final Runnable back;
    private int page;

    MarketVariantsScreen(ServerPlayer player, ListingGroup group, Runnable back) {
        super(player);
        this.variants = group.listings();
        this.back = back;
    }

    @Override
    public Component title() {
        return ShopUi.text("Choose a variant");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    void render(EconomyRuntime runtime) {
        List<ListingRecord> visible = pageOf(variants, page, PAGE_SIZE);
        for (int i = 0; i < visible.size(); i++) {
            int slot = i;
            ListingRecord drawn = visible.get(i);
            ShopUi.unchanged(runtime, drawn).ifPresentOrElse(
                    listing -> button(slot, ShopUi.marketIcon(runtime, player, new ListingGroup(List.of(listing))),
                            click -> open(drawn)),
                    () -> set(slot, ShopUi.button(Items.BARRIER, ShopUi.noLongerAvailable())));
        }
        pager(45, 53, page, pageCount(variants.size(), PAGE_SIZE), target -> page = target);
        backButton(46, back);
        set(49, ShopUi.button(Items.SUNFLOWER, ShopUi.text("Balance: "
                + ShopUi.money(runtime, runtime.economy().getBalance(player.getUUID())), ChatFormatting.GOLD)));
    }

    private void open(ListingRecord drawn) {
        EconomyRuntime.current().ifPresent(runtime -> {
            if (ShopUi.unchanged(runtime, drawn).isEmpty()) {
                Feedback.error(player, ShopUi.noLongerAvailable());
                refresh();
                return;
            }
            ShopUi.listingScreen(runtime, player, drawn, this::show).show();
        });
    }
}
