package ru.smoke;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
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
import org.bukkit.event.player.PlayerItemConsumeEvent;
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

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class SmokePlugin extends JavaPlugin implements Listener {

    NamespacedKey typeKey, puffsKey, litKey, herbKey;
    private Herbs herbs;
    private Plants plants;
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
        plants = new Plants(this);
        getServer().getPluginManager().registerEvents(plants, this);
        herbs.registerRecipes();
        getServer().getPluginManager().registerEvents(this, this);
        registerRecipes();
    }

    /** Создать наш предмет по id (для других классов плагина). */
    ItemStack createItem(String type) { return create(type); }

    boolean hasPlant(Block b) { return plants.plantAt(b) != null; }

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
            case "snusice" -> { material = Material.CLAY_BALL; name = "Снюс «Arctic Ice»"; puffs = getConfig().getInt("snus-pouches", 20); }
            case "snusberry" -> { material = Material.CLAY_BALL; name = "Снюс «Berry Blast»"; puffs = getConfig().getInt("snus-pouches", 20); }
            case "snus" -> { material = Material.CLAY_BALL; name = "Снюс «Tropic Mix»"; puffs = getConfig().getInt("snus-pouches", 20); }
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
        meta.lore(List.of(Component.text((typeOf(item) != null && typeOf(item).startsWith("snus") ? "Шайб: " : "Затяжек: ") + puffs, NamedTextColor.GRAY)));
        item.setItemMeta(meta);
    }

    private void registerRecipes() {
        ShapelessRecipe cig = new ShapelessRecipe(new NamespacedKey(this, "cigarette"), create("cigarette"));
        cig.addIngredient(Material.PAPER);
        cig.addIngredient(Material.DRIED_KELP);
        Bukkit.addRecipe(cig);

        ShapelessRecipe snus = new ShapelessRecipe(new NamespacedKey(this, "snus"), create("snus"));
        snus.addIngredient(Material.IRON_NUGGET);
        snus.addIngredient(Material.PAPER);
        snus.addIngredient(Material.DRIED_KELP);
        snus.addIngredient(Material.SUGAR);
        Bukkit.addRecipe(snus);

        ShapelessRecipe snusIce = new ShapelessRecipe(new NamespacedKey(this, "snusice"), create("snusice"));
        snusIce.addIngredient(Material.IRON_NUGGET);
        snusIce.addIngredient(Material.PAPER);
        snusIce.addIngredient(Material.DRIED_KELP);
        snusIce.addIngredient(Material.SNOWBALL);
        Bukkit.addRecipe(snusIce);

        ShapelessRecipe snusBerry = new ShapelessRecipe(new NamespacedKey(this, "snusberry"), create("snusberry"));
        snusBerry.addIngredient(Material.IRON_NUGGET);
        snusBerry.addIngredient(Material.PAPER);
        snusBerry.addIngredient(Material.DRIED_KELP);
        snusBerry.addIngredient(Material.SWEET_BERRIES);
        Bukkit.addRecipe(snusBerry);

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
        // снюс: ПКМ = шайба под губу
        if (type.startsWith("snus")) {
            e.setCancelled(true);
            if (main) {
                ItemStack inHand = p.getInventory().getItem(e.getHand());
                if (inHand != null && type.equals(typeOf(inHand))) useSnus(p, inHand);
            }
            return;
        }
        // кальян и семена ставятся, вещества пьются
        if (type.equals("hookah") || type.startsWith("seed_") || type.startsWith("drug_")) return;
        if (!isSmokable(type)) { e.setCancelled(true); return; }
        if (!main) { e.setCancelled(true); return; }

        // вейп: заправка жидкостью (Shift + ПКМ, жидкость в левой руке)
        if (type.equals("vape") && p.isSneaking() && "liquid".equals(typeOf(p.getInventory().getItemInOffHand()))) {
            e.setCancelled(true);
            refillVape(p, item);
            return;
        }
        // проверки до начала затяжки
        String problem = null;
        if (type.equals("vape")) {
            if (getPuffs(item) <= 0) problem = "Пусто. Жидкость в левую руку, Shift + ПКМ";
        } else {
            boolean lit = type.equals("cigarette") && item.getItemMeta().getPersistentDataContainer().has(litKey);
            if (!lit && !hasLighter(p)) problem = "Нужно огниво";
            if (type.startsWith("joint_") && !hasLighter(p)) problem = "Нужно огниво";
        }
        if (problem != null) {
            e.setCancelled(true);
            p.sendActionBar(Component.text(problem, NamedTextColor.RED));
            return;
        }
        // только проверка паузы, без побочных эффектов: при взгляде на блок приходят ДВА события
        // (RIGHT_CLICK_BLOCK, затем RIGHT_CLICK_AIR), и второе раньше отменяло использование
        if (onCooldown(p)) { e.setCancelled(true); return; }
        // без анимации: затяжка засчитывается сразу по клику, предмет не «используется»
        e.setCancelled(true);
        startSound(p, type, item);
        ItemStack inHand = p.getInventory().getItem(e.getHand());
        if (inHand == null || !type.equals(typeOf(inHand))) return;
        lastPuff.put(p.getUniqueId(), System.currentTimeMillis());
        if (type.equals("cigarette")) smokeCigarette(p, inHand);
        else if (type.equals("vape")) useVape(p, inHand);
        else herbs.smokeJoint(p, inHand, type.substring(6));
    }


    // ---------- удержание ПКМ: анимация затяжки ----------

    /** Делает предмет «используемым»: удержание ПКМ играет анимацию подношения ко рту (toot_horn). */
    ItemStack makeUsable(ItemStack item) {
        double sec = getConfig().getDouble("use-seconds", 1.6);
        try {
            return Bukkit.getUnsafe().modifyItemStack(item, String.format(Locale.ROOT,
                    "[consumable={consume_seconds:%.2ff,animation:\"toot_horn\",has_consume_particles:false,"
                            + "sound:\"minecraft:intentionally_empty\"}]", sec));
        } catch (Throwable t) {
            getLogger().warning("Не удалось добавить consumable: " + t);
            return item;
        }
    }

    boolean isSmokable(String type) {
        return type != null && (type.equals("cigarette") || type.equals("vape") || type.startsWith("joint_"));
    }

    /** Свой звук из ресурспака; без пака играет обычный. */
    void sound(Player p, String custom, Sound fallback, float volume, float pitch) {
        if (getConfig().getBoolean("resource-pack")) {
            p.getWorld().playSound(p.getLocation(), "smoking:" + custom, SoundCategory.PLAYERS, volume, 1f);
        } else {
            p.getWorld().playSound(p.getLocation(), fallback, volume, pitch);
        }
    }

    boolean hasLighter(Player p) {
        return !getConfig().getBoolean("require-lighter") || p.getInventory().contains(Material.FLINT_AND_STEEL);
    }

    /** Звук в начале затяжки (пока игрок держит ПКМ). */
    private void startSound(Player p, String type, ItemStack item) {
        if (type.equals("vape")) { sound(p, "smoke.vape", Sound.BLOCK_BUBBLE_COLUMN_UPWARDS_AMBIENT, 0.8f, 1.5f); return; }
        boolean unlit = type.equals("cigarette") && !item.getItemMeta().getPersistentDataContainer().has(litKey);
        if (unlit || type.startsWith("joint_")) sound(p, "smoke.lighter", Sound.ITEM_FLINTANDSTEEL_USE, 0.6f, 1.2f);
        p.getScheduler().runDelayed(this, t -> sound(p, "smoke.puff", Sound.BLOCK_FIRE_EXTINGUISH, 0.4f, 1.6f),
                null, (unlit || type.startsWith("joint_")) ? 12L : 1L);
    }

    /** Завершение удержания = одна затяжка. */
    @EventHandler
    public void onFinishUse(PlayerItemConsumeEvent e) {
        String type = typeOf(e.getItem());
        if (!isSmokable(type)) return;
        e.setCancelled(true); // предмет не съедается
        Player p = e.getPlayer();
        ItemStack item = p.getInventory().getItem(e.getHand());
        if (item == null || !type.equals(typeOf(item))) return;
        lastPuff.put(p.getUniqueId(), System.currentTimeMillis());
        if (type.equals("cigarette")) smokeCigarette(p, item);
        else if (type.equals("vape")) useVape(p, item);
        else herbs.smokeJoint(p, item, type.substring(6));
    }

    boolean onCooldown(Player p) {
        return System.currentTimeMillis() - lastPuff.getOrDefault(p.getUniqueId(), 0L) < getConfig().getLong("cooldown-ms");
    }

    boolean ready(Player p) {
        long now = System.currentTimeMillis();
        if (now - lastPuff.getOrDefault(p.getUniqueId(), 0L) < getConfig().getLong("cooldown-ms")) return false;
        lastPuff.put(p.getUniqueId(), now);
        return true;
    }

    private void smokeCigarette(Player p, ItemStack item) {
        boolean lit = item.getItemMeta().getPersistentDataContainer().has(litKey);
        if (!lit) {
            ItemMeta meta = item.getItemMeta();
            meta.getPersistentDataContainer().set(litKey, PersistentDataType.BYTE, (byte) 1);
            item.setItemMeta(meta);
        }
        int left = getPuffs(item) - 1;
        if (left <= 0) {
            item.setAmount(0);
            p.sendActionBar(Component.text("Сигарета закончилась", NamedTextColor.GRAY));
        } else {
            setPuffs(item, left);
        }
        exhale(p, Particle.CAMPFIRE_COSY_SMOKE, 6, 0.03);
        relax(p);
    }

    private void refillVape(Player p, ItemStack vape) {
        ItemStack off = p.getInventory().getItemInOffHand();
        setPuffs(vape, getConfig().getInt("vape-puffs"));
        off.setAmount(off.getAmount() - 1);
        p.getWorld().playSound(p.getLocation(), Sound.ITEM_BOTTLE_EMPTY, 1f, 1f);
    }

    private void useVape(Player p, ItemStack vape) {
        int puffs = getPuffs(vape);
        if (puffs <= 0) return;
        setPuffs(vape, puffs - 1);
        exhale(p, Particle.CLOUD, 35, 0.12);
        relax(p);
    }

    /** Выдох через секунду. Планировщик игрока следует за ним между регионами Folia. */
    private void exhale(Player p, Particle particle, int amount, double speed) {
        p.getScheduler().runDelayed(this, task -> {
            Vector dir = p.getEyeLocation().getDirection();
            sound(p, "smoke.exhale", Sound.BLOCK_FIRE_EXTINGUISH, 0.3f, 1.2f);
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

    /** Обычное курение (сигарета, вейп, кальян без трав) ничем не ограничено: ни кашля, ни передоза. */
    void countPuff(Player p) { }

    /** Расслабление: небольшие бонусы за каждую затяжку. */
    void relax(Player p) {
        if (!getConfig().getBoolean("relax-effect", true)) return;
        p.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 100, 0, true, false, true));
        p.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 200, 0, true, false, true));
        p.sendActionBar(Component.text("Расслабление", NamedTextColor.AQUA));
    }


    // ---------- снюс ----------

    private final Map<UUID, double[]> snusDose = new ConcurrentHashMap<>();
    private final Set<UUID> lipHurt = ConcurrentHashMap.newKeySet();

    /** Шайба под губу: бодрость на минуту; слишком много шайб подряд обжигает губу до крови. */
    private void useSnus(Player p, ItemStack item) {
        UUID id = p.getUniqueId();
        if (lipHurt.contains(id)) {
            p.sendActionBar(Component.text("Губа болит и кровоточит, снюс сейчас нельзя", NamedTextColor.RED));
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastPuff.getOrDefault(id, 0L) < getConfig().getLong("snus-cooldown-ms", 800)) return;
        lastPuff.put(id, now);
        int left = getPuffs(item) - 1;
        if (left <= 0) {
            item.setAmount(0);
            p.sendActionBar(Component.text("Банка снюса опустела", NamedTextColor.GRAY));
        } else {
            setPuffs(item, left);
        }
        p.getWorld().playSound(p.getLocation(), Sound.ITEM_BUNDLE_INSERT, SoundCategory.PLAYERS, 0.8f, 1.4f);
        // у каждого вкуса свой бонус и «крепость» (вес для передоза)
        PotionEffectType eff = PotionEffectType.HASTE;
        int amp = 0;
        double weight = 1.0;
        switch (typeOf(item)) {
            case "snusice" -> { eff = PotionEffectType.SPEED; weight = 0.75; }   // Arctic Ice: лёгкий, скорость I
            case "snusberry" -> { amp = 1; weight = 1.5; }                       // Berry Blast: крепкий, спешка II
            default -> { }                                                       // Tropic Mix: спешка I
        }
        p.addPotionEffect(new PotionEffect(eff, 1200, amp, true, false, true));
        if (!getConfig().getBoolean("snus-overdose", true)) {
            p.sendActionBar(Component.text("Шайба под губой", NamedTextColor.AQUA));
            return;
        }
        double[] d = snusDose.computeIfAbsent(id, k -> new double[]{0, now});
        double decayMs = getConfig().getDouble("snus-decay-seconds", 120) * 1000.0;
        double v;
        synchronized (d) {
            d[0] = Math.max(0, d[0] - (now - d[1]) / decayMs) + weight;
            d[1] = now;
            v = d[0];
        }
        double thr = getConfig().getDouble("snus-threshold", 4);
        if (v >= thr) lipBurn(p);
        else if (v >= thr - 1) p.sendActionBar(Component.text("Губу начинает сильно печь...", NamedTextColor.GOLD));
        else p.sendActionBar(Component.text("Шайба под губой", NamedTextColor.AQUA));
    }

    /** Передоз снюсом: губу обжигает и она кровоточит. */
    private void lipBurn(Player p) {
        UUID id = p.getUniqueId();
        snusDose.remove(id);
        if (!lipHurt.add(id)) return;
        p.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, 300, 0));
        p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_HURT_ON_FIRE, SoundCategory.PLAYERS, 1f, 1.2f);
        p.showTitle(Title.title(Component.text("Губу обожгло", NamedTextColor.RED), Component.text("Из-под губы идёт кровь...", NamedTextColor.GRAY),
                Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(2500), Duration.ofMillis(500))));
        int[] n = {0};
        p.getScheduler().runAtFixedRate(this, t -> {
            if (p.isDead() || n[0] > 320) {
                t.cancel();
                lipHurt.remove(id);
                if (!p.isDead()) p.sendActionBar(Component.text("Кровь остановилась", NamedTextColor.GRAY));
                return;
            }
            if (n[0] % 10 == 0) { // капли крови у рта
                Location mouth = p.getEyeLocation().add(p.getEyeLocation().getDirection().multiply(0.45)).subtract(0, 0.15, 0);
                p.getWorld().spawnParticle(Particle.DUST, mouth, 4, 0.06, 0.04, 0.06, 0,
                        new Particle.DustOptions(Color.fromRGB(170, 10, 20), 1.1f));
            }
            if (n[0] % 40 == 20 && p.getHealth() > 3.0) p.damage(1.0); // кровотечение, но не до смерти
            n[0] += 2;
        }, () -> lipHurt.remove(id), 1L, 2L);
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
            else relax(p);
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
        // проверка глитч-эффекта без курения: /smoke glitch [игрок], 15 секунд
        if (args[0].equalsIgnoreCase("glitch")) {
            Player who = args.length > 1 ? Bukkit.getPlayerExact(args[1]) : sender instanceof Player self ? self : null;
            if (who == null) return false;
            herbs.glitchTest(who);
            return true;
        }
        // /smoke wild [игрок]: россыпь диких трав рядом (проверка)
        if (args[0].equalsIgnoreCase("wild")) {
            Player who = args.length > 1 ? Bukkit.getPlayerExact(args[1]) : sender instanceof Player self ? self : null;
            if (who == null) return false;
            who.getScheduler().run(this, task -> plants.wildTest(who), null);
            return true;
        }
        ItemStack item = create(args[0].toLowerCase(Locale.ROOT));
        Player target = args.length > 1 ? Bukkit.getPlayerExact(args[1])
                : sender instanceof Player self ? self : null;
        if (item == null || target == null) return false;
        // инвентарь меняем только в потоке этого игрока
        target.getScheduler().run(this, task -> target.getInventory().addItem(item), null);
        return true;
    }
}
