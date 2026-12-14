package com.simpleeconomy.ui;

import com.simpleeconomy.command.EconomyRuntime;
import com.simpleeconomy.command.Permissions;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

public final class HubScreen implements MenuView {
    private HubScreen() {
    }

    public static void open(ServerPlayer player) {
        if (HubSupport.runtime(player).isPresent()) {
            ServerMenu.open(player, new HubScreen());
        }
    }

    @Override
    public Component title() {
        return Component.literal("Economy Menu");
    }

    @Override
    public int rows() {
        return 3;
    }

    @Override
    public void draw(MenuCanvas canvas) {
        canvas.fill(Icons.filler());
        ServerPlayer viewer = canvas.viewer();
        canvas.set(22, Icons.button(Items.BARRIER, HubSupport.text("Close", ChatFormatting.RED), List.of()),
                click -> {
                    Feedback.click(click.player());
                    click.player().closeContainer();
                });

        Optional<EconomyRuntime> runtime = EconomyRuntime.current();
        if (runtime.isEmpty()) {
            canvas.set(13, Icons.button(Items.BARRIER,
                    HubSupport.text("Economy unavailable", ChatFormatting.RED), List.of()));
            return;
        }
        EconomyRuntime economy = runtime.get();
        String balance = economy.economy().format(economy.economy().getBalance(viewer.getUUID()));
        canvas.set(4, Icons.head(viewer.getUUID(), viewer.getGameProfile().getName(),
                HubSupport.text(viewer.getGameProfile().getName(), ChatFormatting.YELLOW),
                List.of(HubSupport.text("Balance: " + balance, ChatFormatting.GOLD))));

        link(canvas, 10, Permissions.SHOP, Items.EMERALD, "Market", "Browse player and server shops",
                MarketScreen::open);
        link(canvas, 11, Permissions.SHOP, Items.CHEST, "My Shop", "Manage your listings",
                ShopManageScreen::open);
        link(canvas, 12, Permissions.USE, Items.ENDER_CHEST, "Inbox", "Claim waiting items",
                InboxScreen::open);
        link(canvas, 14, Permissions.DAILY, Items.CLOCK, "Daily Reward", "Claim and view your streak",
                DailyScreen::open);
        link(canvas, 16, Permissions.COINFLIP, Items.SUNFLOWER, "Coinflip", "Wager against other players",
                CoinflipLobbyScreen::open);
    }

    private static void link(MenuCanvas canvas, int slot, PermissionNode<Boolean> node, Item item, String name,
                             String description, Consumer<ServerPlayer> target) {
        if (!Permissions.check(canvas.viewer(), node)) {
            canvas.set(slot, Icons.button(Items.GRAY_DYE, HubSupport.text(name, ChatFormatting.DARK_GRAY),
                    List.of(HubSupport.text("You don't have permission", ChatFormatting.RED))));
            return;
        }
        canvas.set(slot, Icons.button(item, HubSupport.text(name, ChatFormatting.GREEN),
                List.of(HubSupport.text(description, ChatFormatting.GRAY))), click -> {
            Feedback.click(click.player());
            target.accept(click.player());
        });
    }
}
