package com.simpleeconomy.ui;

import com.simpleeconomy.market.MarketCategory;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.ItemTags;
//? if >=1.21.2 {
/*import net.minecraft.world.entity.ai.attributes.Attributes;
*///?}
import net.minecraft.world.item.ArrowItem;
//? if <1.21.2 {
import net.minecraft.world.item.ArmorItem;
//?}
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BoatItem;
import net.minecraft.world.item.BrushItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.FishingRodItem;
import net.minecraft.world.item.FlintAndSteelItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MaceItem;
import net.minecraft.world.item.MinecartItem;
import net.minecraft.world.item.PotionItem;
import net.minecraft.world.item.ProjectileWeaponItem;
import net.minecraft.world.item.ShearsItem;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.SpyglassItem;
import net.minecraft.world.item.TridentItem;
//? if >=1.21.2 {
/*import net.minecraft.world.item.component.ItemAttributeModifiers;
*///?}
import net.minecraft.world.level.block.BambooStalkBlock;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.Block;
//? if <1.21.5 {
import net.minecraft.world.level.block.BushBlock;
//?}
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.CactusBlock;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
//? if >=1.21.5 {
/*import net.minecraft.world.level.block.VegetationBlock;
*///?}
import net.minecraft.world.level.block.VineBlock;

import java.util.Set;

public final class MarketCategories {
    private static final Set<Item> BREWING = Set.of(Items.BREWING_STAND, Items.CAULDRON, Items.GLASS_BOTTLE,
            Items.BLAZE_POWDER, Items.NETHER_WART, Items.FERMENTED_SPIDER_EYE, Items.SPIDER_EYE, Items.GHAST_TEAR,
            Items.GLISTERING_MELON_SLICE, Items.MAGMA_CREAM, Items.RABBIT_FOOT, Items.DRAGON_BREATH,
            Items.PHANTOM_MEMBRANE);
    private static final Set<Item> ENCHANTING = Set.of(Items.ENCHANTED_BOOK, Items.EXPERIENCE_BOTTLE,
            Items.ENCHANTING_TABLE);
    private static final Set<Item> REDSTONE = Set.of(Items.REDSTONE, Items.REDSTONE_TORCH, Items.REDSTONE_BLOCK,
            Items.REDSTONE_LAMP, Items.PISTON, Items.STICKY_PISTON, Items.OBSERVER, Items.DISPENSER, Items.DROPPER,
            Items.HOPPER, Items.LEVER, Items.TARGET, Items.TNT, Items.DAYLIGHT_DETECTOR, Items.TRIPWIRE_HOOK,
            Items.NOTE_BLOCK, Items.CRAFTER, Items.LIGHTNING_ROD, Items.TRAPPED_CHEST, Items.SCULK_SENSOR,
            Items.CALIBRATED_SCULK_SENSOR);
    private static final Set<Item> COMBAT = Set.of(Items.TOTEM_OF_UNDYING, Items.END_CRYSTAL, Items.WOLF_ARMOR);
    private static final Set<Item> TOOLS = Set.of(Items.COMPASS, Items.RECOVERY_COMPASS, Items.CLOCK, Items.LEAD,
            Items.NAME_TAG, Items.ELYTRA, Items.SADDLE, Items.FIREWORK_ROCKET, Items.ENDER_PEARL);
    private static final Set<Item> NATURE = Set.of(Items.GRAVEL, Items.CLAY, Items.SNOW, Items.SNOW_BLOCK, Items.ICE,
            Items.PACKED_ICE, Items.BLUE_ICE, Items.MOSS_BLOCK, Items.BONE_MEAL, Items.EGG, Items.COBWEB, Items.PUMPKIN,
            Items.MELON, Items.HONEYCOMB, Items.TURTLE_EGG, Items.SNIFFER_EGG);
    private static final Set<Item> MISC = Set.of(Items.PAINTING, Items.ITEM_FRAME, Items.GLOW_ITEM_FRAME,
            Items.ARMOR_STAND, Items.MAP, Items.FILLED_MAP, Items.BOOK, Items.WRITABLE_BOOK, Items.WRITTEN_BOOK);

    private MarketCategories() {
    }

    public static MarketCategory classify(ItemStack stack) {
        Item item = stack.getItem();
        if (ENCHANTING.contains(item) || stack.has(DataComponents.STORED_ENCHANTMENTS)) {
            return MarketCategory.ENCHANTING;
        }
        if (item instanceof ArrowItem || stack.is(ItemTags.SWORDS) || item instanceof ProjectileWeaponItem
                //? if >=1.21.11 {
                /*|| stack.is(ItemTags.SPEARS)
                *///?}
                || item instanceof TridentItem || item instanceof MaceItem || item instanceof ShieldItem
                || isArmor(stack) || COMBAT.contains(item)) {
            return MarketCategory.COMBAT;
        }
        if (item instanceof PotionItem || BREWING.contains(item)) {
            return MarketCategory.BREWING;
        }
        if (stack.has(DataComponents.FOOD) || item == Items.CAKE) {
            return MarketCategory.FOOD;
        }
        Block block = item instanceof BlockItem blockItem ? blockItem.getBlock() : null;
        if (REDSTONE.contains(item) || block instanceof DiodeBlock || block instanceof BaseRailBlock
                || block instanceof ButtonBlock || block instanceof BasePressurePlateBlock) {
            return MarketCategory.REDSTONE;
        }
        if (stack.is(ItemTags.AXES) || stack.is(ItemTags.PICKAXES) || stack.is(ItemTags.SHOVELS)
                || stack.is(ItemTags.HOES) || item instanceof ShearsItem || item instanceof FishingRodItem
                || item instanceof FlintAndSteelItem || item instanceof BrushItem || item instanceof SpyglassItem
                || item instanceof BucketItem || item == Items.MILK_BUCKET || item instanceof BoatItem
                || item instanceof MinecartItem || TOOLS.contains(item)) {
            return MarketCategory.TOOLS;
        }
        if (NATURE.contains(item) || isVegetation(block) || block instanceof LeavesBlock
                || block instanceof VineBlock || block instanceof SugarCaneBlock || block instanceof CactusBlock
                || block instanceof BambooStalkBlock || stack.is(ItemTags.DIRT) || stack.is(ItemTags.SAND)
                || stack.is(ItemTags.COAL_ORES) || stack.is(ItemTags.IRON_ORES) || stack.is(ItemTags.COPPER_ORES)
                || stack.is(ItemTags.GOLD_ORES) || stack.is(ItemTags.REDSTONE_ORES) || stack.is(ItemTags.LAPIS_ORES)
                || stack.is(ItemTags.DIAMOND_ORES) || stack.is(ItemTags.EMERALD_ORES)) {
            return MarketCategory.NATURE;
        }
        if (block != null) {
            return MarketCategory.BUILDING;
        }
        if (MISC.contains(item) || item instanceof SpawnEggItem || stack.has(DataComponents.JUKEBOX_PLAYABLE)) {
            return MarketCategory.MISC;
        }
        return MarketCategory.INGREDIENTS;
    }

    // Covers humanoid and animal armor alike.
    private static boolean isArmor(ItemStack stack) {
        //? if >=1.21.2 {
        /*return stack.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY).modifiers()
                .stream().anyMatch(entry -> entry.attribute().equals(Attributes.ARMOR));
        *///?} else {
        return stack.getItem() instanceof ArmorItem;
        //?}
    }

    private static boolean isVegetation(Block block) {
        //? if >=1.21.5 {
        /*return block instanceof VegetationBlock;
        *///?} else {
        return block instanceof BushBlock;
        //?}
    }
}
