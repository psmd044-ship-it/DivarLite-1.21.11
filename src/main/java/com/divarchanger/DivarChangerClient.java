package com.divarchanger;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import org.lwjgl.glfw.GLFW;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

public class DivarChangerClient implements ClientModInitializer {
    static final Path CONFIG_DIR = FabricLoader.getInstance().getConfigDir();
    static final Path SETTINGS_FILE = CONFIG_DIR.resolve("divarlite_settings.properties");
    static final Path PRODUCTS_FILE = CONFIG_DIR.resolve("divarlite_products.txt");

    static class ProductEntry {
        final String plainName;
        int count;
        boolean enabled;

        ProductEntry(String plainName, int count, boolean enabled) {
            this.plainName = plainName;
            this.count = Math.max(1, Math.min(64, count));
            this.enabled = enabled;
        }
    }

    static KeyBinding splitKey;

    static boolean autoScreenshot = true;
    static boolean splitEnabled = true;
    static boolean autoSplitAfterSale = false;
    static int defaultSplitCount = 4;
    static int selectedProductIndex = 0;

    static final List<ProductEntry> products = new ArrayList<>();
    static int screenshotDelayTicks = -1;
    static int autoSplitDelayTicks = -1;
    static final List<int[]> clickQueue = new ArrayList<>();
    static int clickDelayTicks = 0;
    static long lastKeyMs = 0;
// === END PART 1A ===
    @Override
    public void onInitializeClient() {
        loadSettings();
        loadProducts();

        splitKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.divarlite.split", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_H, KeyBinding.Category.MISC));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (splitKey.wasPressed()) {
                if (System.currentTimeMillis() - lastKeyMs > 120 && client.player != null && splitEnabled) {
                    lastKeyMs = System.currentTimeMillis();
                    splitActiveHotbarSlotToTarget(client, false);
                }
            }

            if (client.currentScreen != null) {
                clickQueue.clear();
            } else if (!clickQueue.isEmpty() && client.player != null && client.interactionManager != null) {
                if (clickDelayTicks > 0) {
                    clickDelayTicks--;
                } else {
                    int[] act = clickQueue.remove(0);
                    client.interactionManager.clickSlot(client.player.playerScreenHandler.syncId, act[0], act[1], SlotActionType.PICKUP, client.player);
                    clickDelayTicks = 2;
                }
            }

            if (screenshotDelayTicks > 0) {
                screenshotDelayTicks--;
            } else if (screenshotDelayTicks == 0) {
                screenshotDelayTicks = -1;
                if (client.getFramebuffer() != null) {
                    ScreenshotRecorder.saveScreenshot(client.runDirectory, client.getFramebuffer(), text -> {});
                }
            }

            if (autoSplitDelayTicks > 0) {
                autoSplitDelayTicks--;
            } else if (autoSplitDelayTicks == 0) {
                autoSplitDelayTicks = -1;
                if (client.player != null && splitEnabled) {
                    splitActiveHotbarSlotToTarget(client, true);
                }
            }
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(ClientCommandManager.literal("dv")
                    .executes(c -> { sendHelp(c.getSource()); return 1; })
                    .then(ClientCommandManager.literal("help").executes(c -> { sendHelp(c.getSource()); return 1; }))
                    .then(ClientCommandManager.literal("ss")
                            .then(ClientCommandManager.literal("on").executes(c -> {
                                autoScreenshot = true; saveSettings();
                                sendInfo(c.getSource(), "Auto SS: ON", Formatting.GREEN); return 1;
                            }))
                            .then(ClientCommandManager.literal("off").executes(c -> {
                                autoScreenshot = false; saveSettings();
                                sendInfo(c.getSource(), "Auto SS: OFF", Formatting.RED); return 1;
                            })))
                    .then(ClientCommandManager.literal("split")
                            .executes(c -> { splitActiveHotbarSlotToTarget(MinecraftClient.getInstance(), false); return 1; })
                            .then(ClientCommandManager.literal("on").executes(c -> {
                                splitEnabled = true; saveSettings();
                                sendInfo(c.getSource(), "Split: ON", Formatting.GREEN); return 1;
                            }))
                            .then(ClientCommandManager.literal("off").executes(c -> {
                                splitEnabled = false; saveSettings();
                                sendInfo(c.getSource(), "Split: OFF", Formatting.RED); return 1;
                            })))
                    .then(ClientCommandManager.literal("spilit")
                            .executes(c -> { splitActiveHotbarSlotToTarget(MinecraftClient.getInstance(), false); return 1; }))
                    .then(ClientCommandManager.literal("autosplit")
                            .then(ClientCommandManager.literal("on").executes(c -> {
                                autoSplitAfterSale = true; splitEnabled = true; saveSettings();
                                sendInfo(c.getSource(), "Auto-Split ba'd az har forosh: ON", Formatting.GREEN); return 1;
                            }))
                            .then(ClientCommandManager.literal("off").executes(c -> {
                                autoSplitAfterSale = false; saveSettings();
                                sendInfo(c.getSource(), "Auto-Split ba'd az har forosh: OFF", Formatting.RED); return 1;
                            })))
                    .then(ClientCommandManager.literal("count")
                            .then(ClientCommandManager.argument("amount", IntegerArgumentType.integer(1, 64))
                                    .executes(c -> {
                                        int amt = IntegerArgumentType.getInteger(c, "amount");
                                        defaultSplitCount = amt;
                                        if (!products.isEmpty()) {
                                            ProductEntry sel = getSelectedProduct();
                                            sel.count = amt;
                                            saveProducts();
                                            sendInfo(c.getSource(), "Tedad joda kardan baraye [" + sel.plainName + "] shod: " + amt, Formatting.GREEN);
                                        } else {
                                            sendInfo(c.getSource(), "Tedad pishfarz joda kardan shod: " + amt, Formatting.GREEN);
                                        }
                                        saveSettings();
                                        return 1;
                                    })))
                    .then(ClientCommandManager.literal("additem")
                            .executes(c -> {
                                String added = addMainHandProduct(MinecraftClient.getInstance(), defaultSplitCount);
                                if (added != null) sendInfo(c.getSource(), "Mahsool sabt shod: " + added + " (x" + defaultSplitCount + ") [ON]", Formatting.GREEN);
                                else sendInfo(c.getSource(), "Dastet khalie! Ye mahsool begir dastet.", Formatting.RED);
                                return 1;
                            })
                            .then(ClientCommandManager.argument("count", IntegerArgumentType.integer(1, 64))
                                    .executes(c -> {
                                        int cnt = IntegerArgumentType.getInteger(c, "count");
                                        String added = addMainHandProduct(MinecraftClient.getInstance(), cnt);
                                        if (added != null) sendInfo(c.getSource(), "Mahsool sabt shod: " + added + " (x" + cnt + ") [ON]", Formatting.GREEN);
                                        else sendInfo(c.getSource(), "Dastet khalie! Ye mahsool begir dastet.", Formatting.RED);
                                        return 1;
                                    })))
                    .then(ClientCommandManager.literal("list").executes(c -> { listProducts(c.getSource()); return 1; }))
                    .then(ClientCommandManager.literal("toggle")
                            .then(ClientCommandManager.argument("number", IntegerArgumentType.integer(1, 100))
                                    .executes(c -> {
                                        toggleProduct(c.getSource(), IntegerArgumentType.getInteger(c, "number"));
                                        return 1;
                                    })))
                    .then(ClientCommandManager.literal("item")
                            .then(ClientCommandManager.argument("number", IntegerArgumentType.integer(1, 100))
                                    .then(ClientCommandManager.literal("on").executes(c -> {
                                        setProductEnabled(c.getSource(), IntegerArgumentType.getInteger(c, "number"), true);
                                        return 1;
                                    }))
                                    .then(ClientCommandManager.literal("off").executes(c -> {
                                        setProductEnabled(c.getSource(), IntegerArgumentType.getInteger(c, "number"), false);
                                        return 1;
                                    }))))
                    .then(ClientCommandManager.literal("select")
                            .then(ClientCommandManager.argument("number", IntegerArgumentType.integer(1, 100))
                                    .executes(c -> {
                                        int idx = IntegerArgumentType.getInteger(c, "number") - 1;
                                        if (idx >= 0 && idx < products.size()) {
                                            selectedProductIndex = idx;
                                            ProductEntry sel = products.get(idx);
                                            defaultSplitCount = sel.count;
                                            saveSettings();
                                            sendInfo(c.getSource(), "Entekhab shod: " + sel.plainName + " (x" + sel.count + ") [" + (sel.enabled ? "ON" : "OFF") + "]", Formatting.GREEN);
                                        } else {
                                            sendInfo(c.getSource(), "Shomare mahsool eshtebah ast! /dv list ro bezan.", Formatting.RED);
                                        }
                                        return 1;
                                    })))
                    .then(ClientCommandManager.literal("delitem")
                            .then(ClientCommandManager.argument("number", IntegerArgumentType.integer(1, 100))
                                    .executes(c -> {
                                        int idx = IntegerArgumentType.getInteger(c, "number") - 1;
                                        if (idx >= 0 && idx < products.size()) {
                                            String removed = products.remove(idx).plainName;
                                            if (selectedProductIndex >= products.size()) selectedProductIndex = Math.max(0, products.size() - 1);
                                            saveProducts(); saveSettings();
                                            sendInfo(c.getSource(), "Hazf shod: " + removed, Formatting.YELLOW);
                                        } else {
                                            sendInfo(c.getSource(), "Shomare mahsool eshtebah ast!", Formatting.RED);
                                        }
                                        return 1;
                                    }))));
        });

        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (overlay) return;
            String plain = Formatting.strip(message.getString());
            if (plain != null && plain.startsWith("[Divar] ") && plain.contains(" just bought ")) {
                if (matchesEnabledProductInSale(plain)) {
                    if (autoScreenshot && screenshotDelayTicks < 0) screenshotDelayTicks = 3;
                    if (autoSplitAfterSale && splitEnabled && autoSplitDelayTicks < 0) autoSplitDelayTicks = 8;
                }
            }
        });
    }
// === END PART 1B ===
      static boolean matchesEnabledProductInSale(String plainMessage) {
        if (products.isEmpty()) return false;
        int boughtIdx = plainMessage.indexOf(" just bought ");
        if (boughtIdx < 0) return false;
        String tail = plainMessage.substring(boughtIdx + " just bought ".length());
        int forIdx = tail.lastIndexOf(" for ");
        if (forIdx > 0) tail = tail.substring(0, forIdx);
        String cleanTail = tail.trim().toLowerCase(Locale.ROOT);
        for (ProductEntry p : products) {
            if (p.enabled && cleanTail.contains(p.plainName.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    static ProductEntry getSelectedProduct() {
        if (products.isEmpty()) return new ProductEntry("Default", defaultSplitCount, true);
        if (selectedProductIndex < 0 || selectedProductIndex >= products.size()) selectedProductIndex = 0;
        return products.get(selectedProductIndex);
    }

    static String addMainHandProduct(MinecraftClient client, int count) {
        if (client == null || client.player == null) return null;
        ItemStack stack = client.player.getMainHandStack();
        if (stack == null || stack.isEmpty()) return null;
        String plain = Formatting.strip(stack.getName().getString());
        if (plain == null || plain.trim().isEmpty()) return null;
        plain = plain.trim();
        int cleanCount = Math.max(1, Math.min(64, count));
        defaultSplitCount = cleanCount;

        for (int i = 0; i < products.size(); i++) {
            if (products.get(i).plainName.equalsIgnoreCase(plain)) {
                products.set(i, new ProductEntry(plain, cleanCount, true));
                selectedProductIndex = i;
                saveProducts(); saveSettings();
                return plain;
            }
        }
        products.add(new ProductEntry(plain, cleanCount, true));
        selectedProductIndex = products.size() - 1;
        saveProducts(); saveSettings();
        return plain;
    }

    static void toggleProduct(FabricClientCommandSource source, int number) {
        int idx = number - 1;
        if (idx >= 0 && idx < products.size()) {
            ProductEntry p = products.get(idx);
            p.enabled = !p.enabled;
            saveProducts();
            sendInfo(source, number + ". " + p.plainName + " -> " + (p.enabled ? "ON" : "OFF"), p.enabled ? Formatting.GREEN : Formatting.RED);
        } else {
            sendInfo(source, "Shomare mahsool eshtebah ast! /dv list ro bezan.", Formatting.RED);
        }
    }

    static void setProductEnabled(FabricClientCommandSource source, int number, boolean state) {
        int idx = number - 1;
        if (idx >= 0 && idx < products.size()) {
            ProductEntry p = products.get(idx);
            p.enabled = state;
            saveProducts();
            sendInfo(source, number + ". " + p.plainName + " -> " + (state ? "ON" : "OFF"), state ? Formatting.GREEN : Formatting.RED);
        } else {
            sendInfo(source, "Shomare mahsool eshtebah ast! /dv list ro bezan.", Formatting.RED);
        }
    }

    static int getTargetSplitCount(ItemStack sample) {
        if (sample != null && !sample.isEmpty()) {
            String stripped = Formatting.strip(sample.getName().getString());
            if (stripped != null) {
                String itemName = stripped.trim().toLowerCase(Locale.ROOT);
                for (ProductEntry p : products) {
                    if (itemName.contains(p.plainName.toLowerCase(Locale.ROOT))) {
                        return Math.max(1, Math.min(64, p.count));
                    }
                }
            }
        }
        return products.isEmpty() ? defaultSplitCount : getSelectedProduct().count;
    }

    static void splitActiveHotbarSlotToTarget(MinecraftClient client, boolean silent) {
        if (client == null || client.player == null || client.interactionManager == null) return;
        if (!splitEnabled) {
            if (!silent) {
                client.player.sendMessage(Text.literal("[DV] ").formatted(Formatting.RED, Formatting.BOLD)
                        .append(Text.literal("Split khamoosh ast! (/dv split on)").formatted(Formatting.WHITE)), false);
            }
            return;
        }
        if (client.currentScreen != null || !clickQueue.isEmpty()) return;
        int hotbarIdx = client.player.getInventory().getSelectedSlot();
        if (hotbarIdx < 0 || hotbarIdx > 8) return;
        int targetSlot = 36 + hotbarIdx;
        ItemStack current = client.player.getInventory().getStack(hotbarIdx);

        if (!current.isEmpty()) {
            int desired = getTargetSplitCount(current);
            int goal = Math.min(desired, current.getMaxCount());
            int count = current.getCount();
            if (count == goal) return;
            if (count > goal) {
                int destSlot = findMergeOrEmptySlot(client, current, targetSlot, count - goal);
                if (destSlot == -1) {
                    if (!silent) {
                        client.player.sendMessage(Text.literal("[DV] ").formatted(Formatting.YELLOW, Formatting.BOLD)
                                .append(Text.literal("Jaye khali dar inventory baraye baghie nist.").formatted(Formatting.WHITE)), false);
                    }
                    return;
                }
                clickQueue.add(new int[]{targetSlot, 0});
                for (int i = 0; i < goal; i++) clickQueue.add(new int[]{targetSlot, 1});
                clickQueue.add(new int[]{destSlot, 0});
                return;
            }
            int needed = goal - count;
            int srcSlot = findMatchingSourceSlot(client, current, targetSlot, needed);
            if (srcSlot == -1) {
                if (!silent) {
                    client.player.sendMessage(Text.literal("[DV] ").formatted(Formatting.YELLOW, Formatting.BOLD)
                            .append(Text.literal("Tedad kamtar az " + goal + " ta ast (" + count + ") - joda nashod.").formatted(Formatting.WHITE)), false);
                }
                return;
            }
            clickQueue.add(new int[]{srcSlot, 0});
            for (int i = 0; i < needed; i++) clickQueue.add(new int[]{targetSlot, 1});
            clickQueue.add(new int[]{srcSlot, 0});
            return;
        }

        int srcSlot = findPullSourceSlot(client, targetSlot);
        if (srcSlot == -1) {
            if (!silent) {
                client.player.sendMessage(Text.literal("[DV] ").formatted(Formatting.YELLOW, Formatting.BOLD)
                        .append(Text.literal("Tedad kafi baraye joda kardan dar inventory nist.").formatted(Formatting.WHITE)), false);
            }
            return;
        }
        ItemStack srcStack = client.player.playerScreenHandler.getSlot(srcSlot).getStack();
        int goal = Math.min(getTargetSplitCount(srcStack), srcStack.getMaxCount());
        if (srcStack.getCount() < goal) return;
        clickQueue.add(new int[]{srcSlot, 0});
        if (srcStack.getCount() == goal) {
            clickQueue.add(new int[]{targetSlot, 0});
        } else {
            for (int i = 0; i < goal; i++) clickQueue.add(new int[]{targetSlot, 1});
            clickQueue.add(new int[]{srcSlot, 0});
        }
    }

    static int findMergeOrEmptySlot(MinecraftClient client, ItemStack stack, int excludeSlot, int rem) {
        for (int s = 9; s <= 35; s++) {
            ItemStack st = client.player.playerScreenHandler.getSlot(s).getStack();
            if (!st.isEmpty() && ItemStack.areItemsAndComponentsEqual(st, stack) && st.getCount() + rem <= st.getMaxCount()) return s;
        }
        for (int s = 9; s <= 35; s++) {
            if (client.player.playerScreenHandler.getSlot(s).getStack().isEmpty()) return s;
        }
        for (int s = 36; s <= 44; s++) {
            if (s != excludeSlot && client.player.playerScreenHandler.getSlot(s).getStack().isEmpty()) return s;
        }
        return -1;
    }

    static int findMatchingSourceSlot(MinecraftClient client, ItemStack target, int excludeSlot, int minNeeded) {
        for (int s = 9; s <= 35; s++) {
            ItemStack st = client.player.playerScreenHandler.getSlot(s).getStack();
            if (!st.isEmpty() && ItemStack.areItemsAndComponentsEqual(st, target) && st.getCount() >= minNeeded) return s;
        }
        for (int s = 36; s <= 44; s++) {
            if (s == excludeSlot) continue;
            ItemStack st = client.player.playerScreenHandler.getSlot(s).getStack();
            if (!st.isEmpty() && ItemStack.areItemsAndComponentsEqual(st, target) && st.getCount() >= minNeeded) return s;
        }
        return -1;
    }

    static int findPullSourceSlot(MinecraftClient client, int excludeSlot) {
        if (!products.isEmpty()) {
            ProductEntry active = getSelectedProduct();
            if (active.enabled) {
                String activeName = active.plainName.toLowerCase(Locale.ROOT);
                for (int s = 9; s <= 35; s++) {
                    ItemStack st = client.player.playerScreenHandler.getSlot(s).getStack();
                    String n = Formatting.strip(st.getName().getString());
                    if (!st.isEmpty() && n != null && n.toLowerCase(Locale.ROOT).contains(activeName) && st.getCount() >= getTargetSplitCount(st)) return s;
                }
            }
            for (int s = 9; s <= 35; s++) {
                ItemStack st = client.player.playerScreenHandler.getSlot(s).getStack();
                String n = Formatting.strip(st.getName().getString());
                if (!st.isEmpty() && n != null && matchesEnabledProduct(n) && st.getCount() >= getTargetSplitCount(st)) return s;
            }
        }
        for (int s = 9; s <= 35; s++) {
            ItemStack st = client.player.playerScreenHandler.getSlot(s).getStack();
            if (!st.isEmpty() && st.getCount() >= getTargetSplitCount(st)) return s;
        }
        for (int s = 36; s <= 44; s++) {
            if (s == excludeSlot) continue;
            ItemStack st = client.player.playerScreenHandler.getSlot(s).getStack();
            if (!st.isEmpty() && st.getCount() >= getTargetSplitCount(st)) return s;
        }
        return -1;
    }

    static boolean matchesEnabledProduct(String itemName) {
        String low = itemName.toLowerCase(Locale.ROOT);
        for (ProductEntry p : products) {
            if (p.enabled && low.contains(p.plainName.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    static void sendInfo(FabricClientCommandSource source, String text, Formatting color) {
        source.sendFeedback(Text.literal("[DV] ").formatted(color, Formatting.BOLD).append(Text.literal(text).formatted(Formatting.WHITE)));
    }

    static void sendHelp(FabricClientCommandSource source) {
        String activeProd = products.isEmpty() ? ("Default (x" + defaultSplitCount + ")") : (getSelectedProduct().plainName + " (x" + getSelectedProduct().count + ")");
        sendInfo(source, "AutoSS: " + (autoScreenshot ? "ON" : "OFF") + " | Split: " + (splitEnabled ? "ON" : "OFF") + " | AutoSplit: " + (autoSplitAfterSale ? "ON" : "OFF"), Formatting.GREEN);
        sendInfo(source, "Mahsool Fa'al: " + activeProd + " | Kelid: H", Formatting.AQUA);
        sendInfo(source, "/dv ss on|off - /dv split [on|off] - /dv autosplit on|off", Formatting.GRAY);
        sendInfo(source, "/dv additem [tedad] - /dv count [tedad] - /dv list", Formatting.GRAY);
        sendInfo(source, "/dv toggle [num] - /dv item [num] on|off - /dv select [num] - /dv delitem [num]", Formatting.GRAY);
    }

    static void listProducts(FabricClientCommandSource source) {
        if (products.isEmpty()) {
            sendInfo(source, "Hich mahsooli sabt nashode. Item ro begir dastet va bezan: /dv additem [tedad]", Formatting.YELLOW);
            return;
        }
        sendInfo(source, "Liste Mahsoolat (AutoSS faghat baraye [ON] ha kar mikonad):", Formatting.GREEN);
        for (int i = 0; i < products.size(); i++) {
            ProductEntry p = products.get(i);
            String star = (i == selectedProductIndex) ? " ★" : "";
            Text line = Text.literal("[DV] ").formatted(Formatting.AQUA, Formatting.BOLD)
                    .append(Text.literal((i + 1) + ". " + p.plainName + " -> x" + p.count + " ").formatted(Formatting.WHITE))
                    .append(Text.literal(p.enabled ? "[ON]" : "[OFF]").formatted(p.enabled ? Formatting.GREEN : Formatting.RED, Formatting.BOLD))
                    .append(Text.literal(star).formatted(Formatting.YELLOW));
            source.sendFeedback(line);
        }
    }

    static void loadProducts() {
        products.clear();
        try {
            if (Files.exists(PRODUCTS_FILE)) {
                for (String line : Files.readAllLines(PRODUCTS_FILE, StandardCharsets.UTF_8)) {
                    String[] parts = line.split("\\|\\|\\|", 3);
                    if (parts.length == 3) {
                        products.add(new ProductEntry(parts[0], Integer.parseInt(parts[1]), Boolean.parseBoolean(parts[2])));
                    } else if (parts.length == 2) {
                        products.add(new ProductEntry(parts[0], Integer.parseInt(parts[1]), true));
                    }
                }
            }
        } catch (Exception ignored) {}
        if (selectedProductIndex >= products.size()) selectedProductIndex = 0;
    }

    static void saveProducts() {
        try {
            List<String> lines = new ArrayList<>();
            for (ProductEntry p : products) lines.add(p.plainName + "|||" + p.count + "|||" + p.enabled);
            Files.write(PRODUCTS_FILE, lines, StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
    }

    static void loadSettings() {
        try {
            if (Files.exists(SETTINGS_FILE)) {
                Properties p = new Properties();
                try (InputStream in = Files.newInputStream(SETTINGS_FILE)) { p.load(in); }
                autoScreenshot = Boolean.parseBoolean(p.getProperty("autoScreenshot", "true"));
                splitEnabled = Boolean.parseBoolean(p.getProperty("splitEnabled", "true"));
                autoSplitAfterSale = Boolean.parseBoolean(p.getProperty("autoSplitAfterSale", "false"));
                defaultSplitCount = Integer.parseInt(p.getProperty("defaultSplitCount", "4"));
                selectedProductIndex = Integer.parseInt(p.getProperty("selectedProductIndex", "0"));
            }
        } catch (Exception ignored) {}
    }

    static void saveSettings() {
        try {
            Properties p = new Properties();
            p.setProperty("autoScreenshot", Boolean.toString(autoScreenshot));
            p.setProperty("splitEnabled", Boolean.toString(splitEnabled));
            p.setProperty("autoSplitAfterSale", Boolean.toString(autoSplitAfterSale));
            p.setProperty("defaultSplitCount", Integer.toString(defaultSplitCount));
            p.setProperty("selectedProductIndex", Integer.toString(selectedProductIndex));
            try (OutputStream out = Files.newOutputStream(SETTINGS_FILE)) { p.store(out, "DivarLite"); }
        } catch (Exception ignored) {}
    }
}
// === END PART 1C (FINAL) ===
