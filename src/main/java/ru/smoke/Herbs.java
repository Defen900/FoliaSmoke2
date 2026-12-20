package ru.smoke;

import com.destroystokyo.paper.event.block.BlockDestroyEvent;
import io.papermc.paper.potion.PotionMix;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Ageable;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.SmokingRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/** Выдуманные травы и вещества в стиле киберпанка. */
final class Herbs implements Listener {

    private record Kind(String herb, String drug, Color a, Color b, PotionEffectType bonus) {}

    private static final Map<String, Kind> KINDS = new LinkedHashMap<>();
    static {
        KINDS.put("neon", new Kind("Неонка", "Синее стекло", Color.fromRGB(170, 60, 255), Color.fromRGB(40, 120, 255), PotionEffectType.NIGHT_VISION));
        KINDS.put("moss", new Kind("Кибер-мох", "Блеск", Color.fromRGB(60, 255, 120), Color.fromRGB(255, 240, 90), PotionEffectType.LUCK));
        KINDS.put("fern", new Kind("Ртутный папоротник", "Эхо", Color.fromRGB(200, 215, 230), Color.fromRGB(90, 230, 230), PotionEffectType.SPEED));
        KINDS.put("root", new Kind("Пепельный корень", "Чёрное кружево", Color.fromRGB(255, 130, 30), Color.fromRGB(120, 20, 40), PotionEffectType.STRENGTH));
        KINDS.put("shroom", new Kind("Пиксель-гриб", "Смэш", Color.fromRGB(255, 80, 190), Color.fromRGB(80, 255, 220), PotionEffectType.JUMP_BOOST));
        // лёгкие травы: без глитча и шейдера, только мягкие блики (см. calm-herbs в config.yml)
        KINDS.put("lumi", new Kind("Люмилист", "Сияние", Color.fromRGB(255, 225, 130), Color.fromRGB(255, 255, 235), PotionEffectType.ABSORPTION));
        KINDS.put("mint", new Kind("Лунная мята", "Прохлада", Color.fromRGB(140, 255, 230), Color.fromRGB(190, 215, 255), PotionEffectType.REGENERATION));
    }

    private final SmokePlugin plugin;
    private final Map<UUID, ScheduledTask> effects = new ConcurrentHashMap<>();
    // кадры шейдера: время передаётся через uniform, поэтому эффект переключается между smoking:<id>_<кадр>
    private static final int FRAMES = 16;
    private final Map<UUID, ScheduledTask> shaderTasks = new ConcurrentHashMap<>();
    private final Map<UUID, List<Key>> shown = new ConcurrentHashMap<>();

    Herbs(SmokePlugin plugin) { this.plugin = plugin; }

    // ---------- предметы: seed_, herb_, dried_, joint_, drug_ ----------

    ItemStack create(String type) {
        String[] part = type.split("_", 2);
        if (part.length != 2) return null;
        Kind kind = KINDS.get(part[1]);
        if (kind == null) return null;
        Material material;
        String name;
        switch (part[0]) {
            case "seed" -> { material = Material.WHEAT_SEEDS; name = "Семена: " + kind.herb(); }
            case "herb" -> { material = Material.PRISMARINE_SHARD; name = kind.herb(); }
            case "dried" -> { material = Material.ECHO_SHARD; name = "Сушёная трава: " + kind.herb(); }
            case "joint" -> { material = Material.STICK; name = "Самокрутка: " + kind.herb(); }
            case "drug" -> { material = Material.POTION; name = kind.drug(); }
            default -> { return null; }
        }
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(name, NamedTextColor.LIGHT_PURPLE).decoration(TextDecoration.ITALIC, false));
        meta.getPersistentDataContainer().set(plugin.typeKey, PersistentDataType.STRING, type);
        if (meta instanceof PotionMeta potion) potion.setColor(kind.a());
        if (part[0].equals("joint")) {
            meta.setMaxStackSize(1);
            meta.getPersistentDataContainer().set(plugin.puffsKey, PersistentDataType.INTEGER, 5);
        }
        if (plugin.getConfig().getBoolean("resource-pack")) meta.setItemModel(new NamespacedKey("smoking", type));
        item.setItemMeta(meta);
        return item;
    }

    void registerRecipes() {
        for (String id : KINDS.keySet()) {
            Bukkit.addRecipe(new SmokingRecipe(new NamespacedKey(plugin, "dry_" + id), create("dried_" + id),
                    new RecipeChoice.ExactChoice(create("herb_" + id)), 0.3f, 200));

            ShapelessRecipe joint = new ShapelessRecipe(new NamespacedKey(plugin, "joint_" + id), create("joint_" + id));
            joint.addIngredient(new RecipeChoice.ExactChoice(create("dried_" + id)));
            joint.addIngredient(Material.PAPER);
            Bukkit.addRecipe(joint);

            // варка: бутылка воды + сушёная трава в варочной стойке
            Bukkit.getPotionBrewer().addPotionMix(new PotionMix(new NamespacedKey(plugin, "brew_" + id),
                    create("drug_" + id),
                    PotionMix.createPredicateChoice(item -> item.getType() == Material.POTION
                            && item.getItemMeta() instanceof PotionMeta meta
                            && meta.getBasePotionType() == PotionType.WATER),
                    new RecipeChoice.ExactChoice(create("dried_" + id))));
        }
    }

    // ---------- эффекты ----------

    @EventHandler(ignoreCancelled = true)
    public void onDrink(PlayerItemConsumeEvent e) {
        String type = plugin.typeOf(e.getItem());
        if (type != null && type.startsWith("drug_")) {
            String id = type.substring(5);
            addDose(e.getPlayer(), plugin.getConfig().getDouble("overdose-drug-weight", 3.0) * weightOf(id));
            start(e.getPlayer(), id, 30);
        }
    }

    void smokeJoint(Player p, ItemStack item, String id) {
        int left = item.getItemMeta().getPersistentDataContainer()
                .getOrDefault(plugin.puffsKey, PersistentDataType.INTEGER, 5) - 1;
        if (left <= 0) {
            item.setAmount(0);
        } else {
            ItemMeta meta = item.getItemMeta();
            meta.getPersistentDataContainer().set(plugin.puffsKey, PersistentDataType.INTEGER, left);
            item.setItemMeta(meta);
        }
        puff(p, id);
    }


    // ---------- передозировка ----------

    private final Map<UUID, double[]> dose = new ConcurrentHashMap<>();
    private final Set<UUID> overdosing = ConcurrentHashMap.newKeySet();

    /** Лёгкие травы набирают дозу вдвое медленнее. */
    private double weightOf(String id) {
        return plugin.getConfig().getStringList("calm-herbs").contains(id) ? 0.5 : 1.0;
    }

    private double currentDose(Player p, double add) {
        long now = System.currentTimeMillis();
        double[] d = dose.computeIfAbsent(p.getUniqueId(), k -> new double[]{0, now});
        double decayMs = plugin.getConfig().getDouble("overdose-decay-seconds", 60) * 1000.0;
        synchronized (d) {
            d[0] = Math.max(0, d[0] - (now - d[1]) / decayMs) + add;
            d[1] = now;
            return d[0];
        }
    }

    private void addDose(Player p, double w) {
        if (!plugin.getConfig().getBoolean("overdose-enabled", true)) return;
        double v = currentDose(p, w);
        double thr = plugin.getConfig().getDouble("overdose-threshold", 6);
        if (v >= thr) p.sendActionBar(Component.text("Слишком много... вот-вот накроет", NamedTextColor.RED));
        else if (v >= thr - 1.5) p.sendActionBar(Component.text("Вам становится нехорошо...", NamedTextColor.GOLD));
    }

    /** Вызывается, когда приход закончился. true = начался передоз. */
    private boolean checkOverdose(Player p) {
        if (!plugin.getConfig().getBoolean("overdose-enabled", true) || p.isDead()) return false;
        if (currentDose(p, 0) < plugin.getConfig().getDouble("overdose-threshold", 6)) return false;
        if (!overdosing.add(p.getUniqueId())) return false;
        dose.remove(p.getUniqueId());
        switch (ThreadLocalRandom.current().nextInt(3)) {
            case 0 -> heartAttack(p);
            case 1 -> poisoning(p);
            default -> blackout(p);
        }
        return true;
    }

    private Component heart(boolean big) {
        if (plugin.getConfig().getBoolean("resource-pack")) {
            return Component.text(big ? "\uE001" : "\uE002", NamedTextColor.WHITE).font(Key.key("smoking", "overlay"));
        }
        return Component.text("\u2764", NamedTextColor.DARK_RED); // без пака обычное сердце крупным титром
    }

    private void showHeart(Player p, boolean big) {
        p.showTitle(Title.title(heart(big), Component.text("Сердечный приступ", NamedTextColor.RED),
                Title.Times.times(Duration.ZERO, Duration.ofMillis(700), Duration.ofMillis(150))));
    }

    /** Передоз 1/3: сердечный приступ, стук сердца и пульсирующее сердце перед глазами. */
    private void heartAttack(Player p) {
        UUID id = p.getUniqueId();
        p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 300, 1));
        p.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, 300, 0));
        int[] n = {0, 0, -1}; // тик, момент следующего удара, момент «малого» сердца
        p.getScheduler().runAtFixedRate(plugin, t -> {
            if (p.isDead() || n[0] > 300) {
                t.cancel();
                overdosing.remove(id);
                p.clearTitle();
                if (!p.isDead()) p.sendActionBar(Component.text("Сердце отпустило...", NamedTextColor.GRAY));
                return;
            }
            if (n[0] >= n[1]) {
                p.playSound(p.getLocation(), Sound.ENTITY_WARDEN_HEARTBEAT, SoundCategory.PLAYERS, 2f, 1f);
                showHeart(p, true);
                n[2] = n[0] + 6;
                n[1] = n[0] + (n[0] < 120 ? 24 : n[0] < 220 ? 16 : 11); // сердце бьётся всё чаще
            } else if (n[0] == n[2]) {
                showHeart(p, false);
            }
            if (n[0] % 50 == 20 && p.getHealth() > 5.0) p.damage(1.0); // боль в груди, но не до смерти
            n[0] += 2;
        }, () -> overdosing.remove(id), 1L, 2L);
    }

    /** Передоз 2/3: отравление. Тошнота, слабый яд (он не убивает), рвотные позывы. */
    private void poisoning(Player p) {
        UUID id = p.getUniqueId();
        p.addPotionEffect(new PotionEffect(PotionEffectType.NAUSEA, 320, 0));
        p.addPotionEffect(new PotionEffect(PotionEffectType.POISON, 120, 0));
        p.addPotionEffect(new PotionEffect(PotionEffectType.HUNGER, 320, 1));
        p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 320, 0));
        p.showTitle(Title.title(Component.text("Отравление", NamedTextColor.GREEN), Component.text("Вас мутит...", NamedTextColor.GRAY),
                Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(2500), Duration.ofMillis(500))));
        int[] n = {0};
        p.getScheduler().runAtFixedRate(plugin, t -> {
            if (p.isDead() || n[0] > 320) {
                t.cancel();
                overdosing.remove(id);
                if (!p.isDead()) p.sendActionBar(Component.text("Тошнота отступила", NamedTextColor.GRAY));
                return;
            }
            if (n[0] % 60 == 20) { // рвотный позыв
                p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_BURP, SoundCategory.PLAYERS, 1f, 0.6f);
                Location mouth = p.getEyeLocation().add(p.getEyeLocation().getDirection().multiply(0.6));
                p.getWorld().spawnParticle(Particle.DUST, mouth, 14, 0.15, 0.1, 0.15, 0,
                        new Particle.DustOptions(Color.fromRGB(110, 150, 40), 1.3f));
                p.setFoodLevel(Math.max(0, p.getFoodLevel() - 2));
            }
            n[0] += 2;
        }, () -> overdosing.remove(id), 1L, 2L);
    }

    /** Передоз 3/3: обморок. Темнота и неподвижность, потом слабость. */
    private void blackout(Player p) {
        UUID id = p.getUniqueId();
        p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 200, 0));
        p.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 260, 0));
        p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 200, 6));
        p.addPotionEffect(new PotionEffect(PotionEffectType.JUMP_BOOST, 200, 250));
        p.playSound(p.getLocation(), Sound.BLOCK_WOOL_FALL, SoundCategory.PLAYERS, 1f, 0.7f);
        p.showTitle(Title.title(Component.text("Обморок", NamedTextColor.DARK_GRAY), Component.text("Вы потеряли сознание", NamedTextColor.GRAY),
                Title.Times.times(Duration.ofMillis(300), Duration.ofMillis(3000), Duration.ofMillis(700))));
        p.getScheduler().runDelayed(plugin, t -> {
            overdosing.remove(id);
            if (p.isDead()) return;
            p.addPotionEffect(new PotionEffect(PotionEffectType.NAUSEA, 100, 0));
            p.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, 400, 0));
            p.sendActionBar(Component.text("Вы очнулись...", NamedTextColor.GRAY));
        }, () -> overdosing.remove(id), 200L);
    }

    /** Цветной дым и эффект травы (от самокрутки или кальяна). */
    void puff(Player p, String id) {
        Kind kind = KINDS.get(id);
        if (kind == null) return;
        Location mouth = p.getEyeLocation().add(p.getEyeLocation().getDirection().multiply(0.7));
        p.getWorld().spawnParticle(Particle.DUST, mouth, 25, 0.2, 0.15, 0.2, 0, new Particle.DustOptions(kind.a(), 1.4f));
        addDose(p, weightOf(id));
        start(p, id, 15);
    }

    private void stop(Player p) {
        ScheduledTask old = effects.remove(p.getUniqueId());
        if (old != null) old.cancel();
        clearScreen(p);
    }

    // убираем только свои шейдеры
    private void clearScreen(Player p) {
        ScheduledTask task = shaderTasks.remove(p.getUniqueId());
        if (task != null) task.cancel();
        List<Key> old = shown.remove(p.getUniqueId());
        if (old != null) for (Key k : old) p.postEffects().remove(k);
    }

    /** На всякий случай убирает любые наши кадры (при входе на сервер). */
    private void clearAll(Player p) {
        clearScreen(p);
        for (String id : KINDS.keySet()) for (int k = 0; k < FRAMES; k++) p.postEffects().remove(Key.key("smoking", id + "_" + k));
        for (int k = 0; k < FRAMES; k++) {
            p.postEffects().remove(Key.key("smoking", "glitch_" + k));
            p.postEffects().remove(Key.key("smoking", "glitchw_" + k));
        }
    }

    /** Крутит кадры шейдера. id == null: только глитч. */
    private void startShader(Player p, String id, boolean withGlitch, boolean weak) {
        clearScreen(p);
        int[] frame = {0};
        ScheduledTask task = p.getScheduler().runAtFixedRate(plugin, t -> {
            List<Key> old = shown.remove(p.getUniqueId());
            if (old != null) for (Key k : old) p.postEffects().remove(k);
            int f = frame[0]++ % FRAMES;
            List<Key> now = new ArrayList<>();
            if (id != null) now.add(Key.key("smoking", id + "_" + f));
            if (withGlitch) now.add(Key.key("smoking", (weak ? "glitchw_" : "glitch_") + f));
            for (Key k : now) p.postEffects().add(k);
            shown.put(p.getUniqueId(), now);
        }, null, 1L, 2L);
        if (task != null) shaderTasks.put(p.getUniqueId(), task);
    }

    /** /smoke glitch: проверка глитча на 15 секунд без курения. */
    void glitchTest(Player p) {
        stop(p);
        startShader(p, null, true, false);
        p.getScheduler().runDelayed(plugin, t -> clearScreen(p), null, 300L);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) { clearAll(e.getPlayer()); }

    private void start(Player p, String id, int seconds) {
        Kind kind = KINDS.get(id);
        if (kind == null) return;
        stop(p); // новый эффект заменяет старый
        p.addPotionEffect(new PotionEffect(kind.bonus(), seconds * 20, 0));
        boolean screen = plugin.getConfig().getBoolean("screen-effects");
        boolean calm = plugin.getConfig().getStringList("calm-herbs").contains(id);
        boolean shader = screen && !calm && plugin.getConfig().getBoolean("resource-pack");
        if (shader) startShader(p, id, plugin.getConfig().getBoolean("glitch-effect", true),
                plugin.getConfig().getStringList("weak-glitch").contains(id));
        int[] step = {0};
        ScheduledTask task = p.getScheduler().runAtFixedRate(plugin, t -> {
            if (++step[0] > seconds * 4) {
                t.cancel();
                effects.remove(p.getUniqueId(), t);
                clearScreen(p);
                if (checkOverdose(p)) return; // передоз вместо обычного отходняка
                if (!calm) { // у лёгких трав нет отходняка
                    p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 200, 0));
                    p.addPotionEffect(new PotionEffect(PotionEffectType.HUNGER, 200, 0));
                }
                return;
            }
            if (!screen || shader) return; // без ресурспака вместо шейдера частицы
            if (calm) { // мягкие блики вокруг, видит только сам игрок
                Location eye = p.getEyeLocation();
                var rnd = ThreadLocalRandom.current();
                for (int i = 0; i < 4; i++) {
                    Location at = eye.clone().add(rnd.nextDouble(-2.5, 2.5), rnd.nextDouble(-1.2, 1.5), rnd.nextDouble(-2.5, 2.5));
                    p.spawnParticle(Particle.END_ROD, at, 0, 0, 0.02, 0, 1);
                }
                p.spawnParticle(Particle.DUST, eye.clone().add(eye.getDirection().multiply(1.5)), 3, 0.8, 0.5, 0.8, 0,
                        new Particle.DustOptions(step[0] % 2 == 0 ? kind.a() : kind.b(), 0.8f));
                return;
            }
            // частицы вокруг взгляда видит только сам игрок
            Location eye = p.getEyeLocation();
            var random = ThreadLocalRandom.current();
            for (int i = 0; i < 24; i++) {
                double angle = step[0] * 0.15 + i * Math.PI / 12;
                Location at = eye.clone().add(Math.cos(angle) * 3, random.nextDouble(-1.5, 2), Math.sin(angle) * 3);
                p.spawnParticle(Particle.DUST, at, 2, 0.3, 0.3, 0.3, 0,
                        new Particle.DustOptions(i % 2 == 0 ? kind.a() : kind.b(), 1.2f));
            }
        }, null, 1L, 5L);
        if (task != null) effects.put(p.getUniqueId(), task);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) { stop(e.getEntity()); }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) { stop(e.getPlayer()); }

    // ---------- грядки ----------
    // Растёт как пшеница, сверху модель травы. Сорт записан в данных чанка.

    private NamespacedKey cropKey(Block b) {
        return new NamespacedKey(plugin, "crop_" + b.getX() + "_" + b.getY() + "_" + b.getZ());
    }

    private String cropAt(Block b) {
        if (b.getType() != Material.WHEAT) return null;
        return b.getChunk().getPersistentDataContainer().get(cropKey(b), PersistentDataType.STRING);
    }

    private boolean isProtected(Block b) {
        return cropAt(b) != null || cropAt(b.getRelative(BlockFace.UP)) != null;
    }

    private void removeCrop(Block b, boolean drop) {
        String id = b.getChunk().getPersistentDataContainer().get(cropKey(b), PersistentDataType.STRING);
        if (id == null) return;
        b.getChunk().getPersistentDataContainer().remove(cropKey(b));
        plugin.removeModel(b);
        if (!drop) return;
        boolean ripe = b.getBlockData() instanceof Ageable age && age.getAge() == age.getMaximumAge();
        var random = ThreadLocalRandom.current();
        ItemStack seeds = create("seed_" + id);
        seeds.setAmount(ripe ? random.nextInt(1, 3) : 1);
        b.getWorld().dropItemNaturally(b.getLocation(), seeds);
        if (ripe) {
            ItemStack herb = create("herb_" + id);
            herb.setAmount(random.nextInt(1, 4));
            b.getWorld().dropItemNaturally(b.getLocation(), herb);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        boolean survival = e.getPlayer().getGameMode() != GameMode.CREATIVE;
        if (cropAt(b) != null) {
            e.setDropItems(false);
            removeCrop(b, survival);
        } else if ((b.getType() == Material.SHORT_GRASS || b.getType() == Material.TALL_GRASS
                || b.getType() == Material.FERN || b.getType() == Material.LARGE_FERN) && survival
                && ThreadLocalRandom.current().nextDouble() < plugin.getConfig().getDouble("seed-chance", 0.25)) {
            List<String> ids = new ArrayList<>(KINDS.keySet());
            String id = ids.get(ThreadLocalRandom.current().nextInt(ids.size()));
            b.getWorld().dropItemNaturally(b.getLocation(), create("seed_" + id));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDestroy(BlockDestroyEvent e) { // например, сломали грядку под растением
        if (cropAt(e.getBlock()) == null) return;
        e.setWillDrop(false);
        removeCrop(e.getBlock(), true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onTrample(PlayerInteractEvent e) {
        if (e.getAction() != Action.PHYSICAL || e.getClickedBlock() == null) return;
        Block b = e.getClickedBlock();
        if (isProtected(b) || (b.getType() == Material.FARMLAND && plugin.hasPlant(b.getRelative(BlockFace.UP))))
            e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onMob(EntityChangeBlockEvent e) {
        Block b = e.getBlock();
        if (isProtected(b) || (b.getType() == Material.FARMLAND && plugin.hasPlant(b.getRelative(BlockFace.UP))))
            e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onWater(BlockFromToEvent e) { if (cropAt(e.getToBlock()) != null) e.setCancelled(true); }

    @EventHandler(ignoreCancelled = true)
    public void onPiston(BlockPistonExtendEvent e) {
        if (e.getBlocks().stream().anyMatch(this::isProtected)) e.setCancelled(true);
    }

    @EventHandler
    public void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(this::isProtected); }

    @EventHandler
    public void onExplode(BlockExplodeEvent e) { e.blockList().removeIf(this::isProtected); }

    static Set<String> ids() { return KINDS.keySet(); }
}
