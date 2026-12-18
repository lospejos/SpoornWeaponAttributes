package org.spoorn.spoornweaponattributes.fabric.test;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;

import java.util.function.Function;

/**
 * Real client + integrated server: attributes are rolled on inventory tick, each attribute changes a real player
 * attack, the anvil rerolls and upgrades, the tooltip shows the values.
 */
public class SpoornWeaponAttributesClientGameTest implements FabricClientGameTest {
    private static final float HP = 1000;

    @Override
    public void runTest(ClientGameTestContext context) {
        // Architectury TransformerRuntime (dev launch) leaves a non-daemon thread pool running, so the JVM never exits
        // and the client shutdown watchdog crashes the run. Exit once the render thread is done; a failed test
        // never gets here, it crashes the client with a non-zero exit code first.
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> {
            Thread render = Thread.currentThread();
            Thread exit = new Thread(() -> {
                try {
                    render.join();
                } catch (InterruptedException ignored) {
                }
                System.exit(0);
            }, "gametest exit");
            exit.setDaemon(true);
            exit.start();
        });

        try (var world = context.worldBuilder().create()) {
            var server = world.getServer();
            StringBuilder bad = new StringBuilder();
            server.runCommand("gamemode survival @p");
            server.runCommand("time set noon");

            // Inventory tick rolls attributes on weapons/tools only.
            server.runCommand("give @p minecraft:wooden_sword");
            server.runCommand("give @p minecraft:stone");
            context.waitTicks(5);
            bad.append(server.<String, RuntimeException>computeOnServer(s -> {
                StringBuilder b = new StringBuilder();
                for (var stack : player(s).getInventory()) {
                    if (stack.is(Items.WOODEN_SWORD) && !has(stack, "swa3")) b.append("sword not rolled;");
                    if (stack.is(Items.STONE) && has(stack, "swa3")) b.append("stone rolled;");
                }
                return b.toString();
            }));
            server.runCommand("clear @p");

            // Each attribute in a real attack. An empty swa3 tag keeps the sword from rolling random attributes.
            float base = hit(context, server, "", 6, false, t -> "").damage;
            if (base <= 0) bad.append("base attack did no damage;");

            Hit fire = hit(context, server, "FIRE:{bonusDmg:5f,dur:3f}", 6, false,
                    t -> t.getRemainingFireTicks() > 0 ? "" : "fire: target not burning;");
            bad.append(fire.extra);
            if (!near(fire.damage, base + 5)) bad.append("fire: damage ").append(fire.damage).append(" != ").append(base + 5).append(';');

            Hit cold = hit(context, server, "COLD:{bonusDmg:2f,slowDur:3f,freezeDur:2f}", 6, false,
                    t -> t.hasEffect(MobEffects.SLOWNESS) && t.getTicksFrozen() > 0 ? "" : "cold: target not slowed/frozen;");
            bad.append(cold.extra);
            if (!near(cold.damage, base + 2)) bad.append("cold: damage ").append(cold.damage).append(" != ").append(base + 2).append(';');

            Hit poison = hit(context, server, "POISON:{bonusDmg:1f,dur:3f}", 6, false,
                    t -> t.hasEffect(MobEffects.POISON) ? "" : "poison: target not poisoned;");
            bad.append(poison.extra);
            if (!near(poison.damage, base + 1)) bad.append("poison: damage ").append(poison.damage).append(" != ").append(base + 1).append(';');

            Hit lightning = hit(context, server, "LIGHTNING:{bonusDmg:3f}", 6, false, t -> "");
            if (!near(lightning.damage, base + 3)) bad.append("lightning: damage ").append(lightning.damage).append(" != ").append(base + 3).append(';');

            // critChance 1 always crits, default multiplier 2.5.
            Hit crit = hit(context, server, "CRIT:{critChance:1f}", 6, false, t -> "");
            if (!near(crit.damage, base * 2.5f)) bad.append("crit: damage ").append(crit.damage).append(" != ").append(base * 2.5f).append(';');

            // Lifesteal 50%: the player (at 10 HP) heals half of the damage.
            Hit steal = hit(context, server, "LIFESTEAL:{lifesteal:50f}", 6, false, t -> "");
            if (!near(steal.playerHp, 10 + base / 2)) bad.append("lifesteal: player health ").append(steal.playerHp).append(" != ").append(10 + base / 2).append(';');

            // Explosion next to the player: a mob nearby is hurt, the player is not.
            Hit boom = hit(context, server, "EXPLOSIVE:{explosionChance:1f}", 1.5, true, t -> "");
            if (boom.bystanderDamage <= 0) bad.append("explosive: bystander not hurt;");
            if (!near(boom.playerHp, 10)) bad.append("explosive: player health ").append(boom.playerHp).append(" != 10;");
            server.runCommand("item replace entity @p weapon.mainhand with minecraft:air");

            bad.append(anvil(server));
            bad.append(tooltip(context));

            context.takeScreenshot("spoornweaponattributes");
            if (!bad.isEmpty()) throw new AssertionError(bad.toString());
        }
    }

    private record Hit(float damage, float playerHp, float bystanderDamage, String extra) {
    }

    /**
     * The player (at 10 HP) hits a fresh 1000 HP pig {@code dist} blocks away with a wooden sword carrying {@code swa}.
     * With {@code bystander}, a second pig stands 3 blocks behind the target, out of sweep range.
     */
    private static Hit hit(ClientGameTestContext context, TestServerContext server, String swa, double dist, boolean bystander,
                           Function<LivingEntity, String> check) {
        server.runCommand("item replace entity @p weapon.mainhand with minecraft:wooden_sword[minecraft:custom_data={swa3:{" + swa + "}}]");
        context.waitTicks(25); // full attack charge
        return server.<Hit, RuntimeException>computeOnServer(s -> {
            var p = player(s);
            p.setHealth(10);
            var target = pig(p, dist, 0);
            var other = bystander ? pig(p, dist, 3) : null;
            p.attack(target);
            var hit = new Hit(HP - target.getHealth(), p.getHealth(), other == null ? 0 : HP - other.getHealth(), check.apply(target));
            target.discard();
            if (other != null) other.discard();
            return hit;
        });
    }

    private static LivingEntity pig(ServerPlayer p, double dx, double dz) {
        var level = (ServerLevel) p.level();
        var pig = EntityTypes.PIG.create(level, EntitySpawnReason.COMMAND);
        pig.setNoAi(true);
        pig.getAttribute(Attributes.MAX_HEALTH).setBaseValue(HP);
        pig.setHealth(HP);
        pig.setPos(p.getX() + dx, p.getY(), p.getZ() + dz);
        level.addFreshEntity(pig);
        return pig;
    }

    /** Reroll (lapis) drops old attributes and rolls new ones on take; upgrade (diamond) keeps them. */
    private static String anvil(TestServerContext server) {
        return server.<String, RuntimeException>computeOnServer(s -> {
            var p = player(s);
            p.giveExperienceLevels(10);
            StringBuilder b = new StringBuilder();

            var m = new AnvilMenu(1, p.getInventory(), ContainerLevelAccess.NULL);
            m.getSlot(0).set(sword("FIRE:{bonusDmg:1f}"));
            m.getSlot(1).set(new ItemStack(Items.LAPIS_LAZULI));
            var out = m.getSlot(2).getItem();
            if (out.isEmpty()) return "reroll: no anvil result;";
            if (has(out, "swa3") || !flag(out, "swa3_reroll")) b.append("reroll: result not marked for reroll;");
            m.getSlot(2).onTake(p, out);
            if (!has(out, "swa3") || flag(out, "swa3_reroll")) b.append("reroll: not rolled on take;");

            var m2 = new AnvilMenu(2, p.getInventory(), ContainerLevelAccess.NULL);
            m2.getSlot(0).set(sword("FIRE:{bonusDmg:1f}"));
            m2.getSlot(1).set(new ItemStack(Items.DIAMOND));
            var up = m2.getSlot(2).getItem();
            if (up.isEmpty() || !flag(up, "swa3_upgrade")) return b.append("upgrade: result not marked for upgrade;").toString();
            m2.getSlot(2).onTake(p, up);
            CompoundTag swa = data(up).getCompoundOrEmpty("swa3");
            if (flag(up, "swa3_upgrade")) b.append("upgrade: flag left on item;");
            if (swa.getCompoundOrEmpty("FIRE").getFloatOr("bonusDmg", 0) < 1) b.append("upgrade: existing attribute lost;");
            return b.toString();
        });
    }

    private static String tooltip(ClientGameTestContext context) {
        return context.<String, RuntimeException>computeOnClient(mc -> {
            var lines = sword("FIRE:{bonusDmg:5f}").getTooltipLines(Item.TooltipContext.of(mc.level), mc.player, TooltipFlag.NORMAL);
            return lines.stream().anyMatch(l -> l.getString().contains("+5 Fire Damage")) ? "" : "tooltip has no '+5 Fire Damage': " + lines + ";";
        });
    }

    private static ItemStack sword(String swa) {
        var stack = new ItemStack(Items.WOODEN_SWORD);
        try {
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(TagParser.parseCompoundFully("{swa3:{" + swa + "}}")));
        } catch (Exception e) {
            throw new AssertionError("bad test NBT " + swa, e);
        }
        return stack;
    }

    private static ServerPlayer player(MinecraftServer s) {
        return s.getPlayerList().getPlayers().getFirst();
    }

    private static CompoundTag data(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
    }

    private static boolean has(ItemStack stack, String key) {
        return data(stack).contains(key);
    }

    private static boolean flag(ItemStack stack, String key) {
        return data(stack).getBooleanOr(key, false);
    }

    private static boolean near(double a, double b) {
        return Math.abs(a - b) < 1e-3;
    }
}
