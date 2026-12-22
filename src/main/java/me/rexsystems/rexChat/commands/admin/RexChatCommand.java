package me.rexsystems.rexChat.commands.admin;

import me.rexsystems.rexChat.RexChat;
import me.rexsystems.rexChat.commands.BaseCommand;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

public class RexChatCommand extends BaseCommand {
    private final List<String> subCommands = List.of("reload", "help", "global", "local");

    public RexChatCommand(RexChat plugin) {
        super(plugin);
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
            @NotNull String label, String[] args) {
        if (args.length < 1) {
            String prefix = plugin.getConfigManager().getConfig().getString("messages.prefix", "");
            String version = plugin.getDescription().getVersion();
            String name = plugin.getDescription().getName();
            String authors = String.join(", ", plugin.getDescription().getAuthors());

            sendMessage(sender, prefix + "&6" + name + " &7v" + version);
            sendMessage(sender, "  &7Made by: &f" + authors);
            sendMessage(sender, "  &7Website: &f" + plugin.getDescription().getWebsite());
            sendMessage(sender, "");
            sendMessage(sender, "  &7Use &e/" + label + " help &7for help and available commands.");
            return true;
        }

        if (args[0].equalsIgnoreCase("reload")) {
            if (!hasPermission(sender, "admin"))
                return true;

            plugin.getConfigManager().loadConfigs();

            if (plugin.getChatColorManager() != null) {
                plugin.getChatColorManager().loadPresets();
            }

            if (plugin.getCustomTokenRegistry() != null) {
                plugin.getCustomTokenRegistry().reloadFromConfig();
            }

            plugin.getCommandManager().loadCommands();

            String reloadMsg = plugin.getConfigManager().getConfig()
                    .getString("messages.reload-success", "&aConfiguration reloaded successfully!");
            sendMessage(sender, reloadMsg);
            return true;
        }

        // /rexchat viewinv <id> - view inventory by unique snapshot ID (triggered by chat click)
        if (args[0].equalsIgnoreCase("viewinv")) {
            if (!(sender instanceof org.bukkit.entity.Player)) {
                sendMessage(sender, "%rc_prefix%&eThis command can only be used in-game.");
                return true;
            }
            if (!plugin.getConfigManager().getConfig().getBoolean("chat-previews.enabled", true)) {
                sendMessage(sender, "%rc_prefix%&cChat previews are not enabled.");
                return true;
            }
            if (args.length < 2) {
                sendMessage(sender, "&cUsage: /rexchat viewinv <id>");
                return true;
            }

            org.bukkit.entity.Player viewer = (org.bukkit.entity.Player) sender;
            String invId = args[1];

            me.rexsystems.rexChat.service.InventorySnapshotService.InventorySnapshot snapshot = plugin
                    .getInventorySnapshotService().getSnapshotById(invId);
            if (snapshot == null) {
                String prefix = plugin.getConfigManager().getConfig().getString("messages.prefix", "");
                sendMessage(sender, prefix + "&cInventory preview has expired or does not exist.");
                return true;
            }

            String playerName = plugin.getInventorySnapshotService().getPlayerNameById(invId);
            if (playerName == null)
                playerName = "Unknown";

            String titleRaw = plugin.getConfigManager().getConfig().getString(
                    "messages.preview.inventory.title", "&6Inventory: &f{player}");
            titleRaw = titleRaw.replace("{player}", playerName);
            net.kyori.adventure.text.Component titleComp = me.rexsystems.rexChat.utils.ColorUtils
                    .parseComponent(titleRaw);
            String title = net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                    .serialize(titleComp);

            org.bukkit.inventory.Inventory gui = org.bukkit.Bukkit.createInventory(
                    new me.rexsystems.rexChat.listener.PreviewGuiListener.PreviewGuiHolder(), 54, title);

            org.bukkit.inventory.ItemStack[] storage = snapshot.getStorage();
            for (int i = 0; i < Math.min(storage.length, 36); i++) {
                if (storage[i] != null)
                    gui.setItem(i, storage[i].clone());
            }

            org.bukkit.inventory.ItemStack filler = new org.bukkit.inventory.ItemStack(
                    org.bukkit.Material.GRAY_STAINED_GLASS_PANE);
            org.bukkit.inventory.meta.ItemMeta fm = filler.getItemMeta();
            if (fm != null) {
                fm.setDisplayName(" ");
                filler.setItemMeta(fm);
            }
            for (int i = 36; i < 45; i++)
                gui.setItem(i, filler);

            org.bukkit.inventory.ItemStack[] armor = snapshot.getArmor();
            if (armor[0] != null)
                gui.setItem(45, armor[0].clone());
            if (armor[1] != null)
                gui.setItem(46, armor[1].clone());
            if (armor[2] != null)
                gui.setItem(47, armor[2].clone());
            if (armor[3] != null)
                gui.setItem(48, armor[3].clone());
            if (snapshot.getOffhand() != null)
                gui.setItem(49, snapshot.getOffhand().clone());

            viewer.openInventory(gui);
            return true;
        }

        // /rexchat viewec <id> - view ender chest by unique snapshot ID (triggered by chat click)
        if (args[0].equalsIgnoreCase("viewec")) {
            if (!(sender instanceof org.bukkit.entity.Player)) {
                sendMessage(sender, "%rc_prefix%&eThis command can only be used in-game.");
                return true;
            }
            if (!plugin.getConfigManager().getConfig().getBoolean("chat-previews.enabled", true)) {
                sendMessage(sender, "%rc_prefix%&cChat previews are not enabled.");
                return true;
            }
            if (args.length < 2) {
                sendMessage(sender, "&cUsage: /rexchat viewec <id>");
                return true;
            }

            org.bukkit.entity.Player viewer = (org.bukkit.entity.Player) sender;
            String ecId = args[1];

            org.bukkit.inventory.ItemStack[] ecContents = plugin.getInventorySnapshotService()
                    .getEnderChestSnapshotById(ecId);
            if (ecContents == null) {
                String prefix = plugin.getConfigManager().getConfig().getString("messages.prefix", "");
                sendMessage(sender, prefix + "&cEnder chest preview has expired or does not exist.");
                return true;
            }

            String playerName = plugin.getInventorySnapshotService().getEnderChestPlayerNameById(ecId);
            if (playerName == null) playerName = "Unknown";

            String titleRaw = plugin.getConfigManager().getConfig().getString(
                    "messages.preview.enderchest.title", "&6Ender Chest: &f{player}");
            titleRaw = titleRaw.replace("{player}", playerName);
            net.kyori.adventure.text.Component titleComp = me.rexsystems.rexChat.utils.ColorUtils
                    .parseComponent(titleRaw);
            String title = net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                    .serialize(titleComp);

            // Ender chest is 27 slots (3 rows)
            org.bukkit.inventory.Inventory gui = org.bukkit.Bukkit.createInventory(
                    new me.rexsystems.rexChat.listener.PreviewGuiListener.PreviewGuiHolder(), 27, title);

            for (int i = 0; i < Math.min(ecContents.length, 27); i++) {
                if (ecContents[i] != null)
                    gui.setItem(i, ecContents[i].clone());
            }

            viewer.openInventory(gui);
            return true;
        }

        // /rexchat viewchest <id> - view a shared container by unique snapshot ID (triggered by chat click)
        if (args[0].equalsIgnoreCase("viewchest")) {
            if (!(sender instanceof org.bukkit.entity.Player viewer)) {
                sendMessage(sender, "%rc_prefix%&eThis command can only be used in-game.");
                return true;
            }
            org.bukkit.configuration.file.FileConfiguration cfg = plugin.getConfigManager().getConfig();
            if (!cfg.getBoolean("chat-previews.enabled", true)) {
                sendMessage(sender, "%rc_prefix%&cChat previews are not enabled.");
                return true;
            }
            if (args.length < 2) {
                sendMessage(sender, "&cUsage: /rexchat viewchest <id>");
                return true;
            }

            me.rexsystems.rexChat.service.ChestPreviewService.ChestSnapshot chest = plugin
                    .getChestPreviewService().getById(args[1]);
            if (chest == null) {
                sendMessage(sender, "%rc_prefix%&cChest preview has expired or does not exist.");
                return true;
            }

            String titleRaw = cfg.getString("messages.preview.chest.title", "&6{container}: &f{player}")
                    .replace("{player}", chest.playerName());
            net.kyori.adventure.text.Component title = me.rexsystems.rexChat.utils.ItemTokenProcessor
                    .withContainerName(me.rexsystems.rexChat.utils.ColorUtils.parseComponent(titleRaw), chest);

            org.bukkit.inventory.Inventory gui = org.bukkit.Bukkit.createInventory(
                    new me.rexsystems.rexChat.listener.PreviewGuiListener.PreviewGuiHolder(), chest.guiSize(), title);
            org.bukkit.inventory.ItemStack[] contents = chest.contents();
            for (int i = 0; i < Math.min(contents.length, chest.guiSize()); i++) {
                if (contents[i] != null)
                    gui.setItem(i, contents[i].clone());
            }

            viewer.openInventory(gui);
            return true;
        }

        // /rexchat viewitem <id> - view item by unique snapshot ID (triggered by chat click)
        if (args[0].equalsIgnoreCase("viewitem")) {
            if (!(sender instanceof org.bukkit.entity.Player)) {
                sendMessage(sender, "%rc_prefix%&eThis command can only be used in-game.");
                return true;
            }
            if (!plugin.getConfigManager().getConfig().getBoolean("chat-previews.enabled", true)) {
                sendMessage(sender, "%rc_prefix%&cChat previews are not enabled.");
                return true;
            }
            if (args.length < 2) {
                sendMessage(sender, "&cUsage: /rexchat viewitem <id>");
                return true;
            }

            org.bukkit.entity.Player viewer = (org.bukkit.entity.Player) sender;
            String itemId = args[1];

            org.bukkit.inventory.ItemStack item = plugin.getItemSnapshotManager().getItem(itemId);
            if (item == null || item.getType() == org.bukkit.Material.AIR) {
                String prefix = plugin.getConfigManager().getConfig().getString("messages.prefix", "");
                sendMessage(sender, prefix + "&cItem preview has expired or does not exist.");
                return true;
            }

            String playerName = plugin.getItemSnapshotManager().getPlayerName(itemId);
            if (playerName == null)
                playerName = "Unknown";

            String titleRaw = plugin.getConfigManager().getConfig().getString(
                    "messages.preview.item.title", "&6Item: &f{player}");
            titleRaw = titleRaw.replace("{player}", playerName);
            net.kyori.adventure.text.Component titleComp = me.rexsystems.rexChat.utils.ColorUtils
                    .parseComponent(titleRaw);
            String title = net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                    .serialize(titleComp);

            org.bukkit.inventory.Inventory gui = org.bukkit.Bukkit.createInventory(
                    new me.rexsystems.rexChat.listener.PreviewGuiListener.PreviewGuiHolder(),
                    org.bukkit.event.inventory.InventoryType.DROPPER,
                    title);

            gui.setItem(4, item);

            org.bukkit.inventory.ItemStack filler = new org.bukkit.inventory.ItemStack(
                    org.bukkit.Material.GRAY_STAINED_GLASS_PANE);
            org.bukkit.inventory.meta.ItemMeta fm = filler.getItemMeta();
            if (fm != null) {
                fm.setDisplayName(" ");
                filler.setItemMeta(fm);
            }
            for (int i = 0; i < 9; i++) {
                if (i != 4) {
                    gui.setItem(i, filler);
                }
            }

            viewer.openInventory(gui);
            return true;
        }

        // /rexchat tpcoords <id> - teleport to shared coordinates snapshot
        if (args[0].equalsIgnoreCase("tpcoords")) {
            if (!(sender instanceof org.bukkit.entity.Player viewer)) {
                sendMessage(sender, "%rc_prefix%&eThis command can only be used in-game.");
                return true;
            }
            if (!viewer.hasPermission("rexchat.coords.teleport")) {
                sendMessage(sender, "%rc_prefix%&cYou don't have permission to teleport to shared coordinates.");
                return true;
            }
            if (args.length < 2) {
                sendMessage(sender, "&cUsage: /rexchat tpcoords <id>");
                return true;
            }

            me.rexsystems.rexChat.service.CoordsSnapshotManager.CoordsSnapshot snapshot = plugin
                    .getCoordsSnapshotManager().get(args[1]);
            if (snapshot == null) {
                sendMessage(sender, "%rc_prefix%&cCoordinates preview has expired or does not exist.");
                return true;
            }

            org.bukkit.Location target = snapshot.toLocation(viewer.getServer());
            if (target == null) {
                sendMessage(sender, "%rc_prefix%&cThat world is not loaded.");
                return true;
            }

            viewer.teleportAsync(target).thenAccept(success -> {
                if (success) {
                    String msg = plugin.getConfigManager().getConfig().getString(
                            "messages.preview.coords.teleport-success",
                            "%rc_prefix%&aTeleported to &6{player}&a's coordinates &7({x}, {y}, {z})");
                    msg = msg.replace("{player}", snapshot.playerName())
                            .replace("{world}", snapshot.world())
                            .replace("{x}", String.valueOf(snapshot.x()))
                            .replace("{y}", String.valueOf(snapshot.y()))
                            .replace("{z}", String.valueOf(snapshot.z()));
                    sendMessage(viewer, msg);
                } else {
                    sendMessage(viewer, "%rc_prefix%&cTeleport failed.");
                }
            });
            return true;
        }

        if (args[0].equalsIgnoreCase("help")) {
            showHelp(sender, label);
            return true;
        }

        // /rexchat global - toggle global chat mode (bypass proximity)
        if (args[0].equalsIgnoreCase("global")) {
            if (!(sender instanceof org.bukkit.entity.Player)) {
                sendMessage(sender, "%rc_prefix%&eThis command can only be used in-game.");
                return true;
            }
            if (!plugin.getConfigManager().getConfig().getBoolean("chat-management.proximity.enabled", false)) {
                sendMessage(sender, "%rc_prefix%&cProximity chat is not enabled.");
                return true;
            }
            if (!hasPermission(sender, "proximity.toggle")) {
                return true;
            }

            org.bukkit.entity.Player player = (org.bukkit.entity.Player) sender;
            String uuid = player.getUniqueId().toString();

            plugin.getDataManager().getData().set("proximity-bypass." + uuid, true);
            plugin.getDataManager().saveData();

            String msg = plugin.getConfigManager().getConfig()
                    .getString("chat-management.proximity.global-enabled", "%rc_prefix%&aGlobal chat enabled. Everyone will see your messages.");
            sendMessage(sender, msg);
            return true;
        }

        // /rexchat local - disable global chat mode (use proximity)
        if (args[0].equalsIgnoreCase("local")) {
            if (!(sender instanceof org.bukkit.entity.Player)) {
                sendMessage(sender, "%rc_prefix%&eThis command can only be used in-game.");
                return true;
            }
            if (!plugin.getConfigManager().getConfig().getBoolean("chat-management.proximity.enabled", false)) {
                sendMessage(sender, "%rc_prefix%&cProximity chat is not enabled.");
                return true;
            }
            if (!hasPermission(sender, "proximity.toggle")) {
                return true;
            }

            org.bukkit.entity.Player player = (org.bukkit.entity.Player) sender;
            String uuid = player.getUniqueId().toString();

            plugin.getDataManager().getData().set("proximity-bypass." + uuid, null);
            plugin.getDataManager().saveData();

            String msg = plugin.getConfigManager().getConfig()
                    .getString("chat-management.proximity.local-enabled", "%rc_prefix%&eLocal chat enabled. Only nearby players will see your messages.");
            sendMessage(sender, msg);
            return true;
        }

        String unknownCmd = plugin.getConfigManager().getConfig()
                .getString("messages.command-not-found", "&cCommand not found.");
        sendMessage(sender, unknownCmd);
        return true;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
            @NotNull String alias, String[] args) {
        if (args.length == 1) {
            boolean proximityEnabled = plugin.getConfigManager().getConfig().getBoolean("chat-management.proximity.enabled", false);
            return subCommands.stream()
                    .filter(cmd -> {
                        if (!proximityEnabled && (cmd.equals("global") || cmd.equals("local"))) return false;
                        return true;
                    })
                    .filter(cmd -> cmd.toLowerCase().startsWith(args[0].toLowerCase()))
                    .collect(Collectors.toList());
        }
        return new ArrayList<>();
    }

    private void showHelp(CommandSender sender, String label) {
        String prefix = plugin.getConfigManager().getConfig().getString("messages.prefix", "");
        boolean proximityEnabled = plugin.getConfigManager().getConfig().getBoolean("chat-management.proximity.enabled", false);

        sendMessage(sender, prefix + "&6RexChat Help");
        sendMessage(sender, "");

        // Admin commands
        if (hasPermissionForHelp(sender, "rexchat.admin")) {
            sendMessage(sender, "  &6Admin Commands:");
            sendMessage(sender, "    &e/" + label + " reload &7- Reload plugin configuration");
            sendMessage(sender, "");
        }

        // Proximity toggle commands
        if (proximityEnabled && hasPermissionForHelp(sender, "rexchat.proximity.toggle")) {
            sendMessage(sender, "  &6Proximity Commands:");
            sendMessage(sender, "    &e/" + label + " global &7- Enable global chat (everyone sees your messages)");
            sendMessage(sender, "    &e/" + label + " local &7- Enable local chat (only nearby players see your messages)");
            sendMessage(sender, "");
        }

        // General commands
        sendMessage(sender, "  &6General Commands:");
        if (hasPermissionForHelp(sender, "rexchat.clear")) {
            sendMessage(sender, "    &e/clearchat &7- Clear the chat");
        }
        if (hasPermissionForHelp(sender, "rexchat.mute")) {
            sendMessage(sender, "    &e/mutechat &7- Toggle chat mute");
        }

        sendMessage(sender, "");
        sendMessage(sender, "  &7Use &e/" + label + " help &7to see this help again.");
    }

    private boolean hasPermissionForHelp(CommandSender sender, String permission) {
        return sender.isOp()
                || sender.hasPermission(permission)
                || sender.hasPermission("rexchat.*")
                || sender.hasPermission("*");
    }
}
