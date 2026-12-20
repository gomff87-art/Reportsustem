package ru.customreports;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;

public class CustomReports extends JavaPlugin implements TabExecutor {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private record Report(int id, String reporter, String target, String reason, long time) {}

    private final Map<Integer, Report> reports = new LinkedHashMap<>();
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private File dataFile;
    private int nextId = 1;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        dataFile = new File(getDataFolder(), "reports.yml");
        load();
        Objects.requireNonNull(getCommand("report")).setExecutor(this);
        Objects.requireNonNull(getCommand("reports")).setExecutor(this);
    }

    @Override
    public void onDisable() {
        save();
    }

    // ---------- Команды ----------

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (cmd.getName().equalsIgnoreCase("report")) {
            handleReport(sender, args);
        } else {
            handleReports(sender, args);
        }
        return true;
    }

    private void handleReport(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Только для игроков.");
            return;
        }
        if (!player.hasPermission("customreports.use")) {
            msg(player, "no-permission");
            return;
        }
        if (args.length < 2) {
            msg(player, "usage-report");
            return;
        }

        String targetName = args[0];
        OfflinePlayer target = Bukkit.getPlayerExact(targetName);
        if (target == null) {
            OfflinePlayer off = Bukkit.getOfflinePlayerIfCached(targetName);
            if (off != null && off.hasPlayedBefore()) target = off;
        }
        if (target == null || target.getName() == null) {
            msg(player, "player-not-found", Placeholder.unparsed("target", targetName));
            return;
        }
        if (target.getUniqueId().equals(player.getUniqueId())) {
            msg(player, "self-report");
            return;
        }

        String reason = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim();
        int min = getConfig().getInt("settings.min-reason-length", 5);
        int max = getConfig().getInt("settings.max-reason-length", 100);
        if (reason.length() < min) {
            msg(player, "reason-short", Placeholder.unparsed("min", String.valueOf(min)));
            return;
        }
        if (reason.length() > max) {
            msg(player, "reason-long", Placeholder.unparsed("max", String.valueOf(max)));
            return;
        }

        if (!player.hasPermission("customreports.bypass-cooldown")) {
            long cd = getConfig().getLong("settings.cooldown-seconds", 60) * 1000L;
            long left = cooldowns.getOrDefault(player.getUniqueId(), 0L) + cd - System.currentTimeMillis();
            if (left > 0) {
                msg(player, "cooldown", Placeholder.unparsed("seconds", String.valueOf((left + 999) / 1000)));
                return;
            }
        }

        String realTarget = target.getName();
        if (getConfig().getBoolean("settings.block-duplicates", true)) {
            boolean dup = reports.values().stream().anyMatch(r ->
                    r.reporter().equalsIgnoreCase(player.getName()) && r.target().equalsIgnoreCase(realTarget));
            if (dup) {
                msg(player, "duplicate");
                return;
            }
        }

        Report report = new Report(nextId++, player.getName(), realTarget, reason, System.currentTimeMillis());
        reports.put(report.id(), report);
        cooldowns.put(player.getUniqueId(), System.currentTimeMillis());
        save();

        msg(player, "sent", placeholders(report));

        Sound sound = null;
        try {
            sound = Sound.valueOf(getConfig().getString("settings.notify-sound", "ENTITY_EXPERIENCE_ORB_PICKUP"));
        } catch (IllegalArgumentException ignored) {}
        for (Player admin : Bukkit.getOnlinePlayers()) {
            if (admin.hasPermission("customreports.admin")) {
                msg(admin, "admin-notify", placeholders(report));
                if (sound != null) admin.playSound(admin.getLocation(), sound, 1f, 1f);
            }
        }
    }

    private void handleReports(CommandSender sender, String[] args) {
        if (!sender.hasPermission("customreports.admin")) {
            msg(sender, "no-permission");
            return;
        }
        String sub = args.length == 0 ? "list" : args[0].toLowerCase();
        switch (sub) {
            case "list" -> {
                if (reports.isEmpty()) {
                    msg(sender, "list-empty");
                    return;
                }
                msg(sender, "list-header", Placeholder.unparsed("count", String.valueOf(reports.size())));
                for (Report r : reports.values()) msg(sender, "list-entry", placeholders(r));
            }
            case "close" -> {
                Report r = byId(sender, args);
                if (r == null) return;
                reports.remove(r.id());
                save();
                msg(sender, "closed", placeholders(r));
                Player reporter = Bukkit.getPlayerExact(r.reporter());
                if (reporter != null) msg(reporter, "closed-notify-reporter", placeholders(r));
            }
            case "tp" -> {
                if (!(sender instanceof Player admin)) {
                    sender.sendMessage("Только для игроков.");
                    return;
                }
                Report r = byId(sender, args);
                if (r == null) return;
                Player target = Bukkit.getPlayerExact(r.target());
                if (target == null) {
                    msg(sender, "tp-offline", placeholders(r));
                    return;
                }
                admin.teleportAsync(target.getLocation());
                msg(sender, "tp-ok", placeholders(r));
            }
            case "reload" -> {
                reloadConfig();
                msg(sender, "reloaded");
            }
            default -> msg(sender, "list-empty");
        }
    }

    private Report byId(CommandSender sender, String[] args) {
        if (args.length < 2) {
            msg(sender, "not-found", Placeholder.unparsed("id", "?"));
            return null;
        }
        try {
            Report r = reports.get(Integer.parseInt(args[1]));
            if (r != null) return r;
        } catch (NumberFormatException ignored) {}
        msg(sender, "not-found", Placeholder.unparsed("id", args[1]));
        return null;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        List<String> out = new ArrayList<>();
        if (cmd.getName().equalsIgnoreCase("report")) {
            if (args.length == 1) {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    if (p.getName().toLowerCase().startsWith(args[0].toLowerCase())) out.add(p.getName());
                }
            }
        } else if (sender.hasPermission("customreports.admin")) {
            if (args.length == 1) {
                for (String s : List.of("list", "close", "tp", "reload")) {
                    if (s.startsWith(args[0].toLowerCase())) out.add(s);
                }
            } else if (args.length == 2 && (args[0].equalsIgnoreCase("close") || args[0].equalsIgnoreCase("tp"))) {
                for (Integer id : reports.keySet()) out.add(String.valueOf(id));
            }
        }
        return out;
    }

    // ---------- Сообщения ----------

    private TagResolver placeholders(Report r) {
        return TagResolver.resolver(
                Placeholder.unparsed("id", String.valueOf(r.id())),
                Placeholder.unparsed("reporter", r.reporter()),
                Placeholder.unparsed("target", r.target()),
                Placeholder.unparsed("reason", r.reason())
        );
    }

    private void msg(CommandSender to, String key, TagResolver... resolvers) {
        String raw = getConfig().getString("messages." + key, key);
        String prefix = getConfig().getString("messages.prefix", "");
        Component c = MM.deserialize(prefix + raw, TagResolver.resolver(resolvers));
        to.sendMessage(c);
    }

    // ---------- Хранилище ----------

    private void load() {
        reports.clear();
        if (!dataFile.exists()) return;
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(dataFile);
        nextId = yml.getInt("next-id", 1);
        ConfigurationSection sec = yml.getConfigurationSection("reports");
        if (sec == null) return;
        for (String key : sec.getKeys(false)) {
            ConfigurationSection s = sec.getConfigurationSection(key);
            if (s == null) continue;
            int id = Integer.parseInt(key);
            reports.put(id, new Report(id, s.getString("reporter", "?"), s.getString("target", "?"),
                    s.getString("reason", ""), s.getLong("time")));
        }
    }

    private void save() {
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("next-id", nextId);
        for (Report r : reports.values()) {
            String p = "reports." + r.id() + ".";
            yml.set(p + "reporter", r.reporter());
            yml.set(p + "target", r.target());
            yml.set(p + "reason", r.reason());
            yml.set(p + "time", r.time());
        }
        try {
            getDataFolder().mkdirs();
            yml.save(dataFile);
        } catch (IOException e) {
            getLogger().severe("Не удалось сохранить reports.yml: " + e.getMessage());
        }
    }
}
