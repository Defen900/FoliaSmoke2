package ru.smoke;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BrewingStand;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class SmokePlugin extends JavaPlugin implements Listener {

    NamespacedKey typeKey, puffsKey, litKey, herbKey;
    private Herbs herbs;
    // потокобезопасные карты: на Folia игроки обрабатываются в разных потоках
    private final Map<UUID, Long> lastPuff = new ConcurrentHashMap<>();
    private final Map<UUID, Deque<Long>> history = new ConcurrentHashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        typeKey = new NamespacedKey(this, "type");
        puffsKey = new NamespacedKey(this, "puffs");
        litKey = new NamespacedKey(this, "lit");
        herbKey = new NamespacedKey(this, "herb");
        herbs = new Herbs(this);
        getServer().getPluginManager().registerEvents(herbs, this);
        herbs.registerRecipes();
        getServer().getPluginManager().registerEvents(this, this);
        registerRecipes();
    }

    // ---------- предметы ----------

    private ItemStack create(String type) {
        if (type.contains("_")) return herbs.create(type);
        Material material;
        String name;
        int puffs = -1;
        switch (type) {
            case "cigarette" -> { material = Material.STICK; name = "Сигарета"; puffs = getConfig().getInt("cigarette-puffs"); }
            case "vape" -> { material = Material.BLAZE_ROD; name = "Вейп"; puffs = getConfig().getInt("vape-puffs"); }
            case "liquid" -> { material = Material.DRAGON_BREATH; name = "Жидкость для вейпа"; }
            case "hookah" -> { material = Material.BREWING_STAND; name = "Кальян"; }
            default -> { return null; }
        }
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(name, NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false));
        meta.getPersistentDataContainer().set(typeKey, PersistentDataType.STRING, type);
        meta.setMaxStackSize(1);
        if (getConfig().getBoolean("resource-pack")) meta.setItemModel(new NamespacedKey("smoking", type));
        item.setItemMeta(meta);
        if (puffs >= 0) setPuffs(item, puffs);
        return item;
    }

    String typeOf(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(typeKey, PersistentDataType.STRING);
    }

    private int getPuffs(ItemStack item) {
        return item.getItemMeta().getPersistentDataContainer().getOrDefault(puffsKey, PersistentDataType.INTEGER, 0);
    }

    private void setPuffs(ItemStack item, int puffs) {
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(puffsKey, PersistentDataType.INTEGER, puffs);
        meta.lore(List.of(Component.text("Затяжек: " + puffs, NamedTextColor.GRAY)));
        item.setItemMeta(meta);
    }

    private void registerRecipes() {
        ShapelessRecipe cig = new ShapelessRecipe(new NamespacedKey(this, "cigarette"), create("cigarette"));
        cig.addIngredient(Material.PAPER);
        cig.addIngredient(Material.DRIED_KELP);
        Bukkit.addRecipe(cig);

        ShapelessRecipe liquid = new ShapelessRecipe(new NamespacedKey(this, "liquid"), create("liquid"));
        liquid.addIngredient(Material.GLASS_BOTTLE);
        liquid.addIngredient(Material.SUGAR);
        liquid.addIngredient(Material.SWEET_BERRIES);
        Bukkit.addRecipe(liquid);

        ShapedRecipe vape = new ShapedRecipe(new NamespacedKey(this, "vape"), create("vape"));
        vape.shape("G", "R", "I");
        vape.setIngredient('G', Material.GLASS_PANE);
        vape.setIngredient('R', Material.REDSTONE);
        vape.setIngredient('I', Material.IRON_INGOT);
        Bukkit.addRecipe(vape);

        ShapedRecipe hookah = new ShapedRecipe(new NamespacedKey(this, "hookah"), create("hookah"));
        hookah.shape(" G ", " B ", "GOG");
        hookah.setIngredient('G', Material.GLASS);
        hookah.setIngredient('B', Material.BREWING_STAND);
        hookah.setIngredient('O', Material.GOLD_INGOT);
        Bukkit.addRecipe(hookah);
    }

    // ---------- курение ----------

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        Action action = e.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) return;

        Player p = e.getPlayer();
        Block block = e.getClickedBlock();
        boolean main = e.getHand() == EquipmentSlot.HAND;

        if (block != null && hookahAt(block) != null) {
            e.setCancelled(true);
            if (main) useHookah(p, block);
            return;
        }

        ItemStack item = e.getItem();
        String type = typeOf(item);
        if (type == null) return;
        // сундуки, двери и т.п. открываются как обычно
        if (block != null && !p.isSneaking() && block.getType().isInteractable()) return;
        // кальян и семена ставятся, вещества пьются
        if (type.equals("hookah") || type.startsWith("seed_") || type.startsWith("drug_")) return;
        e.setCancelled(true);
        if (!main) return;

        if (type.equals("cigarette")) smokeCigarette(p, item);
        else if (type.equals("vape")) useVape(p, item);
        else if (type.startsWith("joint_")) herbs.smokeJoint(p, item, type.substring(6));
    }

    boolean ready(Player p) {
        long now = System.currentTimeMillis();
        if (now - lastPuff.getOrDefault(p.getUniqueId(), 0L) < getConfig().getLong("cooldown-ms")) return false;
        lastPuff.put(p.getUniqueId(), now);
        return true;
    }

    private void smokeCigarette(Player p, ItemStack item) {
        boolean lit = item.getItemMeta().getPersistentDataContainer().has(litKey);
        if (!lit && getConfig().getBoolean("require-lighter") && !p.getInventory().contains(Material.FLINT_AND_STEEL)) {
            p.sendActionBar(Component.text("Нужно огниво", NamedTextColor.RED));
            return;
        }
        if (!ready(p)) return;
        if (!lit) {
            ItemMeta meta = item.getItemMeta();
            meta.getPersistentDataContainer().set(litKey, PersistentDataType.BYTE, (byte) 1);
            item.setItemMeta(meta);
            p.getWorld().playSound(p.getLocation(), Sound.ITEM_FLINTANDSTEEL_USE, 0.6f, 1.2f);
        }
        int left = getPuffs(item) - 1;
        if (left <= 0) {
            item.setAmount(0);
            p.sendActionBar(Component.text("Сигарета закончилась", NamedTextColor.GRAY));
        } else {
            setPuffs(item, left);
        }
        p.getWorld().playSound(p.getLocation(), Sound.BLOCK_FIRE_EXTINGUISH, 0.15f, 1.6f);
        exhale(p, Particle.CAMPFIRE_COSY_SMOKE, 6, 0.03);
        countPuff(p);
    }

    private void useVape(Player p, ItemStack vape) {
        ItemStack off = p.getInventory().getItemInOffHand();
        if (p.isSneaking() && "liquid".equals(typeOf(off))) {
            setPuffs(vape, getConfig().getInt("vape-puffs"));
            off.setAmount(off.getAmount() - 1);
            p.getWorld().playSound(p.getLocation(), Sound.ITEM_BOTTLE_EMPTY, 1f, 1f);
            return;
        }
        int puffs = getPuffs(vape);
        if (puffs <= 0) {
            p.sendActionBar(Component.text("Пусто. Жидкость в левую руку, Shift + ПКМ", NamedTextColor.RED));
            return;
        }
        if (!ready(p)) return;
        setPuffs(vape, puffs - 1);
        p.getWorld().playSound(p.getLocation(), Sound.BLOCK_BUBBLE_COLUMN_UPWARDS_AMBIENT, 0.8f, 1.5f);
        exhale(p, Particle.CLOUD, 35, 0.12);
        countPuff(p);
    }

    /** Выдох через секунду. Планировщик игрока следует за ним между регионами Folia. */
    private void exhale(Player p, Particle particle, int amount, double speed) {
        p.getScheduler().runDelayed(this, task -> {
            Vector dir = p.getEyeLocation().getDirection();
            Location mouth = p.getEyeLocation().add(dir.clone().multiply(0.35)).subtract(0, 0.15, 0);
            var random = java.util.concurrent.ThreadLocalRandom.current();
            for (int i = 0; i < amount; i++) {
                Vector v = dir.clone().add(new Vector(
                        random.nextDouble(-0.2, 0.2),
                        random.nextDouble(-0.1, 0.2),
                        random.nextDouble(-0.2, 0.2)));
                // count = 0: смещение задаёт направление полёта частицы
                p.getWorld().spawnParticle(particle, mouth, 0, v.getX(), v.getY(), v.getZ(), speed);
            }
        }, null, 20L);
    }

    void countPuff(Player p) {
        long now = System.currentTimeMillis();
        Deque<Long> times = history.computeIfAbsent(p.getUniqueId(), id -> new ArrayDeque<>());
        times.addLast(now);
        while (!times.isEmpty() && now - times.peekFirst() > 60_000) times.removeFirst();
        if (times.size() > getConfig().getInt("cough-after")) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.NAUSEA, 120, 0));
            p.getWorld().playSound(p.getLocation(), Sound.ENTITY_PANDA_SNEEZE, 1f, 0.8f);
            p.sendActionBar(Component.text("*кхе-кхе* Пора сделать перерыв", NamedTextColor.RED));
        }
    }

    // ---------- кальян ----------

    private BrewingStand hookahAt(Block block) {
        if (block.getType() != Material.BREWING_STAND) return null;
        if (block.getState() instanceof BrewingStand stand
                && stand.getPersistentDataContainer().has(typeKey)) return stand;
        return null;
    }

    private void useHookah(Player p, Block block) {
        BrewingStand stand = hookahAt(block);
        int puffs = stand.getPersistentDataContainer().getOrDefault(puffsKey, PersistentDataType.INTEGER, 0);
        ItemStack hand = p.getInventory().getItemInMainHand();
        Location top = block.getLocation().add(0.5, 1.0, 0.5);

        String handType = typeOf(hand);
        if (handType != null && handType.startsWith("dried_")) {
            stand.getPersistentDataContainer().set(herbKey, PersistentDataType.STRING, handType.substring(6));
            stand.update();
            if (p.getGameMode() != GameMode.CREATIVE) hand.setAmount(hand.getAmount() - 1);
            p.sendActionBar(Component.text("Трава в чаше", NamedTextColor.GREEN));
            return;
        }

        if (puffs <= 0) {
            if (hand.getType() != Material.CHARCOAL && hand.getType() != Material.COAL) {
                p.sendActionBar(Component.text("Возьмите уголь и нажмите ПКМ", NamedTextColor.RED));
                return;
            }
            if (p.getGameMode() != GameMode.CREATIVE) hand.setAmount(hand.getAmount() - 1);
            puffs = getConfig().getInt("hookah-puffs-per-coal");
            block.getWorld().playSound(top, Sound.ITEM_FLINTANDSTEEL_USE, 1f, 0.8f);
        } else {
            if (!ready(p)) return;
            puffs--;
            block.getWorld().playSound(top, Sound.BLOCK_BUBBLE_COLUMN_UPWARDS_AMBIENT, 1f, 0.7f);
            block.getWorld().spawnParticle(Particle.SMOKE, top, 12, 0.1, 0.1, 0.1, 0.01);
            exhale(p, Particle.CAMPFIRE_COSY_SMOKE, 25, 0.05);
            String herb = stand.getPersistentDataContainer().get(herbKey, PersistentDataType.STRING);
            if (herb != null) herbs.puff(p, herb);
            else countPuff(p);
            if (puffs <= 0) stand.getPersistentDataContainer().remove(herbKey);
        }
        stand.getPersistentDataContainer().set(puffsKey, PersistentDataType.INTEGER, puffs);
        stand.update();
        p.sendActionBar(Component.text("Затяжек в кальяне: " + puffs, NamedTextColor.GRAY));
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        String type = typeOf(e.getItemInHand());
        if (type == null) return;
        if (type.equals("hookah") && e.getBlockPlaced().getState() instanceof BrewingStand stand) {
            stand.getPersistentDataContainer().set(typeKey, PersistentDataType.STRING, type);
            stand.update();
            if (getConfig().getBoolean("resource-pack")) spawnModel(e.getBlockPlaced());
        }
    }

    // 3D-модель кальяна поверх варочной стойки
    private void spawnModel(Block block) {
        block.getWorld().spawn(block.getLocation().add(0.5, 0.5, 0.5), ItemDisplay.class, display -> {
            display.setItemStack(create("hookah"));
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            display.getPersistentDataContainer().set(typeKey, PersistentDataType.STRING, "hookah-model");
        });
    }

    void removeModel(Block block) {
        Location center = block.getLocation().add(0.5, 0.5, 0.5);
        for (var entity : block.getWorld().getNearbyEntities(center, 0.2, 0.2, 0.2)) {
            if (entity instanceof ItemDisplay && entity.getPersistentDataContainer().has(typeKey)) entity.remove();
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (hookahAt(e.getBlock()) == null) return;
        e.setDropItems(false);
        removeModel(e.getBlock());
        if (e.getPlayer().getGameMode() != GameMode.CREATIVE) {
            e.getBlock().getWorld().dropItemNaturally(e.getBlock().getLocation(), create("hookah"));
        }
    }

    // защита кальяна от взрывов и воронок
    @EventHandler
    public void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(b -> hookahAt(b) != null); }

    @EventHandler
    public void onExplode(BlockExplodeEvent e) { e.blockList().removeIf(b -> hookahAt(b) != null); }

    @EventHandler(ignoreCancelled = true)
    public void onHopper(InventoryMoveItemEvent e) {
        for (var inv : List.of(e.getSource(), e.getDestination())) {
            if (inv.getHolder(false) instanceof BrewingStand stand
                    && stand.getPersistentDataContainer().has(typeKey)) e.setCancelled(true);
        }
    }

    // наши предметы нельзя потратить как обычные палки и стержни
    @EventHandler
    public void onCraft(PrepareItemCraftEvent e) {
        // свои рецепты разрешены
        if (e.getRecipe() instanceof Keyed keyed && keyed.getKey().getNamespace().equals("foliasmoke")) return;
        for (ItemStack item : e.getInventory().getMatrix()) {
            if (typeOf(item) != null) { e.getInventory().setResult(null); return; }
        }
    }

    @EventHandler
    public void onCrafter(CrafterCraftEvent e) {
        if (e.getBlock().getState() instanceof org.bukkit.block.Crafter crafter) {
            for (ItemStack item : crafter.getInventory().getContents()) {
                if (typeOf(item) != null) { e.setCancelled(true); return; }
            }
        }
    }

    // ---------- команда ----------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length < 1) return false;
        ItemStack item = create(args[0].toLowerCase(Locale.ROOT));
        Player target = args.length > 1 ? Bukkit.getPlayerExact(args[1])
                : sender instanceof Player self ? self : null;
        if (item == null || target == null) return false;
        // инвентарь меняем только в потоке этого игрока
        target.getScheduler().run(this, task -> target.getInventory().addItem(item), null);
        return true;
    }
}
