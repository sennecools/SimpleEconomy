package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.market.MarketCategory;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

import java.util.Optional;
import java.util.function.Consumer;

final class MarketCategoryScreen extends ShopView {
    private final Consumer<Optional<MarketCategory>> choose;
    private final Runnable back;

    MarketCategoryScreen(ServerPlayer player, Consumer<Optional<MarketCategory>> choose, Runnable back) {
        super(player);
        this.choose = choose;
        this.back = back;
    }

    @Override
    public Component title() {
        return ShopUi.text("Categories");
    }

    @Override
    public int rows() {
        return 3;
    }

    @Override
    void render(EconomyRuntime runtime) {
        button(0, ShopUi.button(Items.NETHER_STAR, ShopUi.text("All categories", ChatFormatting.WHITE)),
                click -> choose.accept(Optional.empty()));
        int slot = 1;
        for (MarketCategory category : MarketCategory.values()) {
            button(slot++, ShopUi.button(ShopUi.categoryIcon(category),
                            ShopUi.text(ShopUi.pretty(category), ChatFormatting.AQUA)),
                    click -> choose.accept(Optional.of(category)));
        }
        backButton(22, back);
    }
}
