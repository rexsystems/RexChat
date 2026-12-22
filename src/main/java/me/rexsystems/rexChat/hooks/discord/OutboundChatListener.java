package me.rexsystems.rexChat.hooks.discord;

import github.scarsz.discordsrv.api.ListenerPriority;
import github.scarsz.discordsrv.api.Subscribe;
import github.scarsz.discordsrv.api.events.GameChatMessagePreProcessEvent;
import github.scarsz.discordsrv.dependencies.jda.api.EmbedBuilder;
import github.scarsz.discordsrv.dependencies.jda.api.entities.MessageEmbed;

import me.rexsystems.rexChat.RexChat;
import me.rexsystems.rexChat.hooks.DiscordEmbedFactory;
import me.rexsystems.rexChat.hooks.image.InventoryImageRenderer;
import me.rexsystems.rexChat.hooks.image.ItemTooltipRenderer;
import me.rexsystems.rexChat.service.ChestPreviewService;
import me.rexsystems.rexChat.utils.ContainerPreviewUtils;
import me.rexsystems.rexChat.utils.ExperienceUtils;
import me.rexsystems.rexChat.utils.PreviewTokenLists;
import me.rexsystems.rexChat.utils.VaultEconomyUtils;

import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DiscordSRV-side handler for outbound chat messages.
 *
 * <p>Subscribes to {@link GameChatMessagePreProcessEvent} and rewrites the
 * relayed text the same way InteractiveChat-DiscordSRV-Addon's
 * {@code OutboundToDiscordEvents} does:
 *
 * <ol>
 *   <li>Replace each {@code [item]} / {@code [inv]} / {@code [ec]} occurrence
 *       with a friendly text label (e.g. {@code [Diamond Sword × 32]}).</li>
 *   <li>Render the corresponding rich embed / PNG attachment up-front and
 *       register it in {@link PendingPreviewRegistry}, getting back an id.</li>
 *   <li>Append a {@code <RXC=ID>} marker to the message so DiscordSRV-relayed
 *       text carries the id through to JDA.</li>
 * </ol>
 *
 * <p>Once DiscordSRV delivers the message,
 * {@link DiscordJDAListener#onMessageReceived} matches the markers and edits
 * the message in place to attach embeds + files — just like ICDA does.
 *
 * <p>The {@code [bal]} token is rewritten inline only (no embed/attachment).
 */
public final class OutboundChatListener {

    private final RexChat plugin;
    private final InventoryImageRenderer renderer;
    private final ItemTooltipRenderer tooltipRenderer;
    private boolean subscribed;

    public OutboundChatListener(RexChat plugin, InventoryImageRenderer renderer) {
        this.plugin = plugin;
        this.renderer = renderer;
        this.tooltipRenderer = new ItemTooltipRenderer();
    }

    public void register() {
        if (subscribed) return;
        try {
            github.scarsz.discordsrv.DiscordSRV.api.subscribe(this);
            subscribed = true;
        } catch (Throwable t) {
            plugin.getLogUtils().warning("Failed to subscribe to DiscordSRV API: " + t.getMessage());
        }
    }

    public void unregister() {
        if (!subscribed) return;
        try {
            github.scarsz.discordsrv.DiscordSRV.api.unsubscribe(this);
        } catch (Throwable ignored) {
        }
        subscribed = false;
    }

    @Subscribe(priority = ListenerPriority.NORMAL)
    public void onChatPreProcess(GameChatMessagePreProcessEvent event) {
        try {
            FileConfiguration cfg = plugin.getConfigManager().getConfig();
            if (!cfg.getBoolean("chat-discord.enabled", true)) return;

            Player sender = event.getPlayer();
            if (sender == null) return;

            String original = event.getMessage();
            if (original == null || original.isEmpty()) return;

            StringBuilder markerSuffix = new StringBuilder();
            String rewritten = original;

            // ----- [item] -----
            List<String> itemTokens = tokens(cfg, "item",
                    "[item]", "[i]", "{item}", "{i}");
            if (containsAnyToken(rewritten, itemTokens)) {
                ItemStack hand = sender.getInventory().getItemInMainHand();
                String label = itemLabel(hand);
                rewritten = replaceTokens(rewritten, itemTokens, label);

                if (cfg.getBoolean("chat-discord.previews.item", true)
                        && hand != null && hand.getType() != Material.AIR) {
                    // Render two attachments: a small icon (thumbnail) and a
                    // larger MC-style hover tooltip (setImage). This makes
                    // the embed read like a real Minecraft item hover —
                    // small icon in the corner + the familiar dark / purple
                    // tooltip card showing name, enchants, durability.
                    int iconPx = cfg.getInt("chat-discord.embeds.item.icon-pixels", 96);
                    BufferedImage icon    = renderer.renderItemIcon(hand, iconPx);
                    BufferedImage tooltip = tooltipRenderer.render(hand);
                    byte[] iconPng    = toPng(icon);
                    byte[] tooltipPng = toPng(tooltip);

                    String safe = safeName(sender.getName());
                    String iconName    = iconPng    != null ? "item-icon-"    + safe + ".png" : null;
                    String tooltipName = tooltipPng != null ? "item-tooltip-" + safe + ".png" : null;

                    MessageEmbed embed = DiscordEmbedFactory.itemEmbed(
                            sender, hand, cfg, iconName, tooltipName);
                    if (embed != null) {
                        java.util.List<PendingPreview.Attachment> atts = new java.util.ArrayList<>(2);
                        if (iconName != null)    atts.add(new PendingPreview.Attachment(iconPng, iconName));
                        if (tooltipName != null) atts.add(new PendingPreview.Attachment(tooltipPng, tooltipName));
                        int id = PendingPreviewRegistry.register(
                                atts.isEmpty()
                                    ? PendingPreview.item(sender.getName(), headUrl(sender), embed)
                                    : PendingPreview.item(sender.getName(), headUrl(sender), embed, atts));
                        markerSuffix.append(PendingPreviewRegistry.marker(id));

                        boolean containerPreview = cfg.getBoolean("chat-discord.previews.item-container-contents",
                                cfg.getBoolean("chat-discord.previews.item-shulker-contents", true));
                        if (containerPreview && ContainerPreviewUtils.isContainer(hand)) {
                            ContainerPreviewUtils.ContainerView container = ContainerPreviewUtils.read(hand);
                            if (container != null) {
                                String containerTitle = DiscordEmbedFactory.itemDisplayName(hand);
                                BufferedImage containerImg = renderer.renderEnderChest(container.contents(),
                                        containerTitle);
                                byte[] containerPng = toPng(containerImg);
                                if (containerPng != null) {
                                    String containerFileName = "container-" + safeName(sender.getName()) + ".png";
                                    MessageEmbed containerEmbed = imageEmbed(
                                            sender,
                                            cfg.getString("chat-discord.embeds.item.container.color",
                                                    cfg.getString("chat-discord.embeds.item.shulker.color", "#9B59B6")),
                                            containerTitle,
                                            containerFileName);
                                    int containerId = PendingPreviewRegistry.register(
                                            PendingPreview.enderChest(sender.getName(), headUrl(sender),
                                                    containerEmbed, containerPng, containerFileName));
                                    markerSuffix.append(PendingPreviewRegistry.marker(containerId));
                                }
                            }
                        }
                    }
                }
            }

            // ----- [inv] -----
            List<String> invTokens = tokens(cfg, "inventory",
                    "[inventory]", "[inv]", "{inventory}", "{inv}");
            if (containsAnyToken(rewritten, invTokens)) {
                rewritten = replaceTokens(rewritten, invTokens,
                        cfg.getString("chat-discord.labels.inventory", "[Inventory]"));

                if (cfg.getBoolean("chat-discord.previews.inventory", true)) {
                    String title = cfg.getString("chat-discord.embeds.inventory.title",
                            "{player}'s inventory").replace("{player}", sender.getName());
                    BufferedImage img = renderer.renderPlayerInventory(sender, title);
                    byte[] png = toPng(img);
                    if (png != null) {
                        String fileName = "inventory-" + safeName(sender.getName()) + ".png";
                        MessageEmbed embed = imageEmbed(
                                sender,
                                cfg.getString("chat-discord.embeds.inventory.color", "#57F287"),
                                title,
                                fileName);
                        int id = PendingPreviewRegistry.register(
                                PendingPreview.inventory(sender.getName(), headUrl(sender),
                                        embed, png, fileName));
                        markerSuffix.append(PendingPreviewRegistry.marker(id));
                    }
                }
            }

            // ----- [ec] -----
            List<String> ecTokens = tokens(cfg, "enderchest",
                    "[enderchest]", "[ec]", "[echest]", "{enderchest}", "{ec}", "{echest}");
            if (containsAnyToken(rewritten, ecTokens)) {
                rewritten = replaceTokens(rewritten, ecTokens,
                        cfg.getString("chat-discord.labels.enderchest", "[Ender Chest]"));

                if (cfg.getBoolean("chat-discord.previews.enderchest", true)) {
                    String title = cfg.getString("chat-discord.embeds.enderchest.title",
                            "{player}'s ender chest").replace("{player}", sender.getName());
                    ItemStack[] contents = sender.getEnderChest().getContents();
                    BufferedImage img = renderer.renderEnderChest(contents, title);
                    byte[] png = toPng(img);
                    if (png != null) {
                        String fileName = "enderchest-" + safeName(sender.getName()) + ".png";
                        MessageEmbed embed = imageEmbed(
                                sender,
                                cfg.getString("chat-discord.embeds.enderchest.color", "#9B59B6"),
                                title,
                                fileName);
                        int id = PendingPreviewRegistry.register(
                                PendingPreview.enderChest(sender.getName(), headUrl(sender),
                                        embed, png, fileName));
                        markerSuffix.append(PendingPreviewRegistry.marker(id));
                    }
                }
            }

            // ----- [bal] -----
            List<String> balTokens = tokens(cfg, "balance",
                    "[balance]", "[bal]", "[money]", "{balance}", "{bal}", "{money}");
            if (containsAnyToken(rewritten, balTokens)) {
                String balanceText = VaultEconomyUtils.isAvailable()
                        ? safeFormat(VaultEconomyUtils.getBalance(sender))
                        : cfg.getString("chat-discord.labels.balance-unavailable",
                                "(balance unavailable)");
                rewritten = replaceTokens(rewritten, balTokens, balanceText);
            }

            // ----- [coords] / [here] -----
            List<String> coordsTokens = PreviewTokenLists.coordsTokens(cfg);
            if (containsAnyToken(rewritten, coordsTokens)) {
                var loc = sender.getLocation();
                String coordsLabel = cfg.getString("messages.preview.coords.label-template", "&7[&b{x}, {y}, {z}&7]")
                        .replace("{world}", loc.getWorld().getName())
                        .replace("{x}", String.valueOf(loc.getBlockX()))
                        .replace("{y}", String.valueOf(loc.getBlockY()))
                        .replace("{z}", String.valueOf(loc.getBlockZ()))
                        .replace("{player}", sender.getName());
                coordsLabel = me.rexsystems.rexChat.utils.ColorUtils.stripColors(
                        me.rexsystems.rexChat.utils.ColorUtils.translateLegacyColors(coordsLabel));
                rewritten = replaceTokens(rewritten, coordsTokens, coordsLabel);
            }

            // ----- [chest] -----
            List<String> chestTokens = PreviewTokenLists.chestTokens(cfg);
            if (containsAnyToken(rewritten, chestTokens)
                    && sender.hasPermission(ChestPreviewService.PERMISSION)) {
                ChestPreviewService.ChestSnapshot chest = plugin.getChestPreviewService().current(sender).snapshot();
                rewritten = replaceTokens(rewritten, chestTokens,
                        chest == null ? "[no chest]" : "[" + chest.plainName() + "]");

                if (chest != null && cfg.getBoolean("chat-discord.previews.chest", true)) {
                    String title = cfg.getString("chat-discord.embeds.chest.title", "{container} shown by {player}")
                            .replace("{player}", sender.getName())
                            .replace("{container}", chest.plainName());
                    byte[] png = toPng(renderer.renderContainer(chest.contents(), chest.plainName()));
                    if (png != null) {
                        String fileName = "chest-" + safeName(sender.getName()) + ".png";
                        MessageEmbed embed = imageEmbed(
                                sender,
                                cfg.getString("chat-discord.embeds.chest.color", "#E67E22"),
                                title,
                                fileName);
                        int id = PendingPreviewRegistry.register(
                                PendingPreview.enderChest(sender.getName(), headUrl(sender),
                                        embed, png, fileName));
                        markerSuffix.append(PendingPreviewRegistry.marker(id));
                    }
                }
            }

            // ----- [xp] / [level] -----
            List<String> levelTokens = PreviewTokenLists.levelTokens(cfg);
            if (containsAnyToken(rewritten, levelTokens) && sender.hasPermission("rexchat.preview.level")) {
                String levelLabel = ExperienceUtils.fill(
                        cfg.getString("messages.preview.level.label-template", "&7[&aLevel {level}&7]"), sender);
                rewritten = replaceTokens(rewritten, levelTokens,
                        me.rexsystems.rexChat.utils.ColorUtils.stripColors(
                                me.rexsystems.rexChat.utils.ColorUtils.translateLegacyColors(levelLabel)));
            }

            // ----- custom config tokens (text label only) -----
            org.bukkit.configuration.ConfigurationSection customSection = cfg
                    .getConfigurationSection("chat-previews.custom-tokens");
            if (customSection != null) {
                for (String key : customSection.getKeys(false)) {
                    org.bukkit.configuration.ConfigurationSection tokenSection = customSection
                            .getConfigurationSection(key);
                    if (tokenSection == null || !tokenSection.getBoolean("enabled", true)) {
                        continue;
                    }
                    List<String> customTokens = tokenSection.getStringList("tokens");
                    if (customTokens == null || customTokens.isEmpty()) {
                        continue;
                    }
                    String customLabel = tokenSection.getString("label", "[" + key + "]");
                    customLabel = me.rexsystems.rexChat.utils.ColorUtils.stripColors(
                            me.rexsystems.rexChat.utils.ColorUtils.translateLegacyColors(
                                    customLabel.replace("{player}", sender.getName())
                                            .replace("{world}", sender.getWorld().getName())
                                            .replace("{x}", String.valueOf(sender.getLocation().getBlockX()))
                                            .replace("{y}", String.valueOf(sender.getLocation().getBlockY()))
                                            .replace("{z}", String.valueOf(sender.getLocation().getBlockZ()))));
                    rewritten = replaceTokens(rewritten, customTokens, customLabel);
                }
            }

            if (markerSuffix.length() > 0) {
                rewritten = rewritten + " " + markerSuffix;
            }

            if (!rewritten.equals(original)) {
                event.setMessage(rewritten);
            }
        } catch (Throwable t) {
            plugin.getLogUtils().warning("DiscordSRV pre-process handler failed: " + t.getMessage());
        }
    }

    // ---------- helpers ----------

    /** Build a [Display Name × Amount] label for the given held item. */
    private static String itemLabel(ItemStack hand) {
        if (hand == null || hand.getType() == Material.AIR) {
            return "[empty hand]";
        }
        String name = DiscordEmbedFactory.itemDisplayName(hand);
        return "[" + name + (hand.getAmount() > 1 ? " \u00d7 " + hand.getAmount() : "") + "]";
    }

    /** Build a minimal embed that just shows the rendered PNG referenced by {@code fileName}. */
    private static MessageEmbed imageEmbed(Player sender, String hexColor, String title, String fileName) {
        return new EmbedBuilder()
                .setColor(parseColor(hexColor))
                .setAuthor(sender.getName(), null, headUrl(sender))
                .setTitle(title)
                .setImage("attachment://" + fileName)
                .build();
    }

    private static byte[] toPng(BufferedImage img) {
        if (img == null) return null;
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    private static java.awt.Color parseColor(String hex) {
        try {
            if (hex == null) return new java.awt.Color(0x5865F2);
            String h = hex.startsWith("#") ? hex.substring(1) : hex;
            return new java.awt.Color(Integer.parseInt(h, 16));
        } catch (Throwable t) {
            return new java.awt.Color(0x5865F2);
        }
    }

    private static String headUrl(Player p) {
        try {
            return "https://mc-heads.net/avatar/" + p.getUniqueId() + "/64";
        } catch (Throwable t) {
            return null;
        }
    }

    private static String safeName(String name) {
        if (name == null) return "player";
        return name.replaceAll("[^A-Za-z0-9_\\-]", "_");
    }

    private static String safeFormat(Double bal) {
        if (bal == null) return "?";
        return VaultEconomyUtils.format(bal);
    }

    private static List<String> tokens(FileConfiguration cfg, String key, String... defaults) {
        List<String> configured = cfg.getStringList("chat-previews.tokens." + key);
        if (configured == null || configured.isEmpty()) {
            return java.util.Arrays.asList(defaults);
        }
        return configured;
    }

    private static boolean containsAnyToken(String message, List<String> tokens) {
        if (message == null || tokens == null) return false;
        String lower = message.toLowerCase(Locale.ROOT);
        for (String t : tokens) {
            if (t != null && lower.contains(t.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    private static String replaceTokens(String message, List<String> tokens, String replacement) {
        if (message == null || tokens == null) return message;
        for (String t : tokens) {
            if (t == null || t.isEmpty()) continue;
            Pattern p = Pattern.compile(Pattern.quote(t), Pattern.CASE_INSENSITIVE);
            Matcher m = p.matcher(message);
            message = m.replaceAll(Matcher.quoteReplacement(replacement));
        }
        return message;
    }
}
