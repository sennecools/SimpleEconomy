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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.function.Function;
import java.util.function.Supplier;

abstract class ShopDraftScreen extends ShopView {
    private static final long[] PRESETS = {1, 16, 64};

    final Runnable back;
    ItemKey item;
    String displayName = "";
    MarketCategory category = MarketCategory.MISC;
    long quantity = 1;
    // Price of one purchase; a buy order always has one item per purchase.
    long unitPrice;
    long bundleSize = 1;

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

    final ListingText terms(EconomyRuntime runtime, OptionalLong stock) {
        return ShopUi.draftText(runtime, unitPrice, bundleSize, stock);
    }

    final void itemSlot(int slot, long amount) {
        itemSlot(slot, lore -> ShopUi.item(player, item, displayName, amount, lore));
    }

    final void itemSlot(int slot, ListingText terms) {
        itemSlot(slot, lore -> ShopUi.bundleIcon(player, item, displayName, terms, lore));
    }

    private void itemSlot(int slot, Function<List<Component>, ItemStack> chosen) {
        if (item == null) {
            set(slot, ShopUi.button(Items.LIGHT_GRAY_STAINED_GLASS_PANE,
                    ShopUi.text("Choose an item", ChatFormatting.YELLOW),
                    ShopUi.text("Click one in your inventory", ChatFormatting.GRAY)));
        } else {
            set(slot, chosen.apply(List.of(
                    ShopUi.text("Click another inventory item to change", ChatFormatting.GRAY))));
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
        priceButton(slot, runtime, "Price per item: " + (unitPrice > 0 ? ShopUi.money(runtime, unitPrice) : "not set"),
                "Unit price", ShopUi.text("Click to type a price", ChatFormatting.GRAY));
    }

    final void priceButton(int slot, EconomyRuntime runtime, ListingText terms) {
        priceButton(slot, runtime, terms.priceLabel(), terms.pricePrompt(),
                ShopUi.text("What a buyer pays each time", ChatFormatting.GRAY),
                ShopUi.text("Click to type a price", ChatFormatting.GRAY));
    }

    private void priceButton(int slot, EconomyRuntime runtime, String label, String prompt, Component... lore) {
        button(slot, ShopUi.button(Items.SUNFLOWER, ShopUi.text(label, ChatFormatting.GOLD), lore),
                click -> promptMoney(runtime, prompt, unitPrice, runtime.config().current().market().maxUnitPrice(),
                        value -> {
                            unitPrice = value;
                            show();
                        }));
    }

    final void bundleButton(int slot, EconomyRuntime runtime, ListingText terms) {
        button(slot, ShopUi.button(Items.NAME_TAG, ShopUi.text(terms.bundleLabel(), ChatFormatting.AQUA),
                        ShopUi.text("What a buyer gets each time", ChatFormatting.GRAY),
                        ShopUi.text("Click to type a number", ChatFormatting.GRAY)),
                click -> promptNumber(terms.bundlePrompt(), bundleSize,
                        runtime.config().current().market().maxListingStock(), value -> {
                            bundleSize = value;
                            show();
                        }));
    }

    final List<String> missingChoices() {
        List<String> missing = new ArrayList<>();
        if (item == null) {
            missing.add("Choose an item in your inventory");
        }
        if (unitPrice <= 0) {
            missing.add("Set a price per purchase");
        }
        return missing;
    }

    final void submitButton(int slot, String label, List<String> problems, Supplier<List<Component>> summary, Runnable action) {
        if (!blocked(slot, label, problems)) {
            transactionButton(slot, label.toLowerCase(Locale.ROOT), summary.get(), action);
        }
    }

    final void saveButton(int slot, String label, List<String> problems, Supplier<List<Component>> summary, Runnable action) {
        if (!blocked(slot, label, problems)) {
            button(slot, ShopUi.button(Items.LIME_CONCRETE, ShopUi.text(label, ChatFormatting.GREEN),
                    summary.get().toArray(Component[]::new)), click -> action.run());
        }
    }

    private boolean blocked(int slot, String label, List<String> problems) {
        if (pending()) {
            set(slot, ShopUi.button(Items.CLOCK, ShopUi.text("Processing...", ChatFormatting.YELLOW)));
        } else if (!problems.isEmpty()) {
            set(slot, ShopUi.button(Items.GRAY_CONCRETE, ShopUi.text(label, ChatFormatting.GRAY),
                    problems.stream().map(line -> ShopUi.text(line, ChatFormatting.RED)).toArray(Component[]::new)));
        } else {
            return false;
        }
        return true;
    }

    static ItemStack unavailable(String label, String reason) {
        return ShopUi.button(Items.GRAY_DYE, ShopUi.text(label, ChatFormatting.GRAY),
                ShopUi.text("Unavailable: " + reason, ChatFormatting.RED));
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
                    click -> promptNumber("Quantity", Math.min(quantity, max), max, value -> {
                        quantity = value;
                        show();
                    }));
        }
    }

    final void quantityButton(int slot, long value, String label, long max) {
        if (value < 1 || value > max) {
            set(slot, unavailable(label, "at most " + ListingText.itemCount(Math.max(0, max))));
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
