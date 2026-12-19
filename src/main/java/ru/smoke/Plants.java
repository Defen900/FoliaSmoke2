package ru.smoke;

import com.destroystokyo.paper.event.player.PrePlayerAttackEntityEvent;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Свои растения без блока пшеницы: модель (ItemDisplay) + хитбокс (Interaction).
 * Растут на грядке по времени, а дикие кусты сами появляются в новых чанках.
 */
final class Plants implements Listener {

    private static final float[] SCALE = {0.35f, 0.6f, 0.85f, 1.0f};

    private final SmokePlugin plugin;
    private final NamespacedKey boxKey, herbIdKey, plantedKey, wildKey;

    Plants(SmokePlugin plugin) {
        this.plugin = plugin;
        boxKey = new NamespacedKey(plugin, "plantbox");
        herbIdKey = new NamespacedKey(plugin, "plant_id");
        plantedKey = new NamespacedKey(plugin, "planted_at");
        wildKey = new NamespacedKey(plugin, "wild");
    }

    // ---------- посадка ----------

    /** Семена на грядке: вместо пшеницы создаём своё растение. */
    @EventHandler(ignoreCancelled = true)
    public void onPlant(BlockPlaceEvent e) {
        String type = plugin.typeOf(e.getItemInHand());
        if (type == null || !type.startsWith("seed_")) return;
        e.setCancelled(true); // обычную пшеницу не ставим
        Block at = e.getBlockPlaced();
        if (at.getRelative(0, -1, 0).getType() != Material.FARMLAND) return;
        if (plantAt(at) != null) return;
        Player p = e.getPlayer();
        EquipmentSlot hand = e.getHand();
        spawn(at, type.substring(5), false);
        at.getWorld().playSound(at.getLocation().add(0.5, 0.5, 0.5), Sound.ITEM_CROP_PLANT, 1f, 1f);
        if (p.getGameMode() != GameMode.CREATIVE) {
            ItemStack inHand = p.getInventory().getItem(hand);
            if (inHand != null) inHand.setAmount(inHand.getAmount() - 1);
        }
    }

    /** Создаёт растение в блоке at. Вызывать в потоке региона этого блока. */
    void spawn(Block at, String id, boolean wild) {
        World world = at.getWorld();
        long now = System.currentTimeMillis();
        long grow = growMillis();
        long planted = wild ? now - grow * 2 : now;
        Location base = at.getLocation().add(0.5, 0, 0.5);
        Interaction box = world.spawn(base, Interaction.class, i -> {
            i.setInteractionWidth(0.8f);
            i.setInteractionHeight(1.0f);
            i.setResponsive(true);
            var pdc = i.getPersistentDataContainer();
            pdc.set(boxKey, PersistentDataType.BYTE, (byte) 1);
            pdc.set(herbIdKey, PersistentDataType.STRING, id);
            pdc.set(plantedKey, PersistentDataType.LONG, planted);
            pdc.set(wildKey, PersistentDataType.BYTE, (byte) (wild ? 1 : 0));
        });
        if (plugin.getConfig().getBoolean("resource-pack")) {
            ItemStack model = new ItemStack(Material.WHEAT_SEEDS);
            ItemMeta meta = model.getItemMeta();
            meta.setItemModel(new NamespacedKey("smoking", "plant_" + id));
            model.setItemMeta(meta);
            world.spawn(base.clone().add(0, 0.5, 0), ItemDisplay.class, d -> {
                d.setItemStack(model);
                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
                d.setViewRange(1.0f);
                d.getPersistentDataContainer().set(plugin.typeKey, PersistentDataType.STRING, "plant");
            });
        }
        track(box);
    }

    // ---------- рост ----------

    private long growMillis() {
        return (long) (plugin.getConfig().getDouble("grow-seconds", 900) * 1000);
    }

    private int stageOf(Interaction box) {
        Long planted = box.getPersistentDataContainer().get(plantedKey, PersistentDataType.LONG);
        if (planted == null) return 3;
        double k = (System.currentTimeMillis() - planted) / (double) Math.max(1, growMillis());
        return k >= 1 ? 3 : k >= 0.66 ? 2 : k >= 0.33 ? 1 : 0;
    }

    /** Планировщик растения (следует за сущностью, работает и на Folia). */
    private void track(Interaction box) {
        int[] shown = {-1};
        ScheduledTask task = box.getScheduler().runAtFixedRate(plugin, t -> {
            if (!box.isValid()) { t.cancel(); return; }
            boolean wild = box.getPersistentDataContainer().getOrDefault(wildKey, PersistentDataType.BYTE, (byte) 0) == 1;
            Block at = box.getLocation().getBlock();
            if (!wild && at.getRelative(0, -1, 0).getType() != Material.FARMLAND) { // грядка пропала
                uproot(box, true);
                t.cancel();
                return;
            }
            int stage = stageOf(box);
            if (stage != shown[0]) { shown[0] = stage; updateModel(box, stage); }
        }, () -> {}, 1L, 100L);
    }

    private void updateModel(Interaction box, int stage) {
        ItemDisplay d = displayOf(box);
        if (d == null) return;
        float s = SCALE[stage];
        d.setTransformation(new Transformation(new Vector3f(0, 0.5f * (s - 1f), 0), new AxisAngle4f(),
                new Vector3f(s, s, s), new AxisAngle4f()));
        box.setInteractionHeight(Math.max(0.5f, s));
    }

    private ItemDisplay displayOf(Interaction box) {
        Location c = box.getLocation().add(0, 0.5, 0);
        for (Entity en : box.getWorld().getNearbyEntities(c, 0.3, 0.3, 0.3)) {
            if (en instanceof ItemDisplay d && d.getPersistentDataContainer().has(plugin.typeKey)) return d;
        }
        return null;
    }

    /** Растения, загруженные вместе с чанком, снова получают планировщик. */
    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent e) {
        for (Entity en : e.getEntities()) {
            if (en instanceof Interaction box && box.getPersistentDataContainer().has(boxKey)) track(box);
        }
    }

    // ---------- сбор и срывание ----------

    private boolean isPlant(Entity en) {
        return en instanceof Interaction && en.getPersistentDataContainer().has(boxKey);
    }

    /** Правый клик: собрать созревшее растение. */
    @EventHandler
    public void onUse(PlayerInteractEntityEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || !isPlant(e.getRightClicked())) return;
        e.setCancelled(true);
        Interaction box = (Interaction) e.getRightClicked();
        if (stageOf(box) < 3) {
            e.getPlayer().sendActionBar(Component.text("Ещё не созрело. Левый клик вырвет растение.", NamedTextColor.GRAY));
            return;
        }
        harvest(box, e.getPlayer());
    }

    /** Левый клик: вырвать растение (недозревшее даёт только семечко). */
    @EventHandler
    public void onAttack(PrePlayerAttackEntityEvent e) {
        if (!isPlant(e.getAttacked())) return;
        e.setCancelled(true);
        harvest((Interaction) e.getAttacked(), e.getPlayer());
    }

    @EventHandler
    public void onDamage(EntityDamageByEntityEvent e) {
        if (!isPlant(e.getEntity())) return;
        e.setCancelled(true);
        if (e.getDamager() instanceof Player p) harvest((Interaction) e.getEntity(), p);
    }

    private void harvest(Interaction box, Player p) {
        if (!box.isValid()) return;
        boolean ripe = stageOf(box) >= 3;
        if (p.getGameMode() == GameMode.CREATIVE) { uproot(box, false); return; }
        var pdc = box.getPersistentDataContainer();
        String id = pdc.get(herbIdKey, PersistentDataType.STRING);
        boolean wild = pdc.getOrDefault(wildKey, PersistentDataType.BYTE, (byte) 0) == 1;
        Location at = box.getLocation().add(0, 0.3, 0);
        var random = ThreadLocalRandom.current();
        uproot(box, false);
        if (id == null) return;
        World w = at.getWorld();
        int seeds = ripe ? (wild ? random.nextInt(0, 2) : random.nextInt(1, 3)) : 1;
        if (seeds > 0) { ItemStack s = plugin.createItem("seed_" + id); s.setAmount(seeds); w.dropItemNaturally(at, s); }
        if (ripe) {
            ItemStack h = plugin.createItem("herb_" + id);
            h.setAmount(random.nextInt(1, 4));
            w.dropItemNaturally(at, h);
        }
    }

    /** Убирает растение; drop = вернуть семечко (грядка пропала). */
    private void uproot(Interaction box, boolean drop) {
        ItemDisplay d = displayOf(box);
        if (d != null) d.remove();
        Location at = box.getLocation().add(0, 0.3, 0);
        String id = box.getPersistentDataContainer().get(herbIdKey, PersistentDataType.STRING);
        box.remove();
        if (drop && id != null) at.getWorld().dropItemNaturally(at, plugin.createItem("seed_" + id));
    }

    /** Есть ли наше растение в этом блоке (для защиты грядки от вытаптывания). */
    Interaction plantAt(Block b) {
        Location c = b.getLocation().add(0.5, 0.5, 0.5);
        for (Entity en : b.getWorld().getNearbyEntities(c, 0.45, 0.6, 0.45)) {
            if (isPlant(en)) return (Interaction) en;
        }
        return null;
    }

    // ---------- дикие кусты ----------

    private static final List<String> ALL = new ArrayList<>(Herbs.ids());

    private String pick(Block ground) {
        String biome = ground.getBiome().getKey().getKey();
        List<String> pool = new ArrayList<>();
        if (biome.contains("swamp") || biome.contains("jungle") || biome.contains("lush") || biome.contains("mangrove")) pool.add("moss");
        if (biome.contains("taiga") || biome.contains("snow") || biome.contains("grove") || biome.contains("peaks") || biome.contains("frozen")) pool.add("fern");
        if (biome.contains("dark_forest") || biome.contains("forest") || biome.contains("birch")) { pool.add("neon"); pool.add("shroom"); }
        if (biome.contains("desert") || biome.contains("savanna") || biome.contains("badlands") || biome.contains("plains") || biome.contains("meadow")) pool.add("root");
        if (biome.contains("mushroom")) pool.add("shroom");
        if (pool.isEmpty()) pool = ALL;
        return pool.get(ThreadLocalRandom.current().nextInt(pool.size()));
    }

    /** Новые чанки: иногда появляется небольшая россыпь диких трав. */
    @EventHandler
    public void onChunkLoad(ChunkLoadEvent e) {
        if (!e.isNewChunk() || !plugin.getConfig().getBoolean("wild-spawn", true)) return;
        if (ThreadLocalRandom.current().nextDouble() >= plugin.getConfig().getDouble("wild-chance", 0.15)) return;
        World world = e.getWorld();
        if (world.getEnvironment() != World.Environment.NORMAL) return;
        int cx = e.getChunk().getX(), cz = e.getChunk().getZ();
        // спавним чуть позже и в потоке региона этого чанка
        Bukkit.getRegionScheduler().runDelayed(plugin, world, cx, cz, t -> wildPatch(world, cx, cz), 40L);
    }

    void wildPatch(World world, int cx, int cz) {
        var random = ThreadLocalRandom.current();
        int centerX = (cx << 4) + random.nextInt(4, 12), centerZ = (cz << 4) + random.nextInt(4, 12);
        int count = random.nextInt(2, 5);
        String forced = null;
        for (int i = 0; i < count; i++) {
            int x = centerX + random.nextInt(-3, 4), z = centerZ + random.nextInt(-3, 4);
            if ((x >> 4) != cx || (z >> 4) != cz || !world.isChunkLoaded(cx, cz)) continue;
            Block ground = world.getHighestBlockAt(x, z);
            if (ground.getType() != Material.GRASS_BLOCK) continue;
            Block above = ground.getRelative(0, 1, 0);
            if (!above.getType().isAir() && above.getType() != Material.SHORT_GRASS) continue;
            if (plantAt(above) != null) continue;
            if (forced == null) forced = pick(ground); // в одной россыпи один вид
            above.setType(Material.AIR, false);
            spawn(above, forced, true);
        }
    }

    /** /smoke wild: проверка, создаёт россыпь рядом с игроком. */
    void wildTest(Player p) {
        Location l = p.getLocation();
        wildPatch(p.getWorld(), l.getBlockX() >> 4, l.getBlockZ() >> 4);
    }
}
