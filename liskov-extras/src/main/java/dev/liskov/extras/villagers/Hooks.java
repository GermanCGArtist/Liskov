package dev.liskov.extras.villagers;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * The villager mixins are optional, so a failed one only leaves a log line. This records which hooks really ended up
 * in the game's classes; sleeping is refused unless all of them did.
 */
public final class Hooks implements IMixinConfigPlugin {
    /** Every hook by target class. A handler must be called, an accessor must exist. */
    private static final Map<String, List<String>> NEEDED = new TreeMap<>(Map.of(
            "net.minecraft.world.entity.npc.villager.Villager", List.of("liskov$interact", "liskov$pickUp", "@liskov$step"),
            "net.minecraft.world.level.chunk.LevelChunk", List.of("liskov$blockChanged"),
            "net.minecraft.world.entity.ai.village.poi.PoiManager",
            List.of("liskov$added", "liskov$removed", "liskov$released"),
            "net.minecraft.world.level.block.entity.BellBlockEntity", List.of("liskov$rung"),
            "net.minecraft.world.entity.raid.Raids", List.of("liskov$raid"),
            "net.minecraft.world.entity.item.ItemEntity", List.of("liskov$item"),
            "net.minecraft.world.entity.ai.behavior.WorkAtPoi", List.of("@liskov$start"),
            "net.minecraft.world.entity.ai.sensing.VillagerHostilesSensor", List.of("@liskov$ranges")));
    private static final Set<String> APPLIED = ConcurrentHashMap.newKeySet();
    /** MixinExtras applies the brain hook after {@link #postApply}, so VillagerSleep tries it out instead. */
    static final String BRAIN = "liskov$brain";
    private static boolean brainFailed;

    static void brainTried(boolean works) { brainFailed = !works; }

    /** Loads all targets, so that {@link #unavailable} does not report a class the game has not used yet. */
    static void loadTargets() {
        for (String target : NEEDED.keySet()) {
            try {
                Class.forName(target);
            } catch (ClassNotFoundException | LinkageError e) {
                // stays missing and is reported
            }
        }
    }

    /** The missing hooks, or null if sleeping can work. */
    static String unavailable() {
        Set<String> missing = new TreeSet<>();
        NEEDED.values().forEach(missing::addAll);
        missing.removeAll(APPLIED);
        if (brainFailed) missing.add(BRAIN);
        return missing.isEmpty() ? null : "hooks not applied: " + String.join(", ", missing).replace("@", "");
    }

    static void inspect(String targetClassName, ClassNode target) {
        for (String hook : NEEDED.getOrDefault(targetClassName, List.of()))
            if (present(target, hook)) APPLIED.add(hook);
    }

    static boolean present(ClassNode target, String hook) {
        for (MethodNode method : target.methods) {
            if (hook.startsWith("@")) {
                if (method.name.startsWith(hook.substring(1))) return true; // static ones get a suffix
                continue;
            }
            for (var insn : method.instructions)
                if (insn instanceof MethodInsnNode call && call.owner.equals(target.name)
                        && call.name.contains(hook) && !method.name.contains(hook)) return true;
        }
        return false;
    }

    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) { return true; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode target, String mixin, IMixinInfo info) {}
    @Override public void postApply(String targetClassName, ClassNode target, String mixin, IMixinInfo info) {
        inspect(targetClassName, target);
    }
}
