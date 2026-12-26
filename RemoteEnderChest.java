package com.example.addon.modules;

import com.example.addon.AddonTemplate;
import java.util.List;
import java.util.function.Predicate;
import meteordevelopment.meteorclient.events.meteor.KeyInputEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import meteordevelopment.meteorclient.utils.misc.input.KeyAction;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;

import static org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_ALT;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT_ALT;

public class RemoteEnderChest extends Module {
    private final SettingGroup sgGeneral = settings.createGroup("RemoteEnderChest");
    private final SettingGroup sgItemSaver = settings.createGroup("ItemSaver");

    private final Setting<Keybind> toggleGui = sgGeneral.add(new KeybindSetting(
        "GUI Key (Press it)",
        "Key to toggle Ender Chest GUI.",
        Keybind.fromKey(GLFW_KEY_LEFT_ALT),
        value -> {},
        value -> {},
        null,
        () -> {}
    ));

    private final Setting<Boolean> invKeyBlocker = sgGeneral.add(new BoolSetting.Builder()
        .name("inventory-key-modifier")
        .description("Make the Inventory Key open the EnderChest GUI when you have one saved.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> enableItemSaver = sgItemSaver.add(new BoolSetting.Builder()
        .name("enable-item-saver")
        .description("Automatically moves items into the linked Ender Chest when low health.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> healthThreshold = sgItemSaver.add(new DoubleSetting.Builder()
        .name("health-threshold")
        .description("Move items when health is equal to or below this value.")
        .defaultValue(4.0)
        .min(0.0)
        .max(20.0)
        .sliderRange(0.0, 20.0)
        .visible(enableItemSaver::get)
        .build()
    );

    private final Setting<Boolean> totemCheck = sgItemSaver.add(new BoolSetting.Builder()
        .name("check-for-totem")
        .description("Do not store items while holding a Totem of Undying.")
        .defaultValue(true)
        .visible(enableItemSaver::get)
        .build()
    );

    private final Setting<List<Item>> items = sgItemSaver.add(new ItemListSetting.Builder()
        .name("Items to save")
        .description("Items prioritized for storage.")
        .visible(enableItemSaver::get)
        .build()
    );

    private final Setting<Boolean> keepInv = sgItemSaver.add(new BoolSetting.Builder()
        .name("keep-inventory")
        .description("Also try to save the rest of your inventory.")
        .defaultValue(true)
        .visible(enableItemSaver::get)
        .build()
    );

    private final Setting<Keybind> itemSaverHotkey = sgItemSaver.add(new KeybindSetting(
        "Item Saver HotKey",
        "Quickly store items when pressing this button.",
        Keybind.fromKey(GLFW_KEY_RIGHT_ALT),
        value -> {},
        value -> {},
        null,
        () -> {}
    ));

    private boolean guiHidden = false;
    private boolean guiWasOpen = false;
    private boolean lastKeyState = false;
    private boolean lastSaverKeyState = false;

    private boolean saverTriggeredLastTick = false;

    private ContainerScreen savedScreen = null;
    private int savedSyncId = -1;
    private Level lastWorld = null;
    private BlockPos potentialEChestPos = null;

    public RemoteEnderChest() {
        super(
            AddonTemplate.CATEGORY,
            "RemoteEnderChest",
            "Access your Ender Chest anywhere and move freely while it is open."
        );
    }

    public static RemoteEnderChest get() {
        if (Modules.get() == null) return null;
        return Modules.get().get(RemoteEnderChest.class);
    }

    public static boolean isEChestLinked() {
        RemoteEnderChest module = get();
        return module != null && module.isLinked();
    }

    // ------------------------------------------------------------
    // TPAura / TPAttack integration
    // ------------------------------------------------------------

    public boolean isLinked() {
        return hasValidConnection();
    }

    public boolean hasValidConnection() {
        if (!isActive()) return false;
        if (mc.player == null || mc.level == null) return false;
        if (savedScreen == null || savedSyncId == -1) return false;
        if (lastWorld != mc.level) return false;

        return mc.player.containerMenu instanceof ChestMenu
            && mc.player.containerMenu.containerId == savedSyncId;
    }

    public boolean isConnectionHidden() {
        return hasValidConnection() && guiHidden;
    }

    public int getSavedSyncId() {
        return hasValidConnection() ? savedSyncId : -1;
    }

    public boolean pullMatchingToHotbar(Predicate<ItemStack> matcher) {
        if (!hasValidConnection() || mc.player == null || mc.gameMode == null || matcher == null) {
            return false;
        }
        if (!(mc.player.containerMenu instanceof ChestMenu chestMenu) || chestMenu.containerId != savedSyncId) {
            return false;
        }

        if (matcher.test(mc.player.getMainHandItem()) || matcher.test(mc.player.getOffhandItem())) {
            return true;
        }

        for (int h = 0; h < 9; h++) {
            if (matcher.test(mc.player.getInventory().getItem(h))) {
                mc.player.getInventory().setSelectedSlot(h);
                return true;
            }
        }

        for (int i = 0; i < chestMenu.slots.size(); i++) {
            Slot slot = chestMenu.slots.get(i);
            if (slot.container != mc.player.getInventory() && matcher.test(slot.getItem())) {
                mc.gameMode.handleContainerInput(chestMenu.containerId, i, 0, ContainerInput.QUICK_MOVE, mc.player);
                for (int h = 0; h < 9; h++) {
                    if (matcher.test(mc.player.getInventory().getItem(h))) {
                        mc.player.getInventory().setSelectedSlot(h);
                        return true;
                    }
                }
                return true;
            }
        }

        return false;
    }

    public boolean pullItemToHotbar(Item wantedItem) {
        if (wantedItem == null) return false;
        return pullMatchingToHotbar(stack -> stack.is(wantedItem));
    }

    public void returnItemToEnderChest(Item wantedItem, int originalSlot) {
        if (mc.player == null || mc.gameMode == null) return;

        if (hasValidConnection() && mc.player.containerMenu instanceof ChestMenu chestMenu && chestMenu.containerId == savedSyncId && wantedItem != null) {
            for (int i = 0; i < chestMenu.slots.size(); i++) {
                Slot slot = chestMenu.slots.get(i);
                if (slot.container == mc.player.getInventory() && slot.getItem().is(wantedItem)) {
                    mc.gameMode.handleContainerInput(chestMenu.containerId, i, 0, ContainerInput.QUICK_MOVE, mc.player);
                    break;
                }
            }
        }

        if (originalSlot >= 0 && originalSlot < 9) {
            mc.player.getInventory().setSelectedSlot(originalSlot);
        }
    }

    // ------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------

    @Override
    public void onDeactivate() {
        resetStuff(true);
    }

    // ------------------------------------------------------------
    // Key handling
    // ------------------------------------------------------------

    @EventHandler
    private void onKey(KeyInputEvent event) {
        if (!hasValidConnection()) return;
        if (event.action != KeyAction.Press) return;

        int inventoryKeyCode = mc.options.keyInventory.getDefaultKey().getValue();

        if (!guiHidden && event.key() == inventoryKeyCode) {
            event.cancel();
            mc.gui.setScreen(null);
            guiHidden = true;
            return;
        }

        if (guiHidden && invKeyBlocker.get() && event.key() == inventoryKeyCode) {
            event.cancel();
            mc.gui.setScreen(savedScreen);
            guiHidden = false;
        }
    }

    // ------------------------------------------------------------
    // Tick
    // ------------------------------------------------------------

    @EventHandler
    private void onPreTick(TickEvent.Pre event) {
        if (mc.player == null || mc.level == null) return;

        if (lastWorld != null && lastWorld != mc.level) {
            resetStuff(false);
            lastWorld = mc.level;
            if (chatFeedback) error("World changed. EChest link broken.");
        }

        if (mc.hitResult instanceof BlockHitResult bhr) {
            potentialEChestPos = bhr.getBlockPos();

            if (mc.level.getBlockState(bhr.getBlockPos()).getBlock() == Blocks.ENDER_CHEST
                && mc.options.keyUse.isDown()
                && !isEnderChestScreen(potentialEChestPos)
                && !guiHidden) {

                if (mc.gameMode != null) {
                    mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, bhr);
                }
            }
        } else {
            potentialEChestPos = null;
        }

        if (savedScreen == null && !guiWasOpen && !guiHidden) {
            createConnection();
        }

        boolean keyDown = toggleGui.get().isPressed();
        boolean keyJustPressed = keyDown && !lastKeyState;
        lastKeyState = keyDown;

        if (keyJustPressed && hasValidConnection()) {
            if (guiHidden) {
                mc.gui.setScreen(savedScreen);
                guiHidden = false;
            } else {
                mc.gui.setScreen(null);
                guiHidden = true;
            }
        }

        if (savedScreen != null) {
            if (mc.player.containerMenu == null
                || mc.player.containerMenu.containerId != savedSyncId
                || !(mc.player.containerMenu instanceof ChestMenu)) {

                resetStuff(false);
                if (chatFeedback) error("Ender Chest handler invalid. Link broken.");
                return;
            }

            if (!guiHidden && mc.gui.screen() == null && guiWasOpen) {
                resetStuff(false);
                if (chatFeedback) error("Ender Chest GUI closed. Link broken.");
                return;
            }

            if (mc.level != lastWorld) {
                resetStuff(false);
                if (chatFeedback) error("World changed. Link broken.");
                return;
            }

            checkAndSaveItems();
        }

        lastWorld = mc.level;
    }

    // ------------------------------------------------------------
    // Connection creation
    // ------------------------------------------------------------

    private void createConnection() {
        if (!(mc.gui.screen() instanceof ContainerScreen screen)) return;
        if (!(mc.player.containerMenu instanceof ChestMenu menu)) return;
        if (menu.getType() != MenuType.GENERIC_9x3) return;
        if (potentialEChestPos == null) return;

        if (mc.level.getBlockState(potentialEChestPos).getBlock() != Blocks.ENDER_CHEST) {
            return;
        }

        savedScreen = screen;
        savedSyncId = menu.containerId;
        guiHidden = true;
        guiWasOpen = true;
        lastWorld = mc.level;

        mc.gui.setScreen(null);

        if (chatFeedback) {
            info("EChest link created! Press " + toggleGui.get() + " to toggle the GUI.");
        }
    }

    private boolean isEnderChestScreen(BlockPos echest) {
        if (echest == null || mc.level == null) return false;

        return mc.gui.screen() instanceof ContainerScreen screen
            && screen.getMenu().getType() == MenuType.GENERIC_9x3
            && mc.level.getBlockState(echest).getBlock() == Blocks.ENDER_CHEST;
    }

    // ------------------------------------------------------------
    // Item saver
    // ------------------------------------------------------------

    private void checkAndSaveItems() {
        if (!enableItemSaver.get()) return;
        if (!(mc.player.containerMenu instanceof ChestMenu handler)) return;
        if (handler.containerId != savedSyncId) return;
        if (mc.gameMode == null) return;

        boolean keyDown = itemSaverHotkey.get().isPressed();
        boolean manualTrigger = keyDown && !lastSaverKeyState;
        lastSaverKeyState = keyDown;

        boolean hasTotem =
            mc.player.getMainHandItem().is(Items.TOTEM_OF_UNDYING)
                || mc.player.getOffhandItem().is(Items.TOTEM_OF_UNDYING);

        boolean automaticTrigger =
            mc.player.getHealth() <= healthThreshold.get()
                && !(totemCheck.get() && hasTotem);

        if (!manualTrigger && !automaticTrigger) {
            saverTriggeredLastTick = false;
            return;
        }

        if (automaticTrigger && saverTriggeredLastTick && !manualTrigger) return;

        saverTriggeredLastTick = true;

        List<Item> targetItems = items.get();
        boolean movedAny = false;

        for (int i = 0; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);

            if (slot.container != mc.player.getInventory()) continue;

            ItemStack stack = slot.getItem();
            if (stack.isEmpty()) continue;

            if (targetItems.contains(stack.getItem())) {
                mc.gameMode.handleContainerInput(
                    handler.containerId,
                    i,
                    0,
                    ContainerInput.QUICK_MOVE,
                    mc.player
                );

                movedAny = true;
            }
        }

        if (keepInv.get()) {
            for (int i = 0; i < handler.slots.size(); i++) {
                Slot slot = handler.slots.get(i);

                if (slot.container != mc.player.getInventory()) continue;

                ItemStack stack = slot.getItem();
                if (stack.isEmpty()) continue;

                mc.gameMode.handleContainerInput(
                    handler.containerId,
                    i,
                    0,
                    ContainerInput.QUICK_MOVE,
                    mc.player
                );

                movedAny = true;
            }
        }

        if (movedAny && chatFeedback) {
            warning("Items saved into Ender Chest!");
        }
    }

    // ------------------------------------------------------------
    // Cleanup
    // ------------------------------------------------------------

    private void resetStuff(boolean sendClosePacket) {
        if (sendClosePacket && savedSyncId != -1 && mc.getConnection() != null) {
            mc.getConnection().send(new ServerboundContainerClosePacket(savedSyncId));
        }

        guiHidden = false;
        guiWasOpen = false;
        lastKeyState = false;
        lastSaverKeyState = false;
        saverTriggeredLastTick = false;

        potentialEChestPos = null;
        savedScreen = null;
        savedSyncId = -1;
    }

    private void resetStuff() {
        resetStuff(true);
    }
}
