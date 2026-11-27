package com.argutus.companies.gui;

import com.argutus.companies.ArgutusCompanies;
import com.argutus.companies.CompanyManager;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Chat-prompt text input for the GUI (SPEC section 13A): a menu button
 * closes the inventory and asks a question in chat; the player's next
 * chat message is captured (never broadcast) and handed to the
 * callback on the main thread. Typing "cancel" aborts.
 */
public final class Prompts implements Listener {

    private final ArgutusCompanies plugin;
    private final Map<UUID, Consumer<String>> pending = new ConcurrentHashMap<>();

    public Prompts(ArgutusCompanies plugin) {
        this.plugin = plugin;
    }

    public void ask(Player player, String question, Consumer<String> callback) {
        pending.put(player.getUniqueId(), callback);
        player.closeInventory();
        plugin.manager().msg(player, question + " &7(type &fcancel&7 to abort)");
    }

    public boolean pending(Player player) {
        return pending.containsKey(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onChat(AsyncChatEvent event) {
        Consumer<String> callback = pending.remove(event.getPlayer().getUniqueId());
        if (callback == null) {
            return;
        }
        event.setCancelled(true);
        String text = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();
        Player player = event.getPlayer();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if ("cancel".equalsIgnoreCase(text)) {
                plugin.manager().msg(player, "Cancelled.");
                return;
            }
            callback.accept(text);
        });
    }
}
