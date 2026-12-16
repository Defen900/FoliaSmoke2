package ru.smoke;

import com.destroystokyo.paper.event.block.BlockDestroyEvent;
import io.papermc.paper.potion.PotionMix;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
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
        if (part[0].equals("joint")) item = plugin.makeUsable(item);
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
        if (type != null && type.startsWith("drug_")) start(e.getPlayer(), type.substring(5), 30);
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

    /** Цветной дым и эффект травы (от самокрутки или кальяна). */
    void puff(Player p, String id) {
        Kind kind = KINDS.get(id);
        if (kind == null) return;
        Location mouth = p.getEyeLocation().add(p.getEyeLocation().getDirection().multiply(0.7));
        p.getWorld().spawnParticle(Particle.DUST, mouth, 25, 0.2, 0.15, 0.2, 0, new Particle.DustOptions(kind.a(), 1.4f));
        start(p, id, 15);
        plugin.countPuff(p);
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
        for (int k = 0; k < FRAMES; k++) p.postEffects().remove(Key.key("smoking", "glitch_" + k));
    }

    /** Крутит кадры шейдера. id == null: только глитч. */
    private void startShader(Player p, String id, boolean withGlitch) {
        clearScreen(p);
        int[] frame = {0};
        ScheduledTask task = p.getScheduler().runAtFixedRate(plugin, t -> {
            List<Key> old = shown.remove(p.getUniqueId());
            if (old != null) for (Key k : old) p.postEffects().remove(k);
            int f = frame[0]++ % FRAMES;
            List<Key> now = new ArrayList<>();
            if (id != null) now.add(Key.key("smoking", id + "_" + f));
            if (withGlitch) now.add(Key.key("smoking", "glitch_" + f));
            for (Key k : now) p.postEffects().add(k);
            shown.put(p.getUniqueId(), now);
        }, null, 1L, 2L);
        if (task != null) shaderTasks.put(p.getUniqueId(), task);
    }

    /** /smoke glitch: проверка глитча на 15 секунд без курения. */
    void glitchTest(Player p) {
        stop(p);
        startShader(p, null, true);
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
        boolean shader = screen && plugin.getConfig().getBoolean("resource-pack");
        if (shader) startShader(p, id, plugin.getConfig().getBoolean("glitch-effect", true));
        int[] step = {0};
        ScheduledTask task = p.getScheduler().runAtFixedRate(plugin, t -> {
            if (++step[0] > seconds * 4) {
                t.cancel();
                effects.remove(p.getUniqueId(), t);
                clearScreen(p);
                p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 200, 0));
                p.addPotionEffect(new PotionEffect(PotionEffectType.HUNGER, 200, 0));
                return;
            }
            if (!screen || shader) return; // без ресурспака вместо шейдера частицы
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
    public void onPlant(BlockPlaceEvent e) {
        String type = plugin.typeOf(e.getItemInHand());
        if (type == null || !type.startsWith("seed_")) return;
        Block b = e.getBlockPlaced();
        String id = type.substring(5);
        b.getChunk().getPersistentDataContainer().set(cropKey(b), PersistentDataType.STRING, id);
        if (plugin.getConfig().getBoolean("resource-pack")) {
            ItemStack model = new ItemStack(Material.WHEAT_SEEDS);
            ItemMeta meta = model.getItemMeta();
            meta.setItemModel(new NamespacedKey("smoking", "plant_" + id));
            model.setItemMeta(meta);
            b.getWorld().spawn(b.getLocation().add(0.5, 0.5, 0.5), ItemDisplay.class, display -> {
                display.setItemStack(model);
                display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
                display.getPersistentDataContainer().set(plugin.typeKey, PersistentDataType.STRING, "plant");
            });
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        boolean survival = e.getPlayer().getGameMode() != GameMode.CREATIVE;
        if (cropAt(b) != null) {
            e.setDropItems(false);
            removeCrop(b, survival);
        } else if (b.getType() == Material.SHORT_GRASS && survival
                && ThreadLocalRandom.current().nextDouble() < plugin.getConfig().getDouble("seed-chance")) {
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
        if (e.getAction() == Action.PHYSICAL && e.getClickedBlock() != null && isProtected(e.getClickedBlock()))
            e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onMob(EntityChangeBlockEvent e) { if (isProtected(e.getBlock())) e.setCancelled(true); }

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
