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
    private static final int LIFE_TICKS = 240;
    private static final long COOLDOWN_MS = 12000;
    private static final double DAMAGE = 4.0; // lava rate: every 10 ticks
    private static final int PULSE_TICKS = 60;
    private final Set<LivingEntity> trapped = new HashSet<>();

    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Set<Display> displays = new HashSet<>();
    private final Random random = new Random();
    private NamespacedKey key;

    private record Piece(double dist, double max, Location at, String model, Transformation shape, boolean orb) {}

    @Override
    public void onEnable() {
        key = new NamespacedKey(this, "wand");
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        new ArrayList<>(trapped).forEach(this::release);
        new ArrayList<>(eaten).forEach(this::spit);
        displays.forEach(Entity::remove);
        displays.clear();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p)) return true;
        ItemStack wand = new ItemStack(Material.BLAZE_ROD);
        ItemMeta meta = wand.getItemMeta();
        meta.displayName(Component.text("Void Wand", NamedTextColor.DARK_PURPLE));
        meta.setItemModel(new NamespacedKey("voidwand", "wand"));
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

    private ItemStack model(String name) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(new NamespacedKey("voidwand", name));
        item.setItemMeta(meta);
        return item;
    }

    private List<Piece> plan(Location c, Map<List<Integer>, Double> cells) {
        World w = c.getWorld();
        List<Piece> pieces = new ArrayList<>();
        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int z = -RADIUS; z <= RADIUS; z++) {
                if (Math.hypot(x, z) > RADIUS + 0.5) continue;
                int bx = c.getBlockX() + x, bz = c.getBlockZ() + z;
                Double y = surface(w, bx, bz, c.getBlockY() - 1);
                if (y != null) cells.put(List.of(bx, bz), y);
            }
        }
        int[][] sides = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
        double never = 1000;
        cells.forEach((cell, y) -> {
            int x = cell.get(0), z = cell.get(1);
            double dist = Math.hypot(x + 0.5 - c.getX(), z + 0.5 - c.getZ());
            Location at = new Location(w, x, y, z);
            pieces.add(new Piece(dist, never, at, "galaxy" + random.nextInt(4), box(0, 0.005, 0, 1, 0.01, 1, 0), false));
            for (int[] d : sides) {
                Double other = cells.get(List.of(x + d[0], z + d[1]));
                double nd = other == null ? never : Math.hypot(x + d[0] + 0.5 - c.getX(), z + d[1] + 0.5 - c.getZ());
                boolean alongZ = d[0] != 0;
                if (nd > dist) { // rim follows the pulsing edge
                    pieces.add(new Piece(dist, nd, at, "rim", box(
                            d[0] > 0 ? 0.88 : 0, 0.02, d[1] > 0 ? 0.88 : 0,
                            alongZ ? 0.12 : 1, 0.02, alongZ ? 1 : 0.12, 0), false));
                }
                if (other == null || y - other < 0.05) continue;
                double drop = y - other;
                double fx = d[0] > 0 ? 1.002 : d[0] < 0 ? -0.012 : 0;
                double fz = d[1] > 0 ? 1.002 : d[1] < 0 ? -0.012 : 0;
                for (double done = 0; done < drop; done++) { // one tile per block keeps stars unstretched
                    double h = Math.min(1, drop - done);
                    pieces.add(new Piece(Math.max(dist, nd), never, at, "galaxy" + random.nextInt(4),
                            box(fx, -done - h, fz, alongZ ? 0.01 : 1, h, alongZ ? 1 : 0.01, 0), false));
                }
            }
        });
        for (int i = 0; i < 14; i++) { // round floating star rings
            double a = random.nextDouble() * 6.28, dist = random.nextDouble() * RADIUS;
            double size = 0.25 + random.nextDouble() * 0.5;
            Location at = c.clone().add(Math.cos(a) * dist, 0.8 + random.nextDouble() * 4, Math.sin(a) * dist);
            pieces.add(new Piece(dist, never, at, "orb",
                    box(-size / 2, -size / 2, 0, size, size, 0.001, 0), true));
        }
        return pieces;
    }

    /** Two smooth galaxy arms. */
    private void spiral(Location c, double radius, double turn) {
        for (int arm = 0; arm < 2; arm++) {
            for (double t = 0.1; t <= 1; t += 0.05) {
                double a = turn + arm * Math.PI + t * 4;
                Color color = Color.fromRGB((int) (90 + 160 * t), 110, 255);
                c.getWorld().spawnParticle(Particle.DUST, c.clone().add(Math.cos(a) * radius * t, 0.2, Math.sin(a) * radius * t),
                        1, 0, 0, 0, 0, new Particle.DustOptions(color, 0.9f));
            }
        }
    }

    private final Set<Entity> eaten = new HashSet<>();

    /** Hides the target from other players. Nothing is deleted. */
    private void devour(Entity e) {
        if (!eaten.add(e)) return;
        for (Player viewer : getServer().getOnlinePlayers())
            if (!viewer.equals(e)) viewer.hideEntity(this, e);
        Location at = e.getLocation().add(0, e.getHeight() / 2, 0);
        float size = (float) Math.max(1.8, e.getHeight() * 1.6);
        ItemDisplay maw = at.getWorld().spawn(at, ItemDisplay.class, d -> {
            d.setItemStack(model("maw"));
            d.setBillboard(Display.Billboard.CENTER);
            d.setBrightness(new Display.Brightness(15, 15));
            d.setTransformation(flat(0.1f));
            d.setPersistent(false);
        });
        displays.add(maw);
        at.getWorld().playSound(at, "voidwand:devour", 2f, 0.85f + random.nextFloat() * 0.3f);
        at.getWorld().spawnParticle(Particle.REVERSE_PORTAL, at, 80, 0.3, 0.5, 0.3, 0.2);
        animate(maw, size, 1);
        animate(maw, 0f, 10);
        getServer().getScheduler().runTaskLater(this, () -> {
            maw.remove();
            displays.remove(maw);
        }, 18);
    }

    private Transformation flat(float size) {
        return new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(size, size, 0.001f), new Quaternionf());
    }

    private void animate(Display d, float size, long delay) {
        getServer().getScheduler().runTaskLater(this, () -> {
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(7);
            d.setTransformation(flat(size));
        }, delay);
    }

    private void spit(Entity e) {
        if (!eaten.remove(e)) return;
        for (Player viewer : getServer().getOnlinePlayers()) viewer.showEntity(this, e);
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent e) {
        release(e.getPlayer());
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
        spit(le);
        AttributeInstance jump = le.getAttribute(Attribute.JUMP_STRENGTH);
        if (jump != null) jump.removeModifier(key);
        le.setFreezeTicks(0);
    }

    private void cast(Player caster, Location center) {
        World w = center.getWorld();
        Map<List<Integer>, Double> cells = new HashMap<>();
        List<Piece> pieces = plan(center, cells);
        Set<LivingEntity> held = new HashSet<>();
        Set<Entity> loose = new HashSet<>(); // swallowed items and projectiles
        Display[] shown = new Display[pieces.size()];
        w.playSound(center, "voidwand:charge", 3f, 1f);

        new BukkitRunnable() {
            int tick = -20;

            @Override
            public void run() {
                if (tick < 0) {
                    spiral(center, -tick / 4.0, tick * 0.5);
                    tick++;
                    return;
                }
                if (tick == 0) w.playSound(center, "voidwand:open", 3f, 1f);
                if (tick % PULSE_TICKS == 0 && tick < LIFE_TICKS - 40) w.playSound(center, "voidwand:pulse", 3f, 1f);
                if (tick == LIFE_TICKS - 16) w.playSound(center, "voidwand:collapse", 3f, 1f);
                double wave = 0.5 + 0.5 * Math.cos(2 * Math.PI * (tick - GROW_TICKS) / PULSE_TICKS);
                double r = tick < GROW_TICKS ? (RADIUS + 1.0) * tick / GROW_TICKS
                        : (RADIUS + 1) * (0.4 + 0.6 * wave);
                for (int i = 0; i < pieces.size(); i++) {
                    Piece piece = pieces.get(i);
                    boolean visible = piece.dist() <= r && r < piece.max();
                    if (shown[i] == null && visible) {
                        shown[i] = w.spawn(piece.at(), ItemDisplay.class, d -> {
                            d.setItemStack(model(piece.model()));
                            Transformation t = piece.shape(); // item models are centred, so shift by half
                            Vector3f mid = t.getLeftRotation().transform(new Vector3f(t.getScale()).mul(0.5f));
                            if (piece.orb()) {
                                d.setBillboard(Display.Billboard.CENTER);
                                mid.set(0, 0, 0);
                            } else {
                                mid.add(t.getTranslation());
                            }
                            d.setTransformation(new Transformation(mid, t.getLeftRotation(), t.getScale(), t.getRightRotation()));
                            d.setBrightness(new Display.Brightness(15, 15));
                            d.setPersistent(false);
                        });
                        displays.add(shown[i]);
                    } else if (shown[i] != null) {
                        shown[i].setViewRange(visible ? 1f : 0f);
                    }
                }
                spiral(center, r * 0.7, tick * 0.08);
                // once swallowed, victims stay gone until the void collapses
                held.removeIf(le -> {
                    boolean gone = !le.isValid() || le.isDead() || !le.getWorld().equals(w)
                            || le.getLocation().distance(center) > RADIUS + 8;
                    if (gone) release(le);
                    return gone;
                });
                for (Entity en : w.getNearbyEntities(center, r, 14, r)) {
                    if (en instanceof Display || en instanceof ArmorStand || en.equals(caster) || en.isDead()) continue;
                    if (en instanceof Player t && (!w.getPVP() || t.getGameMode() == GameMode.CREATIVE
                            || t.getGameMode() == GameMode.SPECTATOR)) continue;
                    Location l = en.getLocation();
                    Double top = cells.get(List.of(l.getBlockX(), l.getBlockZ()));
                    if (top == null || l.getY() - top > 3 || l.getY() - top < -0.6
                            || Math.hypot(l.getX() - center.getX(), l.getZ() - center.getZ()) > r) continue;
                    devour(en);
                    if (en instanceof LivingEntity le) held.add(le);
                    else loose.add(en);
                }
                for (LivingEntity le : held) {
                    trap(le);
                    le.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 40, 0, false, false));
                    if (tick % 10 == 0) le.damage(DAMAGE, caster);
                }
                if (++tick >= LIFE_TICKS) {
                    loose.forEach(VoidWand.this::spit);
                    for (LivingEntity le : held) {
                        release(le);
                        le.damage(8, caster);
                        le.setVelocity(new Vector(0, 1.3, 0));
                    }
                    w.spawnParticle(Particle.REVERSE_PORTAL, center.clone().add(0, 1, 0), 800, 3, 2, 3, 0.5);
                    w.spawnParticle(Particle.END_ROD, center.clone().add(0, 1, 0), 250, 0.5, 0.5, 0.5, 0.35);
                    for (Display d : shown) {
                        if (d == null) continue;
                        d.remove();
                        displays.remove(d);
                    }
                    cancel();
                }
            }
        }.runTaskTimer(this, 0L, 1L);
    }
}
