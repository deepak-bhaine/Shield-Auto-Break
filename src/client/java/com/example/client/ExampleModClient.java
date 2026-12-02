package com.shieldbreaker;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

public final class ShieldBreakerClient implements ClientModInitializer {
    public static final String MOD_ID = "shieldbreaker";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static Config config;
    private static Controller controller;

    private KeyMapping toggleKey;
    private KeyMapping setSwordKey;
    private KeyMapping setAxeKey;

    @Override
    public void onInitializeClient() {
        config = Config.load();
        controller = new Controller(config);

        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath(MOD_ID, "main"));
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.shieldbreaker.toggle", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, category));
        setSwordKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.shieldbreaker.set_sword", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, category));
        setAxeKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.shieldbreaker.set_axe", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, category));

        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
        HudElementRegistry.attachElementBefore(VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath(MOD_ID, "indicator"), ShieldBreakerClient::renderHud);

        LOGGER.info("Shield Breaker loaded (sword slot {}, axe slot {})", config.swordSlot, config.axeSlot);
    }

    // ---------------------------------------------------------------- keys / tick

    private void onTick(Minecraft client) {
        try {
            while (toggleKey.consumeClick()) toggle(client);
            while (setSwordKey.consumeClick()) assignSlot(client, true);
            while (setAxeKey.consumeClick()) assignSlot(client, false);
        } catch (RuntimeException e) {
            LOGGER.error("Shield Breaker key handling failed", e);
        }
        controller.tick(client);
    }

    private static void toggle(Minecraft client) {
        config.enabled = !config.enabled;
        config.save();
        message(client, config.enabled ? "Shield Breaker: ON" : "Shield Breaker: OFF",
                config.enabled ? ChatFormatting.GREEN : ChatFormatting.RED);
    }

    private static void assignSlot(Minecraft client, boolean sword) {
        LocalPlayer player = client.player;
        if (player == null) return;
        int slot = player.getInventory().getSelectedSlot() + 1;
        if (sword) {
            if (slot == config.axeSlot) {
                message(client, "Slot " + slot + " is already the axe slot", ChatFormatting.RED);
                return;
            }
            config.swordSlot = slot;
            message(client, "Sword slot set to " + slot, ChatFormatting.GREEN);
        } else {
            if (slot == config.swordSlot) {
                message(client, "Slot " + slot + " is already the sword slot", ChatFormatting.RED);
                return;
            }
            config.axeSlot = slot;
            message(client, "Axe slot set to " + slot, ChatFormatting.GREEN);
        }
        config.save();
    }

    private static void message(Minecraft client, String text, ChatFormatting color) {
        if (client.player != null) {
            client.player.displayClientMessage(Component.literal(text).withStyle(color), true);
        }
    }

    // ---------------------------------------------------------------- HUD

    private static void renderHud(GuiGraphics graphics, DeltaTracker tickCounter) {
        try {
            if (controller == null || config == null || !config.enabled || !config.showHud) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return;

            String text;
            int color;
            switch (controller.status) {
                case BLOCKING -> {
                    text = "Shield up: " + controller.hudName;
                    if (controller.hudHint != null) text += " (" + controller.hudHint + ")";
                    color = 0xFFFFAA00;
                }
                case AXE_ACTIVE -> {
                    text = "Axe ready: " + controller.hudName;
                    color = 0xFFFF5555;
                }
                case SHIELD_DOWN -> {
                    text = "Shield down";
                    color = 0xFF55FF55;
                }
                default -> {
                    return;
                }
            }

            int width = mc.font.width(text);
            int x = (graphics.guiWidth() - width) / 2;
            int y = graphics.guiHeight() / 2 + 20;
            graphics.fill(x - 3, y - 2, x + width + 3, y + 10, 0x90000000);
            graphics.drawString(mc.font, text, x, y, color, true);
        } catch (RuntimeException e) {
            LOGGER.error("Shield Breaker HUD render failed", e);
        }
    }

    // ---------------------------------------------------------------- config

    static final class Config {
        private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

        boolean enabled = true;
        int swordSlot = 1;
        int axeSlot = 2;
        double detectionRange = 5.0;
        boolean showHud = true;
        int maxAxeTicks = 40;
        int rearmCooldownTicks = 10;

        private static Path path() {
            return FabricLoader.getInstance().getConfigDir().resolve("shieldbreaker.json");
        }

        static Config load() {
            Config cfg = null;
            Path path = path();
            if (Files.isRegularFile(path)) {
                try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                    cfg = GSON.fromJson(reader, Config.class);
                } catch (IOException | JsonParseException e) {
                    LOGGER.warn("Could not read {}, using defaults", path, e);
                }
            }
            if (cfg == null) cfg = new Config();
            cfg.sanitize();
            cfg.save();
            return cfg;
        }

        void save() {
            Path path = path();
            try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                GSON.toJson(this, writer);
            } catch (IOException e) {
                LOGGER.warn("Could not write {}", path, e);
            }
        }

        void sanitize() {
            swordSlot = clamp(swordSlot, 1, 9);
            axeSlot = clamp(axeSlot, 1, 9);
            if (Double.isNaN(detectionRange)) detectionRange = 5.0;
            detectionRange = Math.max(2.0, Math.min(16.0, detectionRange));
            maxAxeTicks = clamp(maxAxeTicks, 10, 200);
            rearmCooldownTicks = clamp(rearmCooldownTicks, 0, 100);
        }

        private static int clamp(int v, int min, int max) {
            return Math.max(min, Math.min(max, v));
        }
    }

    // ---------------------------------------------------------------- logic

    static final class Controller {
        enum Status { NONE, BLOCKING, AXE_ACTIVE, SHIELD_DOWN }
        private enum State { IDLE, AXE_ACTIVE }
        private enum Reason { SHIELD_DOWN, LOST, TIMEOUT, INTERRUPTED, DISABLED }

        private static final double RANGE_HYSTERESIS = 1.5;
        private static final int SHIELD_DOWN_FLASH_TICKS = 30;
        private static final int MAX_CONSECUTIVE_ERRORS = 5;

        private final Config config;

        private State state = State.IDLE;
        private UUID trackedId;
        private int returnSlot = -1;
        private int activeAxeSlot = -1;
        private int ticksInAxe;
        private int cooldown;
        private boolean needsRelease;
        private int consecutiveErrors;
        private int flash;

        Status status = Status.NONE;
        String hudName = "";
        String hudHint;

        Controller(Config config) {
            this.config = config;
        }

        void tick(Minecraft mc) {
            try {
                doTick(mc);
                consecutiveErrors = 0;
            } catch (RuntimeException e) {
                consecutiveErrors++;
                LOGGER.error("Shield Breaker tick failed ({}/{})", consecutiveErrors, MAX_CONSECUTIVE_ERRORS, e);
                reset();
                if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
                    config.enabled = false;
                    config.save();
                    consecutiveErrors = 0;
                    if (mc.player != null) {
                        mc.player.displayClientMessage(
                                Component.literal("Shield Breaker disabled after repeated errors (see latest.log)")
                                        .withStyle(ChatFormatting.RED), false);
                    }
                }
            }
        }

        private void doTick(Minecraft mc) {
            LocalPlayer player = mc.player;
            ClientLevel level = mc.level;
            if (player == null || level == null || !player.isAlive() || player.isSpectator()) {
                reset();
                return;
            }
            Inventory inv = player.getInventory();

            if (!config.enabled) {
                if (state == State.AXE_ACTIVE) restoreSword(inv, Reason.DISABLED);
                status = Status.NONE;
                hudHint = null;
                return;
            }

            if (cooldown > 0) cooldown--;
            if (flash > 0) flash--;

            if (state == State.AXE_ACTIVE) {
                tickAxeActive(mc, player, level, inv);
            } else {
                tickIdle(mc, player, level, inv);
            }
        }

        private void tickIdle(Minecraft mc, LocalPlayer player, ClientLevel level, Inventory inv) {
            AbstractClientPlayer blocker = findBlockingOpponent(player, level);
            if (blocker == null) {
                needsRelease = false;
                hudHint = null;
                status = flash > 0 ? Status.SHIELD_DOWN : Status.NONE;
                return;
            }

            status = Status.BLOCKING;
            hudName = blocker.getName().getString();
            hudHint = configProblem(inv);

            if (hudHint != null || needsRelease || cooldown > 0) return;
            if (mc.screen != null || player.isUsingItem()) return;
            int swordIdx = config.swordSlot - 1;
            if (inv.getSelectedSlot() != swordIdx) return;

            returnSlot = swordIdx;
            activeAxeSlot = config.axeSlot - 1;
            trackedId = blocker.getUUID();
            ticksInAxe = 0;
            state = State.AXE_ACTIVE;
            status = Status.AXE_ACTIVE;
            inv.setSelectedSlot(activeAxeSlot);
        }

        private void tickAxeActive(Minecraft mc, LocalPlayer player, ClientLevel level, Inventory inv) {
            if (inv.getSelectedSlot() != activeAxeSlot) {
                finishWithoutRestore();
                return;
            }
            if (mc.screen != null) {
                needsRelease = true;
                restoreSword(inv, Reason.INTERRUPTED);
                return;
            }

            AbstractClientPlayer tracked = findPlayer(level, trackedId);
            ticksInAxe++;

            if (tracked == null || !tracked.isAlive()
                    || player.distanceTo(tracked) > config.detectionRange + RANGE_HYSTERESIS) {
                restoreSword(inv, Reason.LOST);
                return;
            }
            if (!isBlockingWithShield(tracked)) {
                restoreSword(inv, Reason.SHIELD_DOWN);
                return;
            }

            hudName = tracked.getName().getString();
            hudHint = null;
            status = Status.AXE_ACTIVE;

            if (ticksInAxe >= config.maxAxeTicks) {
                needsRelease = true;
                restoreSword(inv, Reason.TIMEOUT);
            }
        }

        private void restoreSword(Inventory inv, Reason reason) {
            if (inv.getSelectedSlot() == activeAxeSlot && returnSlot >= 0 && returnSlot <= 8) {
                inv.setSelectedSlot(returnSlot);
            }
            state = State.IDLE;
            trackedId = null;
            cooldown = config.rearmCooldownTicks;
            if (reason == Reason.SHIELD_DOWN) {
                flash = SHIELD_DOWN_FLASH_TICKS;
                status = Status.SHIELD_DOWN;
            } else {
                status = Status.NONE;
            }
            hudHint = null;
        }

        private void finishWithoutRestore() {
            state = State.IDLE;
            trackedId = null;
            needsRelease = true;
            cooldown = config.rearmCooldownTicks;
            status = Status.NONE;
            hudHint = null;
        }

        private void reset() {
            state = State.IDLE;
            trackedId = null;
            cooldown = 0;
            flash = 0;
            needsRelease = false;
            status = Status.NONE;
            hudHint = null;
        }

        private String configProblem(Inventory inv) {
            if (config.swordSlot == config.axeSlot) return "sword and axe slot are the same";
            if (!inv.getItem(config.axeSlot - 1).is(ItemTags.AXES)) return "no axe in slot " + config.axeSlot;
            return null;
        }

        private AbstractClientPlayer findBlockingOpponent(LocalPlayer player, ClientLevel level) {
            AbstractClientPlayer best = null;
            double bestDistance = Double.MAX_VALUE;
            for (AbstractClientPlayer other : level.players()) {
                if (other == player || other.isSpectator() || !other.isAlive()) continue;
                double distance = player.distanceTo(other);
                if (distance > config.detectionRange || distance >= bestDistance) continue;
                if (!isBlockingWithShield(other)) continue;
                if (!player.hasLineOfSight(other)) continue;
                best = other;
                bestDistance = distance;
            }
            return best;
        }

        private static AbstractClientPlayer findPlayer(ClientLevel level, UUID id) {
            if (id == null) return null;
            for (AbstractClientPlayer other : level.players()) {
                if (id.equals(other.getUUID())) return other;
            }
            return null;
        }

        private static boolean isBlockingWithShield(LivingEntity entity) {
            return entity.isBlocking() && entity.getUseItem().is(Items.SHIELD);
        }
    }
			}
