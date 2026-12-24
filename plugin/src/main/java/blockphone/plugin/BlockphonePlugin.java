package blockphone.plugin;

import blockphone.common.Proto;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

public final class BlockphonePlugin extends JavaPlugin implements Listener, PluginMessageListener {
    private static final String CHANNEL = Proto.NAMESPACE + ":" + Proto.PATH;
    private final Map<UUID, Hub.Endpoint> phones = new ConcurrentHashMap<>();
    private Hub hub;
    private WebServer web;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        try {
            hub = new Hub(getDataFolder().toPath().resolve("data.json"), System::currentTimeMillis);
        } catch (IOException | RuntimeException e) {
            // Nicht mit leerem Stand starten, sonst würde das nächste Speichern die Daten überschreiben.
            getLogger().log(Level.SEVERE, "data.json ist nicht lesbar, Blockphone bleibt aus", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        getServer().getMessenger().registerIncomingPluginChannel(this, CHANNEL, this);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getOnlinePlayers().forEach(this::know);
        getServer().getScheduler().runTaskTimer(this, hub::tick, 20, 20);
        getServer().getScheduler().runTaskTimerAsynchronously(this, this::save, 200, 200);
        if (getConfig().getBoolean("web.enabled")) {
            web = new WebServer(new InetSocketAddress(getConfig().getString("web.bind", "127.0.0.1"),
                    getConfig().getInt("web.port", 8790)), hub, getLogger());
            web.start();
        }
    }

    @Override
    public void onDisable() {
        if (web != null) {
            try {
                web.stop(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (hub != null) save();
    }

    private void save() {
        try {
            hub.save();
        } catch (IOException e) {
            getLogger().log(Level.SEVERE, "Blockphone-Daten konnten nicht gespeichert werden", e);
        }
    }

    private void know(Player p) {
        URL skin = p.getPlayerProfile().getTextures().getSkin();
        hub.know(p.getUniqueId().toString(), p.getName(),
                skin == null ? "" : skin.toString().replace("http://", "https://"));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        know(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Hub.Endpoint phone = phones.remove(e.getPlayer().getUniqueId());
        if (phone != null) hub.leave(phone);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player p, byte[] frame) {
        Hub.Endpoint phone = phones.get(p.getUniqueId());
        if (phone == null) {
            // Die erste Nachricht der Mod meldet das Handy an, ihr Inhalt ist egal.
            Hub.Endpoint fresh = f -> p.sendPluginMessage(this, CHANNEL, f);
            phones.put(p.getUniqueId(), fresh);
            know(p);
            hub.join(p.getUniqueId().toString(), fresh);
            return;
        }
        hub.receive(phone, frame);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            // Nur die Konsole darf Codes für andere ausstellen, sie hat ohnehin vollen Zugriff.
            Player other = sender instanceof ConsoleCommandSender && args.length == 1 ? getServer().getPlayerExact(args[0]) : null;
            sender.sendMessage(Component.text(other == null ? "In der Konsole: phone <Spieler, der online ist>"
                    : "Code für " + other.getName() + ": " + hub.newCode(other.getUniqueId().toString())));
            return true;
        }
        know(p);
        String code = hub.newCode(p.getUniqueId().toString());
        String page = getConfig().getString("web.page", ""), address = getConfig().getString("web.address", "");
        p.sendMessage(Component.text("Dein Handy-Code: " + code + " (5 Minuten gültig, nicht weitergeben)"));
        if (!page.isBlank() && !address.isBlank()) {
            String link = page + "#" + URLEncoder.encode(address + "|" + code, StandardCharsets.UTF_8);
            p.sendMessage(Component.text("Web-App öffnen").clickEvent(ClickEvent.openUrl(link)));
        }
        return true;
    }
}
