package com.simpleeconomy.command;

import com.google.gson.JsonObject;
import com.simpleeconomy.SimpleEconomy;
import com.simpleeconomy.inventory.ItemKey;
import com.simpleeconomy.market.MarketService.SaleNotice;
import com.simpleeconomy.ui.Feedback;
import com.simpleeconomy.ui.InventoryItemCodec;
import com.simpleeconomy.ui.ItemDecodeException;
import net.minecraft.ChatFormatting;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.Optional;
import java.util.function.LongFunction;

/** The coloured chat lines and the notice texts; icon markers are insertions, which vanilla would type on a Shift-click. */
final class NoticeLines {

    static final String ICON = "betterui:icon:";
    static final String ICON_INSTEAD = "betterui:icon-instead:";
    static final String COIN = "coin";
    // A notice has a size limit and the icon does not need what a large stack carries.
    private static final int MAX_ICON_SNBT = 2000;
    private static final int GREEN = 0x5FE07A;
    private static final int ITEM = 0x7FE0D0;
    private static final int GOLD = 0xFFB938;
    private static final String EMERALD = "{count:1,id:\"minecraft:emerald\"}";

    private NoticeLines() {
    }

    /** The stack as the current version writes it, which is what the client reads it back from. */
    static String icon(ItemKey key, HolderLookup.Provider registries) {
        try {
            String snbt = InventoryItemCodec.encode(InventoryItemCodec.decode(key, registries, 1), registries).snbt();
            if (snbt.length() <= MAX_ICON_SNBT) {
                return snbt;
            }
        } catch (ItemDecodeException | RuntimeException broken) {
            SimpleEconomy.LOGGER.warn("Could not read {} for its icon", key.itemId(), broken);
        }
        return plainIcon(key);
    }

    static String plainIcon(ItemKey key) {
        return "{count:1,id:\"" + key.itemId() + "\"}";
    }

    static JsonObject card(String text) {
        JsonObject card = new JsonObject();
        card.addProperty("text", text);
        return card;
    }

    static Component sale(SaleNotice sale, LongFunction<String> money, Optional<String> icon) {
        MutableComponent details = Component.literal(sale.items() + "x " + sale.displayName())
                .withStyle(style -> style.withColor(ITEM))
                .append(Component.literal("\nBought by " + sale.buyerName().orElse("someone")
                        + (sale.sales() > 1 ? " in " + sale.sales() + " purchases" : ""))
                        .withStyle(ChatFormatting.WHITE))
                .append(Component.literal("\nYou got " + money.apply(sale.income()))
                        .withStyle(style -> style.withColor(GOLD)));
        return line(prefix(icon.isPresent())
                .append(green("Sold "))
                .append(items(sale.items(), sale.displayName(), icon))
                .append(green(" for "))
                .append(Component.literal(money.apply(sale.income()))
                        .withStyle(style -> style.withColor(GOLD)
                                .withInsertion(icon.isPresent() ? ICON + COIN : null))), details, null, icon.isPresent());
    }

    static Component orderFilled(long quantity, String name, Optional<String> icon) {
        return line(prefix(icon.isPresent()).append(green("Buy order filled: ")).append(items(quantity, name, icon)),
                Component.literal("Collect it in /inbox\nClick to open your inbox"), "/inbox", icon.isPresent());
    }

    static Component inbox() {
        return line(prefix(false).append(green("New items in your /inbox")),
                Component.literal("Click to open your inbox"), "/inbox", false);
    }

    private static MutableComponent prefix(boolean icon) {
        return Component.empty().append(Component.literal("+ ")
                .withStyle(style -> style.withColor(GREEN).withBold(true)
                        .withInsertion(icon ? ICON_INSTEAD + EMERALD : null)));
    }

    private static Component items(long quantity, String name, Optional<String> icon) {
        return Component.empty()
                .append(Component.literal(quantity + "x ").withStyle(ChatFormatting.WHITE))
                .append(Component.literal(name).withStyle(style -> style.withColor(ITEM)
                        .withInsertion(icon.map(ICON::concat).orElse(null))));
    }

    private static Component green(String text) {
        return Component.literal(text).withStyle(style -> style.withColor(GREEN));
    }

    private static Component line(MutableComponent line, Component details, String command, boolean icons) {
        line.append(Component.literal(icons ? "  hover for details" : "  (hover for details)")
                .withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.ITALIC));
        return line.withStyle(style -> Feedback.tip(style, details, command));
    }
}
