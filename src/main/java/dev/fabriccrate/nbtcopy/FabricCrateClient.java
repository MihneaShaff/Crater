package dev.fabriccrate.nbtcopy;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.serialization.DynamicOps;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.component.ComponentChanges;
import net.minecraft.component.ComponentType;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ContainerComponent;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringNbtReader;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.registry.RegistryOps;
import net.minecraft.registry.Registries;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.world.GameMode;
import org.lwjgl.glfw.GLFW;

import dev.fabriccrate.nbtcopy.mixin.HandledScreenAccessor;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class FabricCrateClient implements ClientModInitializer {
    private static final String MOD_PREFIX = "[NBT Copy] ";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Map<String, CopyPayload> PRESETS = new LinkedHashMap<>();
    private static final String[] SOFT_ITEM_TYPES = {
            "Greatsword",
            "Dagger",
            "Spear",
            "Staff",
            "Hammer"
    };

    private static KeyBinding copyNbtKey;
    private static CopyPayload lastCopy;
    private static RenameConfig renameConfig;
    private static MassRenameJob massRenameJob;

    @Override
    public void onInitializeClient() {
        copyNbtKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.fabriccrate.copy_hovered_nbt",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_N,
                "category.fabriccrate"
        ));

        renameConfig = RenameConfig.load();
        registerCommands();

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (copyNbtKey.wasPressed()) {
                copySelectedItem(client, true);
            }

            if (massRenameJob != null) {
                massRenameJob.tick(client);
                if (massRenameJob.isDone()) {
                    massRenameJob = null;
                }
            }
        });
    }

    public static boolean handleScreenCopyKey(int keyCode, int scanCode) {
        if (copyNbtKey != null && copyNbtKey.matchesKey(keyCode, scanCode)) {
            copySelectedItem(MinecraftClient.getInstance(), true);
            return true;
        }
        return false;
    }

    private static void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(
                ClientCommandManager.literal("crater")
                        .executes(context -> {
                            showHelp(MinecraftClient.getInstance());
                            return 1;
                        })
                        .then(ClientCommandManager.literal("help")
                                .executes(context -> {
                                    showHelp(MinecraftClient.getInstance());
                                    return 1;
                                }))
                        .then(ClientCommandManager.literal("copy")
                                .executes(context -> {
                                    copySelectedItem(MinecraftClient.getInstance(), false);
                                    return 1;
                                })
                                .then(ClientCommandManager.literal("shulker")
                                        .executes(context -> {
                                            copyFromShulkerToInventory(MinecraftClient.getInstance(), Optional.empty());
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("copyshulker")
                                .executes(context -> {
                                    copyFromShulkerToInventory(MinecraftClient.getInstance(), Optional.empty());
                                    return 1;
                                }))
                        .then(ClientCommandManager.literal("presetshulker")
                                .then(ClientCommandManager.argument("format", StringArgumentType.greedyString())
                                        .executes(context -> {
                                            copyFromShulkerToInventory(MinecraftClient.getInstance(), Optional.of(StringArgumentType.getString(context, "format")));
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("paste")
                                .executes(context -> {
                                    pasteSelectedItem(MinecraftClient.getInstance(), "clipboard");
                                    return 1;
                                })
                                .then(ClientCommandManager.argument("source", StringArgumentType.word())
                                        .executes(context -> {
                                            pasteSelectedItem(MinecraftClient.getInstance(), StringArgumentType.getString(context, "source"));
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("save")
                                .then(ClientCommandManager.argument("name", StringArgumentType.word())
                                        .executes(context -> {
                                            savePreset(MinecraftClient.getInstance(), StringArgumentType.getString(context, "name"));
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("nbt")
                                .executes(context -> {
                                    showFullNbt(MinecraftClient.getInstance());
                                    return 1;
                                }))
                        .then(ClientCommandManager.literal("massrename")
                                .then(ClientCommandManager.argument("format", StringArgumentType.greedyString())
                                        .executes(context -> {
                                            startMassRename(MinecraftClient.getInstance(), StringArgumentType.getString(context, "format"));
                                            return 1;
                                        })))
        ));
    }

    private static void savePreset(MinecraftClient client, String name) {
        if (lastCopy == null) {
            feedback(client, "Nothing copied yet. Use /crater copy or the keybind first.", Formatting.YELLOW);
            return;
        }
        PRESETS.put(name, lastCopy);
        feedback(client, "Saved preset '" + name + "'.", Formatting.GREEN);
    }

    private static void showHelp(MinecraftClient client) {
        feedback(client, "Commands: /crater copy, paste [clipboard|preset|name], save <name>, nbt, massrename <format>", Formatting.AQUA);
        feedback(client, "Shulker copy: /crater copy shulker, copyshulker, presetshulker <format>.", Formatting.AQUA);
        feedback(client, "Press N while hovering an item in creative/chests/shulkers to copy selected item data.", Formatting.AQUA);
        feedback(client, "Mass rename example: /crater massrename {#hex}Crate Item $1", Formatting.AQUA);
        feedback(client, "Mass rename config: " + RenameConfig.path(), Formatting.GRAY);
    }

    private static void copySelectedItem(MinecraftClient client, boolean fromKeybind) {
        Optional<TargetItem> target = findTargetItem(client);
        if (target.isEmpty()) {
            feedback(client, "No item under the cursor or in your hand.", Formatting.YELLOW);
            return;
        }

        ItemStack stack = target.get().stack();
        CopyPayload payload = CopyPayload.from(stack, registryOps(client));
        if (payload.isEmpty()) {
            feedback(client, "That item has none of the selected data types to copy.", Formatting.YELLOW);
            return;
        }

        lastCopy = payload;
        setClipboard(client, payload.snbt());
        feedback(client, (fromKeybind ? "Key copied" : "Copied") + " selected item data to clipboard.", Formatting.GREEN);
    }

    private static void pasteSelectedItem(MinecraftClient client, String source) {
        Optional<TargetItem> target = findTargetItem(client);
        if (target.isEmpty()) {
            feedback(client, "No target item under the cursor or in your hand.", Formatting.YELLOW);
            return;
        }

        Optional<CopyPayload> payload = resolvePayload(client, source);
        if (payload.isEmpty()) {
            return;
        }

        if (client.interactionManager == null || client.interactionManager.getCurrentGameMode() != GameMode.CREATIVE) {
            feedback(client, "Pasting item data requires creative mode; servers control survival inventories.", Formatting.RED);
            return;
        }

        TargetItem targetItem = target.get();
        ItemStack edited = targetItem.stack().copy();
        edited.applyChanges(payload.get().changes());

        if (targetItem.slot() != null) {
            targetItem.slot().setStack(edited);
            client.interactionManager.clickCreativeStack(edited, targetItem.slot().id);
        } else if (client.player != null) {
            int selectedSlot = client.player.getInventory().getSelectedSlot();
            client.player.getInventory().setStack(selectedSlot, edited);
            client.interactionManager.clickCreativeStack(edited, 36 + selectedSlot);
        }

        feedback(client, "Pasted selected item data.", Formatting.GREEN);
    }

    private static void copyFromShulkerToInventory(MinecraftClient client, Optional<String> renameFormat) {
        if (client.player == null || client.interactionManager == null) {
            return;
        }
        if (client.interactionManager.getCurrentGameMode() != GameMode.CREATIVE) {
            feedback(client, "Copying shulker data into inventory requires creative mode.", Formatting.RED);
            return;
        }
        if (renameFormat.isPresent() && massRenameJob != null) {
            feedback(client, "A mass rename is already running.", Formatting.YELLOW);
            return;
        }

        List<ItemStack> shulkerStacks = findReadableShulkerContents(client);
        if (shulkerStacks.isEmpty()) {
            feedback(client, "No readable shulker contents found. Hover a shulker item or look at an opened/synced shulker.", Formatting.YELLOW);
            return;
        }

        Map<Identifier, CopyPayload> templates = new LinkedHashMap<>();
        DynamicOps<NbtElement> ops = registryOps(client);
        for (ItemStack shulkerStack : shulkerStacks) {
            if (shulkerStack.isEmpty()) {
                continue;
            }
            CopyPayload payload = CopyPayload.from(shulkerStack, ops);
            if (!payload.isEmpty()) {
                templates.putIfAbsent(Registries.ITEM.getId(shulkerStack.getItem()), payload);
            }
        }

        if (templates.isEmpty()) {
            feedback(client, "The shulker has no copyable item data.", Formatting.YELLOW);
            return;
        }

        int changed = 0;
        List<Integer> changedSlots = new ArrayList<>();
        Map<Integer, String> renameLabels = new LinkedHashMap<>();
        for (int inventorySlot = 0; inventorySlot < 36; inventorySlot++) {
            ItemStack original = client.player.getInventory().getStack(inventorySlot);
            if (original.isEmpty() || isShulkerBox(original)) {
                continue;
            }

            CopyPayload payload = templates.get(Registries.ITEM.getId(original.getItem()));
            if (payload == null) {
                continue;
            }

            ItemStack edited = original.copy();
            edited.applyChanges(payload.changes());
            restoreTextureComponents(original, edited);
            ensureCopiedLore(payload, edited);
            client.player.getInventory().setStack(inventorySlot, edited);
            client.interactionManager.clickCreativeStack(edited, handlerSlotForInventorySlot(inventorySlot));
            changedSlots.add(inventorySlot);
            renameLabels.put(inventorySlot, labelForStack(original));
            changed++;
        }

        feedback(client, "Copied shulker data into " + changed + " matching inventory item(s).", changed > 0 ? Formatting.GREEN : Formatting.YELLOW);
        if (changed > 0 && renameFormat.isPresent()) {
            massRenameJob = new MassRenameJob(renameFormat.get(), changedSlots, Math.max(1, renameConfig.cooldownTicks()), renameLabels);
            feedback(client, "Started preset shulker rename for " + changedSlots.size() + " copied item(s).", Formatting.GREEN);
        }
    }

    private static List<ItemStack> findReadableShulkerContents(MinecraftClient client) {
        Optional<TargetItem> target = findTargetItem(client);
        if (target.isPresent() && isShulkerBox(target.get().stack())) {
            ContainerComponent container = target.get().stack().get(DataComponentTypes.CONTAINER);
            if (container != null) {
                return container.streamNonEmpty().map(ItemStack::copy).toList();
            }
        }

        if (client.world != null && client.crosshairTarget instanceof BlockHitResult blockHit
                && blockHit.getType() == HitResult.Type.BLOCK) {
            BlockEntity blockEntity = client.world.getBlockEntity(blockHit.getBlockPos());
            if (blockEntity instanceof ShulkerBoxBlockEntity shulkerBox) {
                List<ItemStack> stacks = new ArrayList<>();
                for (int slot = 0; slot < shulkerBox.size(); slot++) {
                    ItemStack stack = shulkerBox.getStack(slot);
                    if (!stack.isEmpty()) {
                        stacks.add(stack.copy());
                    }
                }
                return stacks;
            }
        }

        return List.of();
    }

    private static boolean isShulkerBox(ItemStack stack) {
        return stack.getItem() instanceof BlockItem blockItem && blockItem.getBlock() instanceof ShulkerBoxBlock;
    }

    private static void restoreTextureComponents(ItemStack original, ItemStack edited) {
        restoreComponent(original, edited, DataComponentTypes.CUSTOM_MODEL_DATA);
        restoreComponent(original, edited, DataComponentTypes.ITEM_MODEL);
        restoreComponent(original, edited, DataComponentTypes.PROFILE);
    }

    private static <T> void restoreComponent(ItemStack original, ItemStack edited, ComponentType<T> type) {
        T value = original.get(type);
        if (value != null) {
            edited.set(type, value);
        }
    }

    private static void ensureCopiedLore(CopyPayload payload, ItemStack edited) {
        payload.copyComponentTo(edited, DataComponentTypes.LORE);
        payload.copyComponentTo(edited, DataComponentTypes.CUSTOM_NAME);
        payload.copyComponentTo(edited, DataComponentTypes.ITEM_NAME);
        payload.copyComponentTo(edited, DataComponentTypes.TOOLTIP_DISPLAY);
    }

    private static Optional<CopyPayload> resolvePayload(MinecraftClient client, String source) {
        if (source.equalsIgnoreCase("clipboard")) {
            String clipboard = client.keyboard.getClipboard();
            Optional<CopyPayload> parsed = CopyPayload.parse(clipboard, registryOps(client));
            if (parsed.isEmpty()) {
                feedback(client, "Clipboard does not contain Fabric Crate item data.", Formatting.RED);
            }
            return parsed;
        }

        if (source.equalsIgnoreCase("preset")) {
            if (lastCopy == null) {
                feedback(client, "No active preset. Use /crater copy or /crater save <name> first.", Formatting.YELLOW);
                return Optional.empty();
            }
            return Optional.of(lastCopy);
        }

        CopyPayload named = PRESETS.get(source);
        if (named == null) {
            feedback(client, "Unknown preset '" + source + "'.", Formatting.RED);
            return Optional.empty();
        }
        return Optional.of(named);
    }

    private static void showFullNbt(MinecraftClient client) {
        Optional<TargetItem> target = findTargetItem(client);
        if (target.isEmpty()) {
            feedback(client, "No item under the cursor or in your hand.", Formatting.YELLOW);
            return;
        }

        DynamicOps<NbtElement> ops = registryOps(client);
        String snbt = ItemStack.CODEC.encodeStart(ops, target.get().stack())
                .result()
                .map(Object::toString)
                .orElse(target.get().stack().toString());

        Text text = Text.literal(MOD_PREFIX)
                .formatted(Formatting.GRAY)
                .append(Text.literal(snbt)
                        .formatted(Formatting.AQUA)
                        .styled(style -> style.withClickEvent(new ClickEvent.CopyToClipboard(snbt))));
        if (client.player != null) {
            client.player.sendMessage(text, false);
        }
    }

    private static Optional<TargetItem> findTargetItem(MinecraftClient client) {
        if (client.player == null) {
            return Optional.empty();
        }

        if (client.currentScreen instanceof HandledScreen<?> handledScreen) {
            Slot slot = ((HandledScreenAccessor) handledScreen).fabriccrate$getFocusedSlot();
            if (slot != null && slot.hasStack()) {
                return Optional.of(new TargetItem(slot.getStack(), slot));
            }
        }

        ItemStack handStack = client.player.getMainHandStack();
        if (!handStack.isEmpty()) {
            return Optional.of(new TargetItem(handStack, null));
        }

        return Optional.empty();
    }

    private static RegistryOps<NbtElement> registryOps(MinecraftClient client) {
        if (client.world != null) {
            return client.world.getRegistryManager().getOps(NbtOps.INSTANCE);
        }
        return RegistryOps.of(NbtOps.INSTANCE, net.minecraft.registry.DynamicRegistryManager.EMPTY);
    }

    private static void setClipboard(MinecraftClient client, String value) {
        client.keyboard.setClipboard(value);
    }

    private static void startMassRename(MinecraftClient client, String renameFormat) {
        if (client.player == null || client.interactionManager == null) {
            return;
        }
        if (renameFormat.isBlank()) {
            feedback(client, "Usage: /crater massrename <format>", Formatting.YELLOW);
            return;
        }
        if (massRenameJob != null) {
            feedback(client, "A mass rename is already running.", Formatting.YELLOW);
            return;
        }
        if (client.currentScreen != null) {
            client.setScreen(null);
        }

        List<Integer> slots = new ArrayList<>();
        for (int inventorySlot = 0; inventorySlot < 36; inventorySlot++) {
            if (!client.player.getInventory().getStack(inventorySlot).isEmpty()) {
                slots.add(inventorySlot);
            }
        }

        if (slots.isEmpty()) {
            feedback(client, "Your inventory has no items to rename.", Formatting.YELLOW);
            return;
        }

        massRenameJob = new MassRenameJob(renameFormat, slots, Math.max(1, renameConfig.cooldownTicks()), Map.of());
        feedback(client, "Started mass rename for " + slots.size() + " item stack(s).", Formatting.GREEN);
    }

    private static void feedback(MinecraftClient client, String message, Formatting color) {
        if (client.player != null) {
            client.player.sendMessage(Text.literal(MOD_PREFIX + message).formatted(color), false);
        }
    }

    private static void setSelectedHotbarSlot(MinecraftClient client, int slot) {
        if (client.player == null || client.getNetworkHandler() == null) {
            return;
        }
        client.player.getInventory().setSelectedSlot(slot);
        client.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(slot));
    }

    private static int handlerSlotForInventorySlot(int inventorySlot) {
        return inventorySlot < 9 ? 36 + inventorySlot : inventorySlot;
    }

    private static String itemMaterial(ItemStack stack) {
        return Registries.ITEM.getId(stack.getItem()).getPath();
    }

    private static String labelForStack(ItemStack stack) {
        String itemName = stack.getName().getString();
        for (String softType : SOFT_ITEM_TYPES) {
            if (containsIgnoreCase(itemName, softType)) {
                return softType;
            }
        }
        return renameConfig.labelFor(itemMaterial(stack));
    }

    private static boolean containsIgnoreCase(String value, String needle) {
        int max = value.length() - needle.length();
        for (int i = 0; i <= max; i++) {
            if (value.regionMatches(true, i, needle, 0, needle.length())) {
                return true;
            }
        }
        return false;
    }

    private static String labelForMaterial(String material) {
        return prettifyMaterial(stripKnownMaterialPrefix(material));
    }

    private static String stripKnownMaterialPrefix(String material) {
        for (String prefix : RenameConfig.MATERIAL_PREFIXES) {
            String fullPrefix = prefix + "_";
            if (material.startsWith(fullPrefix) && material.length() > fullPrefix.length()) {
                return material.substring(fullPrefix.length());
            }
        }
        return material;
    }

    private static String prettifyMaterial(String material) {
        String[] words = material.split("_");
        StringBuilder result = new StringBuilder();
        for (String word : words) {
            if (word.isBlank()) {
                continue;
            }
            if (!result.isEmpty()) {
                result.append(' ');
            }
            result.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return result.toString();
    }

    private record TargetItem(ItemStack stack, Slot slot) {
    }

    private static final class MassRenameJob {
        private final String renameFormat;
        private final List<Integer> slots;
        private final Map<Integer, String> labelOverrides;
        private final int cooldownTicks;
        private final int originalSelectedSlot;
        private int cursor;
        private int waitTicks;
        private int activeInventorySlot = -1;
        private boolean done;

        private MassRenameJob(String renameFormat, List<Integer> slots, int cooldownTicks, Map<Integer, String> labelOverrides) {
            this.renameFormat = renameFormat;
            this.slots = slots;
            this.labelOverrides = labelOverrides;
            this.cooldownTicks = cooldownTicks;
            MinecraftClient client = MinecraftClient.getInstance();
            this.originalSelectedSlot = client.player == null ? 0 : client.player.getInventory().getSelectedSlot();
        }

        private void tick(MinecraftClient client) {
            if (done || client.player == null || client.interactionManager == null || client.getNetworkHandler() == null) {
                done = true;
                return;
            }
            if (waitTicks > 0) {
                waitTicks--;
                return;
            }

            if (activeInventorySlot >= 0) {
                if (activeInventorySlot != 0) {
                    swapWithFirstHotbarSlot(client, activeInventorySlot);
                }
                activeInventorySlot = -1;
                waitTicks = 2;
                return;
            }

            while (cursor < slots.size()) {
                int inventorySlot = slots.get(cursor++);
                ItemStack stack = client.player.getInventory().getStack(inventorySlot);
                if (stack.isEmpty()) {
                    continue;
                }

                setSelectedHotbarSlot(client, 0);
                if (inventorySlot != 0) {
                    swapWithFirstHotbarSlot(client, inventorySlot);
                }

                String suffix = labelOverrides.getOrDefault(inventorySlot, labelForStack(stack));
                String finalName = renameFormat.contains("$1") ? renameFormat.replace("$1", suffix) : renameFormat + " " + suffix;
                client.getNetworkHandler().sendChatCommand("itemname " + finalName);

                activeInventorySlot = inventorySlot;
                waitTicks = cooldownTicks;
                return;
            }

            setSelectedHotbarSlot(client, originalSelectedSlot);
            feedback(client, "Mass rename finished.", Formatting.GREEN);
            done = true;
        }

        private boolean isDone() {
            return done;
        }

        private static void swapWithFirstHotbarSlot(MinecraftClient client, int inventorySlot) {
            client.interactionManager.clickSlot(
                    client.player.currentScreenHandler.syncId,
                    handlerSlotForInventorySlot(inventorySlot),
                    0,
                    SlotActionType.SWAP,
                    client.player
            );
        }
    }

    private record RenameConfig(int cooldownTicks, Map<String, String> labels) {
        private static final String[] MATERIAL_PREFIXES = {
                "netherite",
                "diamond",
                "iron",
                "golden",
                "gold",
                "copper",
                "stone",
                "wooden",
                "leather",
                "chainmail",
                "turtle"
        };

        private static Path path() {
            return FabricLoader.getInstance().getConfigDir().resolve("fabriccrate-massrename.json");
        }

        private static RenameConfig load() {
            Path path = path();
            RenameConfig defaults = defaults();
            if (Files.notExists(path)) {
                defaults.save(path);
                return defaults;
            }

            try (Reader reader = Files.newBufferedReader(path)) {
                JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
                int cooldownTicks = root.has("cooldownTicks") ? root.get("cooldownTicks").getAsInt() : defaults.cooldownTicks();
                Map<String, String> labels = new LinkedHashMap<>(defaults.labels());
                if (root.has("labels") && root.get("labels").isJsonObject()) {
                    for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("labels").entrySet()) {
                        labels.put(entry.getKey(), entry.getValue().getAsString());
                    }
                }
                RenameConfig config = new RenameConfig(cooldownTicks, labels);
                config.save(path);
                return config;
            } catch (Exception ignored) {
                defaults.save(path);
                return defaults;
            }
        }

        private String labelFor(String material) {
            return labels.getOrDefault(material, labelForMaterial(material));
        }

        private void save(Path path) {
            try {
                Files.createDirectories(path.getParent());
                JsonObject root = new JsonObject();
                root.addProperty("cooldownTicks", cooldownTicks);
                JsonObject labelsObject = new JsonObject();
                labels.forEach(labelsObject::addProperty);
                root.add("labels", labelsObject);
                try (Writer writer = Files.newBufferedWriter(path)) {
                    GSON.toJson(root, writer);
                }
            } catch (IOException ignored) {
            }
        }

        private static RenameConfig defaults() {
            Map<String, String> labels = new LinkedHashMap<>();
            for (Identifier id : Registries.ITEM.getIds()) {
                if ("minecraft".equals(id.getNamespace())) {
                    String material = id.getPath();
                    labels.put(material, labelForMaterial(material));
                }
            }
            return new RenameConfig(30, labels);
        }
    }

    private record CopyPayload(ComponentChanges changes, String snbt) {
        private static final ComponentType<?>[] COPIED_COMPONENTS = {
                DataComponentTypes.CUSTOM_DATA,
                DataComponentTypes.MAX_DAMAGE,
                DataComponentTypes.DAMAGE,
                DataComponentTypes.UNBREAKABLE,
                DataComponentTypes.CUSTOM_NAME,
                DataComponentTypes.ITEM_NAME,
                DataComponentTypes.LORE,
                DataComponentTypes.ENCHANTMENTS,
                DataComponentTypes.STORED_ENCHANTMENTS,
                DataComponentTypes.ATTRIBUTE_MODIFIERS,
                DataComponentTypes.TOOLTIP_DISPLAY,
                DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE
        };

        static CopyPayload from(ItemStack stack, DynamicOps<NbtElement> ops) {
            ComponentChanges.Builder builder = ComponentChanges.builder();
            for (ComponentType<?> type : COPIED_COMPONENTS) {
                addIfPresent(builder, stack, type);
            }

            ComponentChanges changes = builder.build();
            String snbt = ComponentChanges.CODEC.encodeStart(ops, changes)
                    .result()
                    .map(Object::toString)
                    .orElse("{}");
            return new CopyPayload(changes, snbt);
        }

        static Optional<CopyPayload> parse(String snbt, DynamicOps<NbtElement> ops) {
            try {
                NbtElement element = StringNbtReader.fromOps(ops).read(snbt);
                return ComponentChanges.CODEC.parse(ops, element)
                        .result()
                        .map(changes -> new CopyPayload(changes, snbt));
            } catch (CommandSyntaxException ignored) {
                return Optional.empty();
            }
        }

        boolean isEmpty() {
            return changes.equals(ComponentChanges.EMPTY);
        }

        private <T> void copyComponentTo(ItemStack stack, ComponentType<T> type) {
            Optional<? extends T> value = changes.get(type);
            value.ifPresent(component -> stack.set(type, component));
        }

        private static <T> void addIfPresent(ComponentChanges.Builder builder, ItemStack stack, ComponentType<T> type) {
            T value = stack.get(type);
            if (value != null) {
                builder.add(type, value);
            }
        }
    }
}
