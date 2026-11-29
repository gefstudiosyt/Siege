package dev.nightsiege;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.monster.piglin.PiglinBrute;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;

/** Tiers: 0 none, 1 leather/gold, 2 iron, 3 enchanted iron, 4 some diamond. */
public final class Equipment {
    private static final EquipmentSlot[] ARMOR = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
    private static final Item[] LEATHER = {
            Items.LEATHER_HELMET, Items.LEATHER_CHESTPLATE, Items.LEATHER_LEGGINGS, Items.LEATHER_BOOTS};
    private static final Item[] GOLD = {
            Items.GOLDEN_HELMET, Items.GOLDEN_CHESTPLATE, Items.GOLDEN_LEGGINGS, Items.GOLDEN_BOOTS};
    private static final Item[] IRON = {
            Items.IRON_HELMET, Items.IRON_CHESTPLATE, Items.IRON_LEGGINGS, Items.IRON_BOOTS};
    private static final Item[] DIAMOND = {
            Items.DIAMOND_HELMET, Items.DIAMOND_CHESTPLATE, Items.DIAMOND_LEGGINGS, Items.DIAMOND_BOOTS};

    public static void apply(ServerLevel level, Mob mob, int tier) {
        boolean usesWeapons = mob instanceof Zombie || mob instanceof AbstractSkeleton;
        if (tier <= 0 || !(usesWeapons || mob instanceof PiglinBrute)) return;
        RandomSource random = level.getRandom();
        float armorChance = 0.15f + 0.12f * Math.min(tier, 4);

        for (int i = 0; i < ARMOR.length; i++) {
            if (random.nextFloat() >= armorChance) continue;
            Item[] set = tier == 1 ? (random.nextBoolean() ? LEATHER : GOLD) : IRON;
            if (tier >= 4 && random.nextFloat() < 0.15f) set = DIAMOND;
            ItemStack stack = new ItemStack(set[i]);
            if (tier >= 3 && random.nextFloat() < 0.4f) enchant(level, stack, Enchantments.PROTECTION, 1 + random.nextInt(2));
            mob.setItemSlot(ARMOR[i], stack);
            mob.setDropChance(ARMOR[i], Config.get().equipmentDropChance);
        }

        if (mob instanceof Zombie && random.nextFloat() < armorChance) {
            Item sword = tier == 1 ? Items.GOLDEN_SWORD : Items.IRON_SWORD;
            if (tier >= 4 && random.nextFloat() < 0.15f) sword = Items.DIAMOND_SWORD;
            ItemStack stack = new ItemStack(sword);
            if (tier >= 3 && random.nextFloat() < 0.4f) enchant(level, stack, Enchantments.SHARPNESS, 1 + random.nextInt(2));
            mob.setItemSlot(EquipmentSlot.MAINHAND, stack);
        } else if (tier >= 3 && random.nextFloat() < 0.4f && mob.getMainHandItem().is(Items.BOW)) {
            enchant(level, mob.getMainHandItem(), Enchantments.POWER, 1 + random.nextInt(2));
        }
        mob.setDropChance(EquipmentSlot.MAINHAND, Config.get().equipmentDropChance);
    }

    private static void enchant(ServerLevel level, ItemStack stack, ResourceKey<Enchantment> key, int power) {
        stack.enchant(level.registryAccess().registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(key), power);
    }
}
