package me.voidwand;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.*;

public class VoidWand extends JavaPlugin implements Listener {
    private static final int RADIUS = 10;
    private static final int GROW_TICKS = 30;
    private static final int LIFE_TICKS = 160;
    private static final long COOLDOWN_MS = 12000;
    private static final double DAMAGE = 4.0; // lava rate: every 10 ticks
    private static final int STARS_PER_BLOCK = 4; // lower this if clients lag
    private final Set<LivingEntity> trapped = new HashSet<>();

    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Set<Display> displays = new HashSet<>();
    private final Random random = new Random();
    private NamespacedKey key;

    private record Piece(double dist, Location at, Material type, Transformation shape, boolean shard) {}

    @Override
    public void onEnable() {
        key = new NamespacedKey(this, "wand");
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        new ArrayList<>(trapped).forEach(this::release);
        displays.forEach(Entity::remove);
        displays.clear();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p)) return true;
        ItemStack wand = new ItemStack(Material.BLAZE_ROD);
        ItemMeta meta = wand.getItemMeta();
        meta.displayName(Component.text("Void Wand", NamedTextColor.DARK_PURPLE));
        meta.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
        wand.setItemMeta(meta);
        p.getInventory().addItem(wand);
        return true;
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack item = e.getItem();
        if (item == null || !item.hasItemMeta()
                || !item.getItemMeta().getPersistentDataContainer().has(key, PersistentDataType.BYTE)) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        long now = System.currentTimeMillis();
        long left = cooldowns.getOrDefault(p.getUniqueId(), 0L) - now;
        if (left > 0) {
            p.sendActionBar(Component.text("Recharging: " + (left / 1000 + 1) + "s", NamedTextColor.GRAY));
            return;
        }
        Block target = p.getTargetBlockExact(40);
        if (target == null) {
            p.sendActionBar(Component.text("Aim at the ground", NamedTextColor.GRAY));
            return;
        }
        cooldowns.put(p.getUniqueId(), now + COOLDOWN_MS);
        cast(p, target.getLocation().add(0.5, 1, 0.5));
    }

    /** Top of the ground in this column, or null. Handles slabs, snow, liquids. */
    private Double surface(World w, int x, int z, int baseY) {
        for (int y = baseY + 8; y >= baseY - 10; y--) {
            Block b = w.getBlockAt(x, y, z);
            if (b.isPassable() && !b.isLiquid()) continue;
            Block above = b.getRelative(0, 1, 0);
            if (!above.isPassable() || above.isLiquid()) continue;
            return b.isLiquid() ? y + 0.9 : b.getBoundingBox().getMaxY();
        }
        return null;
    }

    private Transformation box(double tx, double ty, double tz, double sx, double sy, double sz, double angle) {
        return new Transformation(new Vector3f((float) tx, (float) ty, (float) tz),
                new Quaternionf().rotateY((float) angle),
                new Vector3f((float) sx, (float) sy, (float) sz), new Quaternionf());
    }

    private Material starColor() {
        Material[] c = {Material.PURPLE_CONCRETE, Material.PURPLE_CONCRETE, Material.MAGENTA_CONCRETE,
                Material.CYAN_CONCRETE, Material.BLUE_CONCRETE};
        return c[random.nextInt(c.length)];
    }

    private List<Piece> plan(Location c, Map<List<Integer>, Double> cells) {
        World w = c.getWorld();
        List<Piece> pieces = new ArrayList<>();
        double phase = random.nextDouble() * 6.28;
        for (int x = -RADIUS - 2; x <= RADIUS + 2; x++) {
            for (int z = -RADIUS - 2; z <= RADIUS + 2; z++) {
                double a = Math.atan2(z, x);
                double edge = RADIUS * (0.85 + 0.15 * Math.sin(3 * a + phase) + 0.08 * Math.sin(7 * a));
                if (Math.hypot(x, z) > edge) continue;
                int bx = c.getBlockX() + x, bz = c.getBlockZ() + z;
                Double y = surface(w, bx, bz, c.getBlockY() - 1);
                if (y != null) cells.put(List.of(bx, bz), y);
            }
        }
        int[][] sides = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
        cells.forEach((cell, y) -> {
            int x = cell.get(0), z = cell.get(1);
            double dist = Math.hypot(x + 0.5 - c.getX(), z + 0.5 - c.getZ());
            Location at = new Location(w, x, y, z);
            pieces.add(new Piece(dist, at, Material.BLACK_CONCRETE, box(0, 0.005, 0, 1, 0.01, 1, 0), false));
            for (int i = 0; i < STARS_PER_BLOCK; i++) {
                double sx = random.nextDouble() * 0.9, sz = random.nextDouble() * 0.9;
                double size = 0.03 + random.nextDouble() * 0.04;
                pieces.add(new Piece(dist, at, starColor(), box(sx, 0.017, sz, size, 0.004, size, 0), false));
            }
            if (random.nextInt(6) == 0) { // green plus-shaped star
                double sx = 0.2 + random.nextDouble() * 0.6, sz = 0.2 + random.nextDouble() * 0.6;
                pieces.add(new Piece(dist, at, Material.LIME_CONCRETE, box(sx - 0.15, 0.022, sz - 0.025, 0.3, 0.004, 0.05, 0), false));
                pieces.add(new Piece(dist, at, Material.LIME_CONCRETE, box(sx - 0.025, 0.023, sz - 0.15, 0.05, 0.004, 0.3, 0), false));
            }
            for (int[] d : sides) {
                Double other = cells.get(List.of(x + d[0], z + d[1]));
                boolean alongZ = d[0] != 0;
                if (other == null) { // white rim
                    pieces.add(new Piece(dist, at, Material.WHITE_CONCRETE, box(
                            d[0] > 0 ? 0.88 : 0, 0.025, d[1] > 0 ? 0.88 : 0,
                            alongZ ? 0.12 : 1, 0.03, alongZ ? 1 : 0.12, 0), false));
                    continue;
                }
                double drop = y - other;
                if (drop < 0.05) continue;
                // cover the step face so the void stays unbroken on slopes and cliffs
                double fx = d[0] > 0 ? 1.002 : d[0] < 0 ? -0.012 : 0;
                double fz = d[1] > 0 ? 1.002 : d[1] < 0 ? -0.012 : 0;
                pieces.add(new Piece(dist, at, Material.BLACK_CONCRETE, box(fx, -drop, fz,
                        alongZ ? 0.01 : 1, drop, alongZ ? 1 : 0.01, 0), false));
                for (int i = 0; i < Math.min(8, (int) Math.ceil(drop * 3)); i++) {
                    double along = random.nextDouble() * 0.9, up = -random.nextDouble() * drop;
                    pieces.add(new Piece(dist, at, starColor(), box(
                            alongZ ? fx + d[0] * 0.008 : along, up, alongZ ? along : fz + d[1] * 0.008,
                            alongZ ? 0.008 : 0.05, 0.05, alongZ ? 0.05 : 0.008, 0), false));
                }
            }
        });
        // jagged cracks: white over the void, black where they split open ground
        for (int i = 0; i < 10; i++) {
            double base = i * Math.PI / 5 + random.nextDouble() * 0.4;
            double px = c.getX(), pz = c.getZ(), travelled = 0;
            while (travelled < RADIUS + 7) {
                double a = base + (random.nextDouble() - 0.5) * 1.8;
                double len = 1.2 + random.nextDouble() * 1.5;
                double nx = px + Math.cos(a) * len, nz = pz + Math.sin(a) * len;
                // short steps so cracks follow the ground
                for (double t = 0; t < len; t += 0.4) {
                    double qx = px + Math.cos(a) * t, qz = pz + Math.sin(a) * t;
                    int bx = (int) Math.floor(qx), bz = (int) Math.floor(qz);
                    Double y = surface(w, bx, bz, c.getBlockY() - 1);
                    if (y == null) continue;
                    Material m = cells.containsKey(List.of(bx, bz)) ? Material.WHITE_CONCRETE : Material.BLACK_CONCRETE;
                    Vector3f off = new Quaternionf().rotateY((float) -a).transform(new Vector3f(0, 0, -0.04f));
                    pieces.add(new Piece(travelled + t, new Location(w, qx, y, qz), m,
                            box(off.x, 0.03, off.z, Math.min(0.45, len - t), 0.008, 0.08, -a), false));
                }
                px = nx;
                pz = nz;
                travelled += len * 0.75;
            }
        }
        // floating white rings, each a diamond that faces the viewer
        for (int i = 0; i < 9; i++) {
            double a = random.nextDouble() * 6.28, dist = random.nextDouble() * RADIUS;
            Location at = c.clone().add(Math.cos(a) * dist, 1 + random.nextDouble() * 4, Math.sin(a) * dist);
            double r = 0.15 + random.nextDouble() * 0.25;
            double[][] corners = {{r, 0, 135}, {0, r, 225}, {-r, 0, 315}, {0, -r, 45}};
            for (double[] k : corners) {
                pieces.add(new Piece(dist, at, Material.WHITE_CONCRETE, new Transformation(
                        new Vector3f((float) k[0], (float) k[1], 0),
                        new Quaternionf().rotateZ((float) Math.toRadians(k[2])),
                        new Vector3f((float) (r * 1.41), 0.04f, 0.04f), new Quaternionf()), true));
            }
        }
        // vertical tears ripping up into the sky
        for (int i = 0; i < 5; i++) {
            double a = i * Math.PI * 0.4 + random.nextDouble(), dist = RADIUS * 0.8;
            int bx = (int) Math.floor(c.getX() + Math.cos(a) * dist), bz = (int) Math.floor(c.getZ() + Math.sin(a) * dist);
            Double y = surface(w, bx, bz, c.getBlockY() - 1);
            if (y == null) continue;
            Location at = new Location(w, bx + 0.5, y, bz + 0.5);
            double yaw = random.nextDouble() * 3.14, up = 0;
            for (int seg = 0; seg < 5; seg++) {
                double width = 0.9 - seg * 0.15, h = 1 + random.nextDouble() * 0.6;
                double shift = random.nextDouble() * 0.5 - 0.25;
                double[][] parts = {{shift - width / 2, width, 0.03}, {shift - width / 2 - 0.07, 0.07, 0.05},
                        {shift + width / 2, 0.07, 0.05}};
                for (int p = 0; p < 3; p++) {
                    Vector3f off = new Quaternionf().rotateY((float) yaw)
                            .transform(new Vector3f((float) parts[p][0], 0, (float) (-parts[p][2] / 2)));
                    pieces.add(new Piece(dist + seg * 0.8, at, p == 0 ? Material.BLACK_CONCRETE : Material.WHITE_CONCRETE,
                            box(off.x, up, off.z, parts[p][1], h, parts[p][2], yaw), false));
                }
                up += h;
            }
        }
        pieces.sort(Comparator.comparingDouble(Piece::dist));
        return pieces;
    }

    private void trap(LivingEntity le) {
        trapped.add(le);
        le.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 10, 3, false, false));
        le.setFreezeTicks(le.getMaxFreezeTicks() - 1); // powder snow overlay and shiver
        AttributeInstance jump = le.getAttribute(Attribute.JUMP_STRENGTH);
        if (jump != null) {
            jump.removeModifier(key);
            jump.addTransientModifier(new AttributeModifier(key, -0.7,
                    AttributeModifier.Operation.MULTIPLY_SCALAR_1, EquipmentSlotGroup.ANY));
        }
        Vector v = le.getVelocity();
        if (le.getTicksLived() % 2 == 0 && !(le instanceof Player))
            le.setVelocity(new Vector(v.getX() * 0.3, Math.min(v.getY(), 0), v.getZ() * 0.3));
    }

    private void release(LivingEntity le) {
        trapped.remove(le);
        AttributeInstance jump = le.getAttribute(Attribute.JUMP_STRENGTH);
        if (jump != null) jump.removeModifier(key);
        le.setFreezeTicks(0);
    }

    private void cast(Player caster, Location center) {
        World w = center.getWorld();
        Map<List<Integer>, Double> cells = new HashMap<>();
        List<Piece> pieces = plan(center, cells);
        Set<LivingEntity> held = new HashSet<>();
        List<Display> mine = new ArrayList<>();
        // beam from the wand
        Location eye = caster.getEyeLocation();
        Vector path = center.toVector().subtract(eye.toVector());
        for (double d = 1; d < path.length(); d += 0.4)
            w.spawnParticle(Particle.END_ROD, eye.clone().add(path.clone().normalize().multiply(d)), 1, 0, 0, 0, 0);
        w.playSound(center, Sound.BLOCK_END_PORTAL_SPAWN, 1f, 1.4f);

        new BukkitRunnable() {
            int tick = -20, next = 0;

            @Override
            public void run() {
                if (tick < 0) { // charge-up: closing spiral and heartbeat
                    double shrink = -tick / 4.0;
                    for (int k = 0; k < 4; k++) {
                        double a = tick * 0.5 + k * Math.PI / 2;
                        w.spawnParticle(Particle.END_ROD, center.clone().add(Math.cos(a) * shrink,
                                (20 + tick) * 0.1, Math.sin(a) * shrink), 2, 0.05, 0.05, 0.05, 0);
                    }
                    if (tick % 7 == 0) w.playSound(center, Sound.ENTITY_WARDEN_HEARTBEAT, 2f, 0.8f);
                    tick++;
                    return;
                }
                if (tick == 0) {
                    w.strikeLightningEffect(center);
                    w.playSound(center, Sound.ENTITY_ENDER_DRAGON_GROWL, 1f, 0.6f);
                }
                double reach = (RADIUS + 9) * Math.min(1.0, (double) tick / GROW_TICKS);
                while (next < pieces.size() && pieces.get(next).dist() <= reach) {
                    Piece piece = pieces.get(next++);
                    BlockDisplay d = w.spawn(piece.at(), BlockDisplay.class, b -> {
                        b.setBlock(piece.type().createBlockData());
                        b.setTransformation(piece.shape());
                        b.setBrightness(new Display.Brightness(15, 15));
                        b.setPersistent(false);
                        if (piece.shard()) b.setBillboard(Display.Billboard.CENTER);
                    });
                    mine.add(d);
                    displays.add(d);
                }
                if (tick <= GROW_TICKS) { // shockwave at the leading edge
                    for (int k = 0; k < 80; k++) {
                        double a = k * Math.PI / 40;
                        w.spawnParticle(Particle.END_ROD, center.clone().add(Math.cos(a) * reach, 0.4, Math.sin(a) * reach),
                                1, 0, 0.3, 0, 0.02);
                    }
                }
                // matter streaming into the void, faster near the end
                w.spawnParticle(Particle.REVERSE_PORTAL, center.clone().add(0, 1, 0),
                        tick > LIFE_TICKS - 40 ? 120 : 20, RADIUS / 2.0, 1.5, RADIUS / 2.0, 0.05);
                if (tick == LIFE_TICKS - 40) w.playSound(center, Sound.ENTITY_WARDEN_SONIC_CHARGE, 3f, 0.6f);
                double r = Math.min(reach, RADIUS + 2);
                Set<LivingEntity> inside = new HashSet<>();
                for (Entity en : w.getNearbyEntities(center, r, 14, r)) {
                    if (!(en instanceof LivingEntity le) || en.equals(caster) || en instanceof ArmorStand || le.isDead()) continue;
                    if (le instanceof Player t && (!w.getPVP() || t.getGameMode() == GameMode.CREATIVE
                            || t.getGameMode() == GameMode.SPECTATOR)) continue;
                    Location l = le.getLocation();
                    Double top = cells.get(List.of(l.getBlockX(), l.getBlockZ()));
                    if (top == null || l.getY() - top > 1.3 || l.getY() - top < -0.6
                            || Math.hypot(l.getX() - center.getX(), l.getZ() - center.getZ()) > r) continue;
                    inside.add(le);
                    trap(le);
                    le.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 40, 0, false, false));
                    if (tick % 10 == 0) le.damage(DAMAGE, caster);
                }
                held.stream().filter(le -> !inside.contains(le)).forEach(VoidWand.this::release);
                held.clear();
                held.addAll(inside);
                if (++tick >= LIFE_TICKS) {
                    w.spawnParticle(Particle.REVERSE_PORTAL, center.clone().add(0, 1, 0), 600, 3, 1, 3, 0.4);
                    w.playSound(center, Sound.ENTITY_WARDEN_SONIC_BOOM, 1.5f, 0.7f);
                    for (LivingEntity le : held) {
                        release(le);
                        le.damage(8, caster);
                        le.setVelocity(new Vector(0, 1.3, 0));
                    }
                    for (int h = 0; h < 14; h += 2)
                        w.spawnParticle(Particle.SONIC_BOOM, center.clone().add(0, h, 0), 1);
                    w.spawnParticle(Particle.EXPLOSION_EMITTER, center.clone().add(0, 1, 0), 4, 3, 1, 3, 0);
                    w.strikeLightningEffect(center);
                    mine.forEach(Entity::remove);
                    mine.forEach(displays::remove);
                    cancel();
                }
            }
        }.runTaskTimer(this, 0L, 1L);
    }
}
