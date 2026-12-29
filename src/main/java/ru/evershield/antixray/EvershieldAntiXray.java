package ru.evershield.antixray;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * EvershieldAntiXray — защита от X-Ray на движке Paper anti-xray: настраивает
 * paper-world-defaults.yml (новые руды, блоки-заменители, режимы 1/2/3), даёт русское меню /ax menu
 * и оповещает о подозрительной добыче руд.
 */
public final class EvershieldAntiXray extends JavaPlugin implements Listener, TabCompleter {

  private static final LegacyComponentSerializer LEG =
      LegacyComponentSerializer.builder()
          .character('§')
          .hexColors()
          .useUnusualXRepeatedCharacterHexFormat()
          .build();

  private static final List<String> DEFAULT_HIDDEN =
      List.of(
          "copper_ore",
          "deepslate_copper_ore",
          "raw_copper_block",
          "gold_ore",
          "deepslate_gold_ore",
          "iron_ore",
          "deepslate_iron_ore",
          "raw_iron_block",
          "coal_ore",
          "deepslate_coal_ore",
          "lapis_ore",
          "deepslate_lapis_ore",
          "mossy_cobblestone",
          "obsidian",
          "chest",
          "diamond_ore",
          "deepslate_diamond_ore",
          "redstone_ore",
          "deepslate_redstone_ore",
          "clay",
          "emerald_ore",
          "deepslate_emerald_ore",
          "ender_chest",
          "ancient_debris",
          "nether_gold_ore",
          "nether_quartz_ore");

  private static final List<String> DEFAULT_REPLACE =
      List.of(
          "stone",
          "deepslate",
          "tuff",
          "andesite",
          "granite",
          "diorite",
          "dirt",
          "gravel",
          "netherrack");

  private static final Set<Material> VALUABLE =
      EnumSet.of(
          Material.DIAMOND_ORE,
          Material.DEEPSLATE_DIAMOND_ORE,
          Material.ANCIENT_DEBRIS,
          Material.EMERALD_ORE,
          Material.DEEPSLATE_EMERALD_ORE,
          Material.GOLD_ORE,
          Material.DEEPSLATE_GOLD_ORE,
          Material.REDSTONE_ORE,
          Material.DEEPSLATE_REDSTONE_ORE,
          Material.LAPIS_ORE,
          Material.DEEPSLATE_LAPIS_ORE);

  private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

  private final Map<UUID, Deque<Long>> oreTimes = new HashMap<>();
  private final Map<UUID, Long> lastAlert = new HashMap<>();

  private int engineMode;
  private int maxBlockHeight;
  private int updateRadius;
  private boolean lavaObscures;
  private boolean usePermission;
  private List<String> hiddenBlocks;
  private List<String> replacementBlocks;
  private boolean alertsEnabled;
  private int alertThreshold;
  private long alertWindowMs;
  private long alertCooldownMs;

  @Override
  public void onEnable() {
    saveDefaultConfig();
    loadSettings();
    getServer().getPluginManager().registerEvents(this, this);
    if (getCommand("antixray") != null) getCommand("antixray").setTabCompleter(this);

    boolean activeBefore = isPaperActiveWithMode();
    boolean ok = applyPaperConfig();
    if (ok && !activeBefore) {
      getLogger()
          .warning(
              "Paper anti-xray настроен (режим "
                  + engineMode
                  + "). Перезапустите сервер, чтобы защита заработала.");
    } else if (ok) {
      getLogger()
          .info(
              "Paper anti-xray активен: режим "
                  + engineMode
                  + ", скрытых блоков "
                  + hiddenBlocks.size()
                  + ".");
    }
    getLogger().info("EvershieldAntiXray включён: /ax menu — меню настроек.");
  }

  private static Component c(String s) {
    return LEG.deserialize(s);
  }

  private void loadSettings() {
    reloadConfig();
    engineMode = Math.max(1, Math.min(3, getConfig().getInt("engine-mode", 2)));
    lavaObscures = getConfig().getBoolean("lava-obscures", true);
    maxBlockHeight = getConfig().getInt("max-block-height", 64);
    updateRadius = Math.max(0, Math.min(4, getConfig().getInt("update-radius", 2)));
    usePermission = getConfig().getBoolean("use-permission", false);
    hiddenBlocks = new ArrayList<>(getConfig().getStringList("hidden-blocks"));
    if (hiddenBlocks.isEmpty()) hiddenBlocks = new ArrayList<>(DEFAULT_HIDDEN);
    replacementBlocks = new ArrayList<>(getConfig().getStringList("replacement-blocks"));
    if (replacementBlocks.isEmpty()) replacementBlocks = new ArrayList<>(DEFAULT_REPLACE);
    alertsEnabled = getConfig().getBoolean("alerts.enabled", true);
    alertThreshold = Math.max(1, getConfig().getInt("alerts.ore-threshold", 25));
    alertWindowMs = Math.max(1, getConfig().getLong("alerts.window-minutes", 10)) * 60000L;
    alertCooldownMs = Math.max(0, getConfig().getLong("alerts.cooldown-minutes", 5)) * 60000L;
  }

  private void saveSettings() {
    getConfig().set("engine-mode", engineMode);
    getConfig().set("lava-obscures", lavaObscures);
    getConfig().set("max-block-height", maxBlockHeight);
    getConfig().set("update-radius", updateRadius);
    getConfig().set("use-permission", usePermission);
    getConfig().set("hidden-blocks", hiddenBlocks);
    getConfig().set("replacement-blocks", replacementBlocks);
    getConfig().set("alerts.enabled", alertsEnabled);
    getConfig().set("alerts.ore-threshold", alertThreshold);
    saveConfig();
  }

  private File paperFile() {
    return new File(Bukkit.getWorldContainer(), "config/paper-world-defaults.yml");
  }

  private boolean isPaperActiveWithMode() {
    File f = paperFile();
    if (!f.exists()) return false;
    try {
      YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
      String b = "anticheat.anti-xray";
      return y.getBoolean(b + ".enabled", false) && y.getInt(b + ".engine-mode", 1) == engineMode;
    } catch (Exception ex) {
      return false;
    }
  }

  private boolean paperEnabled() {
    File f = paperFile();
    if (!f.exists()) return false;
    try {
      YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
      return y.getBoolean("anticheat.anti-xray.enabled", false);
    } catch (Exception ex) {
      return false;
    }
  }

  private boolean applyPaperConfig() {
    File f = paperFile();
    if (!f.exists()) {
      getLogger()
          .warning(
              "Не найден config/paper-world-defaults.yml — настройки Paper anti-xray не"
                  + " применены.");
      return false;
    }
    try {
      YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
      String b = "anticheat.anti-xray";
      if (!y.contains(b)) {
        getLogger().warning("В paper-world-defaults.yml нет секции anticheat.anti-xray.");
        return false;
      }
      File bak = new File(f.getParentFile(), f.getName() + ".bak-antixray");
      if (!bak.exists()) Files.copy(f.toPath(), bak.toPath(), StandardCopyOption.REPLACE_EXISTING);
      y.set(b + ".enabled", true);
      y.set(b + ".engine-mode", engineMode);
      y.set(b + ".hidden-blocks", hiddenBlocks);
      y.set(b + ".replacement-blocks", replacementBlocks);
      y.set(b + ".lava-obscures", lavaObscures);
      y.set(b + ".max-block-height", maxBlockHeight);
      y.set(b + ".update-radius", updateRadius);
      y.set(b + ".use-permission", usePermission);
      y.save(f);
      return true;
    } catch (Exception ex) {
      getLogger().severe("Не удалось обновить paper-world-defaults.yml: " + ex.getMessage());
      return false;
    }
  }

  private boolean setPaperEnabled(boolean enabled) {
    File f = paperFile();
    if (!f.exists()) return false;
    try {
      YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
      y.set("anticheat.anti-xray.enabled", enabled);
      y.save(f);
      return true;
    } catch (Exception ex) {
      return false;
    }
  }

  // ------------------------------------------------------------------ command

  @Override
  public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
    if (!command.getName().equalsIgnoreCase("antixray")) return false;
    if (!sender.hasPermission("evershield.antixray.admin")) {
      sender.sendMessage(c("§cУ вас нет прав на управление анти-XRay."));
      return true;
    }
    String sub = args.length == 0 ? "menu" : args[0].toLowerCase(Locale.ROOT);
    switch (sub) {
      case "menu" -> {
        if (!(sender instanceof Player p)) {
          sendStatus(sender);
          return true;
        }
        openMenu(p);
      }
      case "status" -> sendStatus(sender);
      case "on" -> {
        boolean ok = setPaperEnabled(true);
        sender.sendMessage(
            c(
                ok
                    ? "§aAnti-Xray включён в файле Paper. §eПерезапусти сервер, чтобы изменения"
                          + " применились."
                    : "§cНе удалось изменить config/paper-world-defaults.yml."));
      }
      case "off" -> {
        boolean ok = setPaperEnabled(false);
        sender.sendMessage(
            c(
                ok
                    ? "§cAnti-Xray выключен в файле Paper. §eПерезапусти сервер, чтобы изменения"
                          + " применились."
                    : "§cНе удалось изменить config/paper-world-defaults.yml."));
      }
      case "mode" -> {
        if (args.length < 2) {
          sender.sendMessage(c("§cИспользование: §f/ax mode <1|2|3>"));
          return true;
        }
        try {
          int m = Integer.parseInt(args[1]);
          if (m < 1 || m > 3) throw new NumberFormatException();
          engineMode = m;
          saveSettings();
          boolean ok = applyPaperConfig();
          sender.sendMessage(
              c(
                  ok
                      ? "§aРежим anti-xray: §f"
                          + m
                          + "§a. §eПерезапусти сервер, чтобы изменения применились."
                      : "§cНе удалось обновить config/paper-world-defaults.yml."));
        } catch (NumberFormatException ex) {
          sender.sendMessage(c("§cРежим должен быть числом 1, 2 или 3."));
        }
      }
      case "fix" -> {
        engineMode = 2;
        lavaObscures = true;
        hiddenBlocks = new ArrayList<>(DEFAULT_HIDDEN);
        replacementBlocks = new ArrayList<>(DEFAULT_REPLACE);
        saveSettings();
        boolean ok = applyPaperConfig();
        sender.sendMessage(
            c(
                ok
                    ? "§aПрименены рекомендуемые настройки anti-xray (режим 2, расширенные списки"
                          + " руд). §eПерезапусти сервер."
                    : "§cНе удалось обновить config/paper-world-defaults.yml."));
      }
      case "reload" -> {
        loadSettings();
        applyPaperConfig();
        sender.sendMessage(c("§aКонфиг EvershieldAntiXray перечитан и применён к файлу Paper."));
      }
      case "suspects", "stats" -> sendSuspects(sender);
      case "help" -> sendHelp(sender);
      default -> sender.sendMessage(c("§cНеизвестная команда. Используй §f/ax help§c."));
    }
    return true;
  }

  @Override
  public List<String> onTabComplete(
      CommandSender sender, Command command, String alias, String[] args) {
    if (args.length == 1) {
      String pref = args[0].toLowerCase(Locale.ROOT);
      List<String> out = new ArrayList<>();
      for (String s :
          List.of("menu", "status", "on", "off", "mode", "fix", "reload", "suspects", "help")) {
        if (s.startsWith(pref)) out.add(s);
      }
      return out;
    }
    if (args.length == 2 && args[0].equalsIgnoreCase("mode")) {
      return List.of("1", "2", "3");
    }
    return List.of();
  }

  private void sendHelp(CommandSender s) {
    s.sendMessage(c("§a§lEvershieldAntiXray — защита от X-Ray"));
    s.sendMessage(c("§7• §f/ax menu §7— открыть меню настроек"));
    s.sendMessage(c("§7• §f/ax status §7— текущий статус защиты"));
    s.sendMessage(c("§7• §f/ax on §7/ §f/ax off §7— включить / выключить анти-XRay"));
    s.sendMessage(c("§7• §f/ax mode <1|2|3> §7— выбрать режим движка Paper"));
    s.sendMessage(c("§7• §f/ax fix §7— применить рекомендуемые настройки (режим 2)"));
    s.sendMessage(c("§7• §f/ax suspects §7— игроки с подозрительной добычей руд"));
    s.sendMessage(c("§7• §f/ax reload §7— перечитать конфиг плагина"));
  }

  private void sendStatus(CommandSender s) {
    boolean en = paperEnabled();
    s.sendMessage(c("§a§lAnti-XRay Evershield"));
    s.sendMessage(c("§7Статус Paper: " + (en ? "§aвключён" : "§cвыключен")));
    s.sendMessage(c("§7Режим движка: §f" + engineMode + " §7(" + modeDesc(engineMode) + ")"));
    s.sendMessage(
        c(
            "§7Скрываемых блоков: §f"
                + hiddenBlocks.size()
                + " §7| заменяющих: §f"
                + replacementBlocks.size()));
    s.sendMessage(
        c(
            "§7Скрытие под лавой: "
                + (lavaObscures ? "§aда" : "§cнет")
                + " §7| макс. высота: §f"
                + maxBlockHeight));
    s.sendMessage(
        c(
            "§7Обнаружение руд: "
                + (alertsEnabled ? "§aвкл" : "§cвыкл")
                + " §7(порог §f"
                + alertThreshold
                + " §7за §f"
                + (alertWindowMs / 60000)
                + " мин§7)"));
    s.sendMessage(
        c("§eИзменения в paper-world-defaults.yml применяются после перезапуска сервера."));
  }

  private static String modeDesc(int mode) {
    return switch (mode) {
      case 1 -> "лёгкий";
      case 2 -> "рекомендуемый";
      case 3 -> "максимальный";
      default -> "?";
    };
  }

  private void sendSuspects(CommandSender s) {
    long now = System.currentTimeMillis();
    List<String> lines = new ArrayList<>();
    for (Player pl : Bukkit.getOnlinePlayers()) {
      Deque<Long> q = oreTimes.get(pl.getUniqueId());
      if (q == null) continue;
      int cnt = 0;
      for (long t : q) if (now - t <= alertWindowMs) cnt++;
      if (cnt > 0) lines.add("§e" + pl.getName() + " §7— §f" + cnt + " §7ценных руд");
    }
    if (lines.isEmpty()) {
      s.sendMessage(c("§aПодозрительных игроков нет."));
      return;
    }
    s.sendMessage(c("§a§lДобыча ценных руд за " + (alertWindowMs / 60000) + " мин:"));
    for (String l : lines) s.sendMessage(c("§7• " + l));
  }

  // ------------------------------------------------------------------ menu

  private static class Holder implements InventoryHolder {
    Inventory inv;

    @Override
    public Inventory getInventory() {
      return inv;
    }
  }

  private ItemStack item(Material mat, String name, String... lore) {
    ItemStack it = new ItemStack(mat);
    ItemMeta meta = it.getItemMeta();
    if (meta != null) {
      meta.displayName(c(name));
      if (lore.length > 0) {
        List<Component> l = new ArrayList<>();
        for (String s : lore) l.add(c(s));
        meta.lore(l);
      }
      it.setItemMeta(meta);
    }
    return it;
  }

  private void openMenu(Player p) {
    Holder h = new Holder();
    Inventory inv = Bukkit.createInventory(h, 27, c("§8Anti-XRay: настройки"));
    h.inv = inv;
    ItemStack glass = item(Material.GRAY_STAINED_GLASS_PANE, " ");
    for (int i = 0; i < 27; i++) {
      int row = i / 9, col = i % 9;
      if (row == 0 || row == 2 || col == 0 || col == 8) inv.setItem(i, glass);
    }
    boolean en = paperEnabled();
    inv.setItem(
        10,
        item(
            Material.PAPER,
            "§a§lСтатус",
            "§7Сейчас в Paper: " + (en ? "§aвключён" : "§cвыключен"),
            "§7Режим: §f" + engineMode + " §7(" + modeDesc(engineMode) + ")",
            "§7Скрываемых блоков: §f" + hiddenBlocks.size(),
            "§7Блоков-заменителей: §f" + replacementBlocks.size(),
            "§7Обнаружение руд: " + (alertsEnabled ? "§aвкл" : "§cвыкл"),
            "§eИзменения применяются после перезапуска сервера."));
    inv.setItem(
        11,
        item(
            Material.LIME_DYE,
            "§a§lВключить защиту",
            "§7Включить anti-xray в конфиге Paper.",
            "§7Скрывает руды и контейнеры от X-Ray.",
            "§7После нажатия перезапусти сервер."));
    inv.setItem(
        12,
        item(
            Material.RED_DYE,
            "§c§lВыключить защиту",
            "§7Выключить anti-xray (не рекомендуется).",
            "§7После нажатия перезапусти сервер."));
    inv.setItem(
        13,
        item(
            Material.COAL_ORE,
            "§e§lРежим 1 — лёгкий",
            "§7Скрывает руды за камнем.",
            "§7Минимальная нагрузка, слабее защита."));
    inv.setItem(
        14,
        item(
            Material.DIAMOND_ORE,
            "§a§lРежим 2 — рекомендуемый",
            "§7Скрывает руды и подставляет ложные блоки.",
            "§7Лучший баланс защиты и производительности."));
    inv.setItem(
        15,
        item(
            Material.ANCIENT_DEBRIS,
            "§6§lРежим 3 — максимальный",
            "§7Постоянная обфускация руд рядом с игроком.",
            "§7Сильнее защищает, но нагружает сервер."));
    inv.setItem(
        16,
        item(
            Material.EMERALD,
            "§a§lРекомендуемые настройки",
            "§7Включить режим 2, скрытие под лавой,",
            "§7полные списки руд и блоков-заменителей."));
    inv.setItem(22, item(Material.BARRIER, "§c§lЗакрыть", "§7Закрыть меню."));
    p.openInventory(inv);
  }

  @EventHandler
  public void onDrag(InventoryDragEvent e) {
    if (e.getView().getTopInventory().getHolder() instanceof Holder) e.setCancelled(true);
  }

  @EventHandler
  public void onClick(InventoryClickEvent e) {
    if (!(e.getView().getTopInventory().getHolder() instanceof Holder)) return;
    e.setCancelled(true);
    if (!(e.getWhoClicked() instanceof Player p)) return;
    if (e.getClickedInventory() == null
        || !e.getClickedInventory().equals(e.getView().getTopInventory())) return;
    int slot = e.getRawSlot();
    switch (slot) {
      case 11 -> {
        boolean ok = setPaperEnabled(true);
        p.sendMessage(
            c(
                ok
                    ? "§aAnti-xray включён. §eПерезапусти сервер."
                    : "§cНе удалось изменить конфиг Paper."));
        openMenu(p);
      }
      case 12 -> {
        boolean ok = setPaperEnabled(false);
        p.sendMessage(
            c(
                ok
                    ? "§cAnti-xray выключен. §eПерезапусти сервер."
                    : "§cНе удалось изменить конфиг Paper."));
        openMenu(p);
      }
      case 13, 14, 15 -> {
        engineMode = slot - 12;
        saveSettings();
        boolean ok = applyPaperConfig();
        p.sendMessage(
            c(
                ok
                    ? "§aВключён режим §f" + engineMode + "§a. §eПерезапусти сервер."
                    : "§cНе удалось изменить конфиг Paper."));
        openMenu(p);
      }
      case 16 -> {
        engineMode = 2;
        lavaObscures = true;
        hiddenBlocks = new ArrayList<>(DEFAULT_HIDDEN);
        replacementBlocks = new ArrayList<>(DEFAULT_REPLACE);
        saveSettings();
        boolean ok = applyPaperConfig();
        p.sendMessage(
            c(
                ok
                    ? "§aПрименены рекомендуемые настройки anti-xray. §eПерезапусти сервер."
                    : "§cНе удалось изменить конфиг Paper."));
        openMenu(p);
      }
      case 22 -> p.closeInventory();
    }
  }

  // ------------------------------------------------------------------ detection

  @EventHandler
  public void onBreak(BlockBreakEvent e) {
    if (!alertsEnabled) return;
    Player p = e.getPlayer();
    if (p.getGameMode() == GameMode.CREATIVE) return;
    if (!VALUABLE.contains(e.getBlock().getType())) return;
    long now = System.currentTimeMillis();
    Deque<Long> q = oreTimes.computeIfAbsent(p.getUniqueId(), k -> new ArrayDeque<>());
    q.addLast(now);
    while (!q.isEmpty() && now - q.peekFirst() > alertWindowMs) q.pollFirst();
    int count = q.size();
    if (count < alertThreshold) return;
    long last = lastAlert.getOrDefault(p.getUniqueId(), 0L);
    if (now - last < alertCooldownMs) return;
    lastAlert.put(p.getUniqueId(), now);
    Location l = e.getBlock().getLocation();
    int mins = (int) (alertWindowMs / 60000);
    String alert =
        "§c[AntiXRay] §e"
            + p.getName()
            + " §fдобыл §e"
            + count
            + " §fценных руд за §e"
            + mins
            + " мин§f. §7Координаты: §f"
            + l.getBlockX()
            + ", "
            + l.getBlockY()
            + ", "
            + l.getBlockZ();
    for (Player pl : Bukkit.getOnlinePlayers()) {
      if (pl.hasPermission("evershield.antixray.alerts")) pl.sendMessage(c(alert));
    }
    getLogger()
        .warning(
            "Подозрение на X-Ray: "
                + p.getName()
                + " добыл "
                + count
                + " ценных руд за "
                + mins
                + " мин (координаты "
                + l.getBlockX()
                + ", "
                + l.getBlockY()
                + ", "
                + l.getBlockZ()
                + ")");
    try {
      File log = new File(getDataFolder(), "alerts.log");
      if (!log.getParentFile().exists()) log.getParentFile().mkdirs();
      Files.writeString(
          log.toPath(),
          "["
              + TIME_FMT.format(LocalDateTime.now())
              + "] "
              + p.getName()
              + " — "
              + count
              + " руд за "
              + mins
              + " мин, координаты "
              + l.getBlockX()
              + ", "
              + l.getBlockY()
              + ", "
              + l.getBlockZ()
              + System.lineSeparator(),
          StandardCharsets.UTF_8,
          StandardOpenOption.CREATE,
          StandardOpenOption.APPEND);
    } catch (Exception ignored) {
    }
  }
}
