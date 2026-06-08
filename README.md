# Fabric Crate NBT Copier

Client-side Fabric mod for Minecraft `1.21.8` that copies selected item data between items, including lore, enchantments, custom durability, and armor attributes.

## Install

Build output:

```text
build/libs/fabriccrate-1.0.0.jar
```

Put the jar in your Fabric `mods` folder with Fabric API installed.

## Commands

All commands are client-side and use `/crater`.

```text
/crater
/crater help
/crater copy
/crater paste
/crater paste clipboard
/crater paste preset
/crater paste <saved-name>
/crater save <name>
/crater nbt
/crater copy shulker
/crater copyshulker
/crater presetshulker <format>
/crater massrename <format>
```

`/crater copy` copies selected item data from the hovered inventory slot, or from your main hand if nothing is hovered.

`/crater paste` applies copied data to the hovered item, or your main hand fallback. Pasting requires creative mode because survival inventories are server-authoritative.

`/crater nbt` prints the hovered/held item data in chat. Click the chat message to copy it to your clipboard.

## Keybind

Default key:

```text
N
```

Press `N` while hovering an item in creative inventory, chests, shulkers, or other container screens to copy selected item data.

## Copied Data

The mod copies:

- custom data
- custom durability and max durability
- unbreakable
- custom name and item name
- lore
- enchantments and stored enchantments
- armor/item attribute modifiers
- tooltip display state
- enchantment glint override

It intentionally preserves inventory item texture/model identity during shulker copy by keeping:

- custom model data
- item model
- player head profile

## Shulker Copy

```text
/crater copyshulker
/crater copy shulker
```

Reads a hovered/held shulker item, or a placed shulker you are looking at if the client has readable contents. It matches shulker contents to your inventory by item id, such as `netherite_sword` to `netherite_sword`, and copies the selected item data onto matching inventory items.

This does not rename items.

## Preset Shulker

```text
/crater presetshulker {#hex}Crate Item $1
```

Works like `copyshulker`, then renames only the copied inventory items using CMI `/itemname`.

`$1` is replaced with a detected item type. The mod first checks the current inventory item name for:

- `Dagger`
- `Spear`
- `Staff`
- `Hammer`
- `Greatsword`

If none are found, it falls back to the configured Minecraft item label, such as:

```text
netherite_sword -> Sword
diamond_chestplate -> Chestplate
```

Example:

```text
/crater presetshulker {#hex}Crate Item $1
```

For a netherite sword, this sends:

```text
/itemname {#hex}Crate Item Sword
```

For an inventory item named with `Dagger`, this sends:

```text
/itemname {#hex}Crate Item Dagger
```

## Mass Rename

```text
/crater massrename {#hex}Crate Item $1
```

Renames every item stack in your inventory through CMI `/itemname`. Since CMI renames the held item, the mod temporarily swaps each item into hotbar slot 1, sends `/itemname`, waits the configured cooldown, then swaps it back.

## Config

Generated at:

```text
config/fabriccrate-massrename.json
```

Fields:

```json
{
  "cooldownTicks": 30,
  "labels": {
    "netherite_sword": "Sword",
    "diamond_chestplate": "Chestplate"
  }
}
```

The generated config includes all vanilla Minecraft item ids and strips material prefixes like `netherite`, `diamond`, and `iron` from labels.

## Build

```text
./gradlew build
```

The remapped jar is produced at:

```text
build/libs/fabriccrate-1.0.0.jar
```
