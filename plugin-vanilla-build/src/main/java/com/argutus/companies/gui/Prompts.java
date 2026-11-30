package com.argutus.companies.gui;

import com.argutus.companies.ArgutusCompanies;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Chat-prompt text input for the GUI (SPEC section 13A): a menu button
 * closes the inventory and asks a question in chat; the player's next
 * chat message is captured (never broadcast) and handed to the
 * callback on the main thread. Typing "cancel" aborts.
 *
 * GUI-flow fix wave (1.3.10, audit L1 — the chat-capture pattern):
 * a prompt is a VISIBLE, BOUNDED armed state, never an invisible
 * trap. Arming tells the player the prompt is live, that "cancel"
 * returns them to the menu they came from, and when it expires
 * (EXPIRY_MILLIS). Cancelling — or letting the prompt expire, or
 * fumbling into it after it lapsed — runs the caller's onCancel,
 * which the GUI wires to reopen the originating screen, so a player
 * is never dumped into plain chat with no way back. Quitting disarms
 * silently: nothing survives a relog armed.
 */
public final class Prompts implements Listener {

    /** How long a prompt stays armed before the next chat message is treated as ordinary chat again. */
    public static final long EXPIRY_MILLIS = 120_000L;

    /** What a captured chat line means for an armed prompt (pure; unit-pinned). */
    enum Outcome {ACCEPT, CANCEL, EXPIRED}

    /**
     * The resolution of one captured line: EXPIRED wins over the
     * text (a lapsed prompt captures nothing, not even "cancel" as
     * a command — the line is simply not the prompt's to take, and
     * the caller is told to stand down via onCancel), then the
     * cancel word, then acceptance.
     */
    static Outcome outcome(long expiresAtMillis, String text, long nowMillis) {
        if (nowMillis > expiresAtMillis) {
            return Outcome.EXPIRED;
        }
        if ("cancel".equalsIgnoreCase(text == null ? "" : text.trim())) {
            return Outcome.CANCEL;
        }
        return Outcome.ACCEPT;
    }

    private static final class Armed {
        final Consumer<String> callback;
        final Runnable onCancel;
        final long expiresAtMillis;

        Armed(Consumer<String> callback, Runnable onCancel, long expiresAtMillis) {
            this.callback = callback;
            this.onCancel = onCancel;
            this.expiresAtMillis = expiresAtMillis;
        }
    }

    private final ArgutusCompanies plugin;
    private final Map<UUID, Armed> pending = new ConcurrentHashMap<>();

    public Prompts(ArgutusCompanies plugin) {
        this.plugin = plugin;
    }

    public void ask(Player player, String question, Consumer<String> callback) {
        ask(player, question, callback, null);
    }

    /**
     * Arm a prompt. onCancel runs (on the main thread) when the
     * player cancels OR the prompt has expired by the time they next
     * speak; the GUI passes a reopen of the screen the prompt was
     * launched from, so backing out never strands the player.
     */
    public void ask(Player player, String question, Consumer<String> callback, Runnable onCancel) {
        pending.put(player.getUniqueId(),
                new Armed(callback, onCancel, System.currentTimeMillis() + EXPIRY_MILLIS));
        player.closeInventory();
        plugin.manager().msg(player, question + " &7(prompt armed — type &fcancel&7 to go back to the menu; "
                + "expires in " + (EXPIRY_MILLIS / 1000) + "s)");
    }

    public boolean pending(Player player) {
        return pending.containsKey(player.getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        // Nothing armed survives a relog: the next session starts
        // with no prompt waiting to eat its first chat line.
        pending.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onChat(AsyncChatEvent event) {
        Armed armed = pending.remove(event.getPlayer().getUniqueId());
        if (armed == null) {
            return;
        }
        String text = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();
        Outcome outcome = outcome(armed.expiresAtMillis, text, System.currentTimeMillis());
        if (outcome == Outcome.ACCEPT) {
            event.setCancelled(true);
        }
        Player player = event.getPlayer();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            switch (outcome) {
                case ACCEPT -> armed.callback.accept(text);
                case CANCEL -> {
                    plugin.manager().msg(player, "Cancelled — back to the menu.");
                    if (armed.onCancel != null) {
                        armed.onCancel.run();
                    }
                }
                case EXPIRED -> {
                    plugin.manager().msg(player, "That prompt expired — nothing was captured.");
                    if (armed.onCancel != null) {
                        armed.onCancel.run();
                    }
                }
            }
        });
    }
}
