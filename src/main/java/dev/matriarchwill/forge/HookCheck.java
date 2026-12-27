package dev.matriarchwill.forge;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;
import org.spongepowered.asm.service.ServiceNotAvailableError;

/**
 * One plugin for all optional injections. Inspect untransformed Spore bytecode without
 * loading a target class. A matched mixin alone does not prove that an injection fired.
 */
public final class HookCheck implements IMixinConfigPlugin {
    private static volatile boolean fire, carrier, product, vector, guidance, mutation, income;

    @Override
    public boolean shouldApplyMixin(String target, String mixin) {
        if (!target.startsWith("com.Harbinger.Spore.")) return true;
        try {
            return MixinService.getService().getBytecodeProvider().getClassNode(target, false) != null;
        } catch (ClassNotFoundException | IOException | LinkageError | ServiceNotAvailableError | RuntimeException unavailable) {
            return false;
        }
    }

    /** Fail closed for an unknown or not yet verified hook. */
    public static boolean verified(String hook) {
        return switch (hook) {
            case "fire" -> fire;
            case "carrier" -> carrier;
            case "product" -> product;
            case "vector" -> vector;
            case "guidance" -> guidance;
            case "mutation" -> mutation;
            case "income" -> income;
            default -> false;
        };
    }

    @Override
    public void postApply(String target, ClassNode type, String mixin, IMixinInfo info) {
        String hatch = "dev/matriarchwill/hatch/HatchHooks";
        String shots = "dev/matriarchwill/fire/FireSupport";
        Set<String> shoot = Set.of("m_6504_", "performRangedAttack");
        Set<String> baseTick = Set.of("baseTick", "m_6075_");
        switch (mixin.substring(mixin.lastIndexOf('.') + 1)) {
            case "MatriarchMixin" ->
                carrier = sites(type, Set.of("summonVerva"), hatch, "carrier") > 0;
            case "VerwaMixin" ->
                product = sites(type, Set.of("SummonStoredEntity"), hatch, "product") > 0;
            case "HowitzerMixin" -> {
                fire = sites(type, shoot, shots, "begin") > 0 && sites(type, shoot, shots, "after") > 0;
                vector = fire && sites(type, shoot, shots, "capture") > 0
                        && sites(type, shoot, shots, "redirectPoint") > 0;
            }
            case "FleshBombMixin" -> guidance = type.interfaces.contains(shots + "$Guidance");
            case "InfectedHumanMixin" ->
                mutation = type.interfaces.contains("dev/matriarchwill/evolution/MutationDraw$Host")
                        && sites(type, baseTick, type.name, "tickEvolution") == 1
                        && sites(type, baseTick, "dev/matriarchwill/evolution/MutationDraw$Slot", "candidates") == 1;
            case "ProtoIncomeMixin" -> income = sites(type, Set.of("tick", "m_8119_"),
                    "dev/matriarchwill/natural/ProtoIncome", "observe") == 2;
            default -> { /* Register verification here when new handlers are wired. */ }
        }
    }

    /** Count direct calls and calls inside an injected handler, with no recursive traversal. */
    private static int sites(ClassNode type, Set<String> methods, String owner, String hook) {
        int count = 0;
        for (var method : type.methods) {
            if (!methods.contains(method.name)) continue;
            for (var insn : method.instructions) {
                if (!(insn instanceof MethodInsnNode call)) continue;
                if (owner.equals(call.owner) && hook.equals(call.name)) count++;
                if (!type.name.equals(call.owner)) continue;
                for (var handler : type.methods) {
                    if (!handler.name.equals(call.name) || !handler.desc.equals(call.desc)) continue;
                    for (var op : handler.instructions) {
                        if (op instanceof MethodInsnNode site && owner.equals(site.owner)
                                && hook.equals(site.name)) count++;
                    }
                }
            }
        }
        return count;
    }

    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> mine, Set<String> others) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String target, ClassNode type, String mixin, IMixinInfo info) {}
}
