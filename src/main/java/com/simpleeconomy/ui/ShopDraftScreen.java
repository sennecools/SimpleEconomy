package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.market.MarketCategory;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;

abstract class ShopDraftScreen extends ShopView {
    private static final long[] PRESETS = {1, 16, 64};

    final Runnable back;
    ItemKey item;
    String displayName = "";
    MarketCategory category = MarketCategory.MISC;
    long quantity = 1;
    long unitPrice;

    ShopDraftScreen(ServerPlayer player, Runnable back) {
        super(player);
        this.back = back;
    }

    @Override
    public final void clickPlayerInventory(MenuClick click) {
        if (!ready()) {
            return;
        }
        Slot slot = player.containerMenu.getSlot(click.slot());
        ItemStack stack = slot.getItem();
        if (stack.isEmpty()) {
            return;
        }
        item = InventoryItemCodec.encode(stack, player.registryAccess());
        displayName = ShopUi.itemName(stack);
        category = MarketCategories.classify(stack);
        itemSelected(stack);
        Feedback.click(player);
        refresh();
    }

    void itemSelected(ItemStack stack) {
    }

    final void itemSlot(int slot, long amount) {
        if (item == null) {
            set(slot, ShopUi.button(Items.LIGHT_GRAY_STAINED_GLASS_PANE,
                    ShopUi.text("Choose an item", ChatFormatting.YELLOW),
                    ShopUi.text("Click one in your inventory", ChatFormatting.GRAY)));
        } else {
            set(slot, ShopUi.item(player, item, displayName, amount,
                    List.of(ShopUi.text("Click another inventory item to change", ChatFormatting.GRAY))));
        }
    }

    final void categoryButton(int slot) {
        button(slot, ShopUi.button(ShopUi.categoryIcon(category),
                        ShopUi.text("Category: " + ShopUi.pretty(category), ChatFormatting.AQUA),
                        ShopUi.text("Click to change", ChatFormatting.GRAY)),
                click -> new MarketCategoryScreen(player, chosen -> {
                    category = chosen.orElse(category);
                    show();
                }, this::show).show());
    }

    final void priceButton(int slot, EconomyRuntime runtime) {
        Component name = ShopUi.text(unitPrice > 0 ? "Unit price: " + ShopUi.money(runtime, unitPrice) : "Set unit price",
                ChatFormatting.GOLD);
        button(slot, ShopUi.button(Items.SUNFLOWER, name, ShopUi.text("Click to type a price", ChatFormatting.GRAY)),
                click -> promptMoney(runtime, "Unit price", unitPrice, runtime.config().current().market().maxUnitPrice(),
                        value -> {
                            unitPrice = value;
                            show();
                        }));
    }

    final void quantityButtons(int firstSlot, long max, boolean offerAll) {
        for (int i = 0; i < PRESETS.length; i++) {
            quantityButton(firstSlot + i, PRESETS[i], "Quantity " + PRESETS[i], max);
        }
        if (offerAll) {
            quantityButton(firstSlot + 3, max, "All (" + max + ")", max);
        }
        if (max > 0) {
            button(firstSlot + 4, ShopUi.button(Items.NAME_TAG,
                            ShopUi.text("Quantity: " + quantity, ChatFormatting.WHITE),
                            ShopUi.text("Click to type an amount", ChatFormatting.GRAY)),
                    click -> promptNumber("Quantity", max, value -> {
                        quantity = value;
                        show();
                    }));
        }
    }

    private void quantityButton(int slot, long value, String label, long max) {
        if (value < 1 || value > max) {
            set(slot, ShopUi.button(Items.GRAY_DYE, ShopUi.text(label + " unavailable", ChatFormatting.GRAY)));
            return;
        }
        button(slot, ShopUi.button(quantity == value ? Items.LIME_DYE : Items.PAPER,
                        ShopUi.text(label, quantity == value ? ChatFormatting.GREEN : ChatFormatting.WHITE)),
                click -> {
                    quantity = value;
                    refresh();
                });
    }
}
