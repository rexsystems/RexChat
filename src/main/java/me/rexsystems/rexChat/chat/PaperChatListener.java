package me.rexsystems.rexChat.chat;

import me.rexsystems.rexChat.RexChat;
import me.rexsystems.rexChat.service.ChestPreviewService;
import me.rexsystems.rexChat.utils.MessageFormatter;
import me.rexsystems.rexChat.utils.ColorUtils;
import me.rexsystems.rexChat.utils.MessageUtils;
import me.rexsystems.rexChat.utils.PreviewTokenLists;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Paper-specific chat listener using AsyncChatEvent. Registered only when the
 * class exists.
 */
public class PaperChatListener implements Listener {
    private final RexChat plugin;
    private final ChatManager chatManager;
    private final MessageFormatter formatter;

    public PaperChatListener(RexChat plugin, ChatManager chatManager) {
        this.plugin = plugin;
        this.chatManager = chatManager;
        this.formatter = new MessageFormatter(plugin);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAsyncChatPaper(AsyncChatEvent event) {
        Player player = event.getPlayer();

        if (chatManager.isChatMuted() && !player.hasPermission("rexchat.bypass")) {
            String mutedMessage = plugin.getConfigManager().getConfig()
                    .getString("chat-management.mute.muted-message", "%rc_prefix%&#ff0000The chat is currently muted.");
            String prefix = plugin.getConfigManager().getConfig().getString("messages.prefix", "");
            mutedMessage = mutedMessage.replace("%rc_prefix%", prefix);
            MessageUtils.sendMessage(player, mutedMessage);
            event.setCancelled(true);
            return;
        }

        boolean formatEnabled = plugin.getConfigManager().getConfig().getBoolean("chat-format.enabled", true);
        if (!formatEnabled)
            return;

        // Compute plain message and trigger mention effects (sound/notify)
        String raw = PlainTextComponentSerializer.plainText().serialize(event.message());
        java.util.Set<Player> targets = me.rexsystems.rexChat.utils.MentionUtils.findMentionedPlayers(raw,
                plugin.getConfigManager().getConfig());
        me.rexsystems.rexChat.utils.MentionUtils.playMentionEffects(plugin, player, targets);

        prepareChestPreview(player, raw);

        // If 1.19+ and chat-reporting.disable is true, convert to system messages
        boolean disableReporting = plugin.getConfigManager().getConfig().getBoolean("chat-reporting.disable", true);
        boolean is119Plus = MessageUtils.isMinecraftVersionAtLeast(1, 19);
        if (disableReporting && is119Plus) {
            // Color stripping and preset application are handled in buildRenderedString
            event.setCancelled(true);
            formatter.sendFormattedChat(player, raw);

            // Note: DiscordSRV's own MONITOR listener still picks up this event
            // and handles the Discord relay. Token rewriting + embeds happen via
            // DiscordSRVHook's @Subscribe handler on GameChatMessagePreProcessEvent.
            return;
        }

        // Default: Use Paper's renderer to honor chat-format.format
        // (DiscordSRV's own listener handles the relay since the event isn't cancelled.)
        event.renderer((source, displayName, message, viewer) -> {
            String plain = PlainTextComponentSerializer.plainText().serialize(message);
            return formatter.buildFormattedComponent(source, plain);
        });
    }

    /** Snapshot the container for [chest] once, before the message is built for each viewer. */
    private void prepareChestPreview(Player player, String raw) {
        FileConfiguration cfg = plugin.getConfigManager().getConfig();
        if (!cfg.getBoolean("chat-previews.enabled", true)
                || !PreviewTokenLists.containsAnyToken(raw, PreviewTokenLists.chestTokens(cfg))
                || !player.hasPermission(ChestPreviewService.PERMISSION)) {
            return;
        }
        if (plugin.getChestPreviewService().prepare(player).status() == ChestPreviewService.Status.NOT_OPENED) {
            MessageUtils.sendMessage(player, cfg.getString("messages.preview.chest.open-first",
                    "%rc_prefix%&eOpen that container once, then you can share it with &6[chest]&e.")
                    .replace("%rc_prefix%", cfg.getString("messages.prefix", "")));
        }
    }
}
