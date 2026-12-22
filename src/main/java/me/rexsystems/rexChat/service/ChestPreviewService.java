package me.rexsystems.rexChat.service;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import me.rexsystems.rexChat.RexChat;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.block.Dispenser;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.Dropper;
import org.bukkit.block.Hopper;
import org.bukkit.block.ShulkerBox;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.Lootable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Backs the {@code [chest]} token: snapshots the storage block a player is
 * looking at.
 *
 * <p>Chat runs off the main thread, where block entities can't be read, so
 * {@link #prepare(Player)} hops to the player's own thread, takes the snapshot
 * there and remembers it for the rest of the message (chat + Discord).
 *
 * <p>Unless {@code chat-previews.chest.require-opened} is off, players can only
 * share containers they have recently opened themselves. Protection plugins
 * cancel the open, so {@code [chest]} can't be used to peek into locked chests.
 */
public class ChestPreviewService implements Listener {

    public static final String PERMISSION = "rexchat.preview.chest";
    public static final String BYPASS_PERMISSION = "rexchat.preview.chest.bypass";

    private static final long EXPIRY_MS = TimeUnit.MINUTES.toMillis(30);
    private static final long RECENT_MS = TimeUnit.SECONDS.toMillis(10);
    private static final long CAPTURE_TIMEOUT_MS = 2000;

    public enum Status {
        OK, NOT_LOOKING, NOT_OPENED
    }

    /**
     * @param id        snapshot id used by {@code /rexchat viewchest}
     * @param name      name shown in game (translated by each client)
     * @param plainName name as plain English text, for Discord
     */
    public record ChestSnapshot(String id, String playerName, Component name, String plainName,
            ItemStack[] contents, long createdAt) {

        public int usedSlots() {
            int used = 0;
            for (ItemStack item : contents) {
                if (item != null && item.getType() != Material.AIR) {
                    used++;
                }
            }
            return used;
        }

        /** Chest GUI size that fits the contents (hoppers have 5 slots, GUIs need rows of 9). */
        public int guiSize() {
            return Math.max(9, Math.min(54, (contents.length + 8) / 9 * 9));
        }
    }

    public record Capture(Status status, ChestSnapshot snapshot, long createdAt) {
        private static Capture failed(Status status) {
            return new Capture(status, null, System.currentTimeMillis());
        }
    }

    private record BlockKey(UUID world, int x, int y, int z) {
        private static BlockKey of(Location loc) {
            return new BlockKey(loc.getWorld().getUID(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
        }
    }

    private final RexChat plugin;
    private final Map<String, ChestSnapshot> snapshots = new ConcurrentHashMap<>();
    private final Map<UUID, Capture> lastCaptures = new ConcurrentHashMap<>();
    private final Map<UUID, Map<BlockKey, Long>> opened = new ConcurrentHashMap<>();

    public ChestPreviewService(RexChat plugin) {
        this.plugin = plugin;
    }

    /** Snapshot the container the player is looking at. Safe to call from any thread. */
    public Capture prepare(Player player) {
        Capture capture;
        if (Bukkit.isOwnedByCurrentRegion(player)) {
            capture = capture(player);
        } else {
            CompletableFuture<Capture> future = new CompletableFuture<>();
            ScheduledTask task = player.getScheduler().run(plugin, t -> {
                try {
                    future.complete(capture(player));
                } catch (Throwable error) {
                    future.completeExceptionally(error);
                }
            }, () -> future.complete(Capture.failed(Status.NOT_LOOKING)));

            if (task == null) {
                return Capture.failed(Status.NOT_LOOKING);
            }
            try {
                capture = future.get(CAPTURE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                capture = Capture.failed(Status.NOT_LOOKING);
            } catch (Exception e) {
                plugin.getLogUtils().warning("Could not read the container for [chest]: " + e);
                capture = Capture.failed(Status.NOT_LOOKING);
            }
        }
        lastCaptures.put(player.getUniqueId(), capture);
        return capture;
    }

    /** The capture made for the message being processed, or a new one if there is none. */
    public Capture current(Player player) {
        Capture last = lastCaptures.get(player.getUniqueId());
        if (last != null && System.currentTimeMillis() - last.createdAt() <= RECENT_MS) {
            return last;
        }
        return prepare(player);
    }

    public ChestSnapshot getById(String id) {
        ChestSnapshot snapshot = snapshots.get(id);
        if (snapshot == null) {
            return null;
        }
        if (System.currentTimeMillis() - snapshot.createdAt() > EXPIRY_MS) {
            snapshots.remove(id);
            return null;
        }
        return snapshot;
    }

    public void cleanupExpired() {
        long now = System.currentTimeMillis();
        snapshots.values().removeIf(s -> now - s.createdAt() > EXPIRY_MS);
        opened.values().forEach(blocks -> blocks.values().removeIf(time -> now - time > EXPIRY_MS));
    }

    /** Must run on the thread that owns the player. */
    private Capture capture(Player player) {
        int distance = Math.max(1, Math.min(32,
                plugin.getConfigManager().getConfig().getInt("chat-previews.chest.max-distance", 5)));
        Block block = player.getTargetBlockExact(distance, FluidCollisionMode.NEVER);
        if (block == null) {
            return Capture.failed(Status.NOT_LOOKING);
        }
        // Looking at a sign on a chest means the chest behind it.
        if (block.getBlockData() instanceof WallSign sign) {
            block = block.getRelative(sign.getFacing().getOppositeFace());
        }

        BlockState state = block.getState();
        if (!isStorage(state)) {
            return Capture.failed(Status.NOT_LOOKING);
        }

        Inventory inventory = ((Container) state).getInventory();
        List<Container> parts = parts(inventory.getHolder());
        if (parts.isEmpty()) {
            parts = List.of((Container) state);
        }

        // Reading an untouched loot chest would generate its loot.
        for (Container part : parts) {
            if (part instanceof Lootable lootable && lootable.getLootTable() != null) {
                return Capture.failed(Status.NOT_OPENED);
            }
        }
        if (plugin.getConfigManager().getConfig().getBoolean("chat-previews.chest.require-opened", true)
                && !player.hasPermission(BYPASS_PERMISSION)
                && !hasOpened(player, block.getLocation())) {
            return Capture.failed(Status.NOT_OPENED);
        }

        ItemStack[] live = inventory.getContents();
        ItemStack[] contents = new ItemStack[live.length];
        for (int i = 0; i < live.length; i++) {
            contents[i] = live[i] != null ? live[i].clone() : null;
        }

        boolean isDouble = parts.size() > 1;
        String customName = customName(parts);
        Component name = customName != null ? Component.text(customName)
                : Component.translatable(isDouble ? "container.chestDouble" : block.translationKey());
        String plainName = customName != null ? customName
                : isDouble ? "Large Chest" : prettyName(block.getType());

        long now = System.currentTimeMillis();
        ChestSnapshot snapshot = new ChestSnapshot(UUID.randomUUID().toString().substring(0, 8),
                player.getName(), name, plainName, contents, now);
        snapshots.put(snapshot.id(), snapshot);
        return new Capture(Status.OK, snapshot, now);
    }

    private static boolean isStorage(BlockState state) {
        return state instanceof Chest || state instanceof Barrel || state instanceof ShulkerBox
                || state instanceof Hopper || state instanceof Dispenser || state instanceof Dropper;
    }

    /** The block(s) behind an inventory: two for a double chest, none if it isn't a block. */
    private static List<Container> parts(InventoryHolder holder) {
        List<Container> parts = new ArrayList<>(2);
        if (holder instanceof DoubleChest chest) {
            if (chest.getLeftSide() instanceof Container left) {
                parts.add(left);
            }
            if (chest.getRightSide() instanceof Container right) {
                parts.add(right);
            }
        } else if (holder instanceof Container container) {
            parts.add(container);
        }
        return parts;
    }

    /** Plain text only, so a crafted name can't carry its own click or hover events into chat. */
    private static String customName(List<Container> parts) {
        for (Container part : parts) {
            Component custom = part.customName();
            if (custom != null) {
                String plain = PlainTextComponentSerializer.plainText().serialize(custom);
                if (!plain.isBlank()) {
                    return plain;
                }
            }
        }
        return null;
    }

    static String prettyName(Material type) {
        StringBuilder out = new StringBuilder();
        for (String word : type.name().toLowerCase(Locale.ROOT).split("_")) {
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return out.toString();
    }

    private boolean hasOpened(Player player, Location location) {
        Map<BlockKey, Long> blocks = opened.get(player.getUniqueId());
        Long time = blocks == null ? null : blocks.get(BlockKey.of(location));
        return time != null && System.currentTimeMillis() - time <= EXPIRY_MS;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        for (Container part : parts(event.getInventory().getHolder())) {
            if (isStorage(part) && part.isPlaced()) {
                opened.computeIfAbsent(event.getPlayer().getUniqueId(), id -> new ConcurrentHashMap<>())
                        .put(BlockKey.of(part.getLocation()), System.currentTimeMillis());
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        opened.remove(event.getPlayer().getUniqueId());
        lastCaptures.remove(event.getPlayer().getUniqueId());
    }
}
