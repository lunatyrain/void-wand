package me.voidwand;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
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
    private static final int LIFE_TICKS = 140;
    private static final long COOLDOWN_MS = 12000;
    private static final double DAMAGE = 3.0; // per half second

    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Set<Display> displays = new HashSet<>();
    private final Random random = new Random();
    private NamespacedKey key;

    private record Piece(double dist, Location at, Material type, Transformation shape) {}

    @Override
    public void onEnable() {
        key = new NamespacedKey(this, "wand");
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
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

    /** Height of the top face of the ground near baseY, or null. */
    private Double surface(World w, int x, int z, int baseY) {
        for (int y = baseY + 4; y >= baseY - 5; y--) {
            if (w.getBlockAt(x, y, z).getType().isSolid() && !w.getBlockAt(x, y + 1, z).getType().isSolid())
                return y + 1.0;
        }
        return null;
    }

    private Transformation box(float tx, float ty, float tz, float sx, float sy, float sz, float angle) {
        return new Transformation(new Vector3f(tx, ty, tz), new Quaternionf().rotateY(angle),
                new Vector3f(sx, sy, sz), new Quaternionf());
    }

    private List<Piece> plan(Location c) {
        World w = c.getWorld();
        List<Piece> pieces = new ArrayList<>();
        Map<List<Integer>, Double> cells = new HashMap<>();
        double phase = random.nextDouble() * 6.28;
        for (int x = -RADIUS - 2; x <= RADIUS + 2; x++) {
            for (int z = -RADIUS - 2; z <= RADIUS + 2; z++) {
                double a = Math.atan2(z, x);
                double edge = RADIUS * (0.85 + 0.15 * Math.sin(3 * a + phase) + 0.08 * Math.sin(7 * a));
                if (Math.hypot(x, z) > edge) continue;
                Double y = surface(w, c.getBlockX() + x, c.getBlockZ() + z, c.getBlockY() - 1);
                if (y != null) cells.put(List.of(x, z), y);
            }
        }
        cells.forEach((cell, y) -> {
            int x = cell.get(0), z = cell.get(1);
            double dist = Math.hypot(x, z);
            Location at = new Location(w, c.getBlockX() + x, y + 0.01, c.getBlockZ() + z);
            pieces.add(new Piece(dist, at, Material.BLACK_CONCRETE, box(0, 0, 0, 1, 0.02f, 1, 0)));
            // white rim on every side that has no neighbour
            int[][] sides = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
            for (int[] s : sides) {
                if (cells.containsKey(List.of(x + s[0], z + s[1]))) continue;
                boolean alongZ = s[0] != 0;
                pieces.add(new Piece(dist, at, Material.WHITE_CONCRETE, box(
                        s[0] > 0 ? 0.9f : 0, 0.02f, s[1] > 0 ? 0.9f : 0,
                        alongZ ? 0.1f : 1, 0.04f, alongZ ? 1 : 0.1f, 0)));
            }
        });
        // jagged cracks, reaching past the void
        for (int i = 0; i < 8; i++) {
            double base = i * Math.PI / 4 + random.nextDouble() * 0.5;
            double px = c.getX(), pz = c.getZ(), travelled = 0;
            while (travelled < RADIUS + 3) {
                double a = base + (random.nextDouble() - 0.5) * 1.8;
                double len = 1.2 + random.nextDouble() * 1.5;
                double nx = px + Math.cos(a) * len, nz = pz + Math.sin(a) * len;
                Double y = surface(w, (int) Math.floor((px + nx) / 2), (int) Math.floor((pz + nz) / 2), c.getBlockY() - 1);
                if (y != null) {
                    Quaternionf rot = new Quaternionf().rotateY((float) -a);
                    Vector3f offset = rot.transform(new Vector3f(0, 0, -0.06f));
                    pieces.add(new Piece(travelled, new Location(w, px, y + 0.05, pz), Material.WHITE_CONCRETE,
                            box(offset.x, 0, offset.z, (float) len, 0.02f, 0.12f, (float) -a)));
                }
                px = nx;
                pz = nz;
                travelled += len * 0.75;
            }
        }
        pieces.sort(Comparator.comparingDouble(Piece::dist));
        return pieces;
    }

    private void cast(Player caster, Location center) {
        World w = center.getWorld();
        List<Piece> pieces = plan(center);
        List<Display> mine = new ArrayList<>();
        // beam from the wand
        Location eye = caster.getEyeLocation();
        Vector path = center.toVector().subtract(eye.toVector());
        for (double d = 1; d < path.length(); d += 0.4)
            w.spawnParticle(Particle.END_ROD, eye.clone().add(path.clone().normalize().multiply(d)), 1, 0, 0, 0, 0);
        w.playSound(center, Sound.BLOCK_END_PORTAL_SPAWN, 1f, 1.4f);

        new BukkitRunnable() {
            int tick = 0, next = 0;

            @Override
            public void run() {
                double reach = (RADIUS + 4) * Math.min(1.0, (double) tick / GROW_TICKS);
                while (next < pieces.size() && pieces.get(next).dist() <= reach) {
                    Piece piece = pieces.get(next++);
                    BlockDisplay d = w.spawn(piece.at(), BlockDisplay.class, b -> {
                        b.setBlock(piece.type().createBlockData());
                        b.setTransformation(piece.shape());
                        b.setBrightness(new Display.Brightness(15, 15));
                        b.setPersistent(false);
                    });
                    mine.add(d);
                    displays.add(d);
                }
                // stars and floating shards
                double r = Math.min(reach, RADIUS);
                for (int i = 0; i < 25; i++) {
                    double a = random.nextDouble() * 6.28, dist = Math.sqrt(random.nextDouble()) * r;
                    Location star = center.clone().add(Math.cos(a) * dist, 0.15, Math.sin(a) * dist);
                    Color color = random.nextBoolean() ? Color.fromRGB(170, 60, 255) : Color.fromRGB(120, 255, 60);
                    w.spawnParticle(Particle.DUST, star, 1, 0, 0, 0, 0, new Particle.DustOptions(color, 0.8f));
                    if (i < 2) w.spawnParticle(Particle.END_ROD, star.add(0, random.nextDouble() * 4, 0), 1, 0, 0, 0, 0.01);
                }
                if (tick % 10 == 0) {
                    for (Entity en : w.getNearbyEntities(center, r, 5, r)) {
                        if (!(en instanceof LivingEntity le) || en.equals(caster) || en instanceof ArmorStand) continue;
                        if (le instanceof Player t && (!w.getPVP() || t.getGameMode() == GameMode.CREATIVE
                                || t.getGameMode() == GameMode.SPECTATOR)) continue;
                        le.damage(DAMAGE, caster);
                        Vector pull = center.toVector().subtract(le.getLocation().toVector()).setY(0);
                        if (pull.lengthSquared() > 1) le.setVelocity(pull.normalize().multiply(0.35).setY(0.15));
                    }
                    w.playSound(center, Sound.BLOCK_GLASS_BREAK, 0.8f, 0.5f);
                }
                if (++tick >= LIFE_TICKS) {
                    w.spawnParticle(Particle.REVERSE_PORTAL, center.clone().add(0, 1, 0), 600, 3, 1, 3, 0.4);
                    w.playSound(center, Sound.ENTITY_WARDEN_SONIC_BOOM, 1.5f, 0.7f);
                    mine.forEach(Entity::remove);
                    mine.forEach(displays::remove);
                    cancel();
                }
            }
        }.runTaskTimer(this, 0L, 1L);
    }
}
