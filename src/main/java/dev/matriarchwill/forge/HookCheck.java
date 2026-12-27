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
    private static final Set<String> VERIFIED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Set<String> REQUIRED=Set.of("damage","vibration","carrier","womb","product","cradle","proto",
            "income","scan","fire","vector","guidance","airship","nuke","mutation","vent","knight","split","merge",
            "evolve_add","evolve_discard","natural_child","salvage_proto","salvage_womb","native_melee","native_ranged",
            "nuke_offset","sinker");
    private static final java.util.Map<String,Set<String>> GATES=new java.util.concurrent.ConcurrentHashMap<>();
    private static final Set<String> TARGETS=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final String ENTITY="com.Harbinger.Spore.Sentities.";
    private static final Set<String> SHOOT = Set.of("m_6504_", "performRangedAttack");
    private static final Set<String> TICK = Set.of("tick", "m_8119_");
    private static final String BASE = "dev/matriarchwill/";
    private static final String ORDNANCE=BASE+"forge/OrdnanceHooks";
    private static final String HATCH = BASE + "hatch/HatchHooks";
    private static final String FIRE = BASE + "fire/FireSupport";
    private static final String SPORE = BASE + "spore/SporeCoreAdapter";
    private static final String INCOME = BASE + "natural/ProtoIncome";

    private static void record(String hook, boolean ready) {
        if (ready) VERIFIED.add(hook);
        else VERIFIED.remove(hook);
    }

    private static void gate(String key,String target,IMixinInfo info,boolean installed) {
        var verified=GATES.computeIfAbsent(key,k -> java.util.concurrent.ConcurrentHashMap.newKeySet());
        String current=target.replace('/','.');
        if (installed) verified.add(current);
        else verified.remove(current);
        var required=info.getTargetClasses().stream().map(t -> t.replace('/','.'))
                .filter(t -> !t.endsWith(".TumoroidNuke") && !t.endsWith(".Sinker")).toList();
        TARGETS.addAll(required);
        record(key,!required.isEmpty() && verified.containsAll(required));
    }

    /** Force transformation, never class initialization, before selling a not-yet-encountered capability. */
    static void prepare(ClassLoader loader) {
        for (String name:List.of("BasicInfected.InfectedHuman","Calamities.Howitzer","Calamities.Hinderburg",
                "Projectile.FleshBomb","Utility.TumoroidNuke","Matriarch.Matriarch","Matriarch.Others.Cradle",
                "Matriarch.Others.Sinker","Organoids.Proto","Organoids.Womb","Organoids.Verwa","Fungoid.FungoidBlob",
                "EvolvedInfected.Knight","Fungoid.Worker$WorkerSplitGoal","Fungoid.Worker$WorkerMergeGoal","SporeVibrationUser"))
            TARGETS.add(ENTITY+name);
        for (int pass=0;pass<2;pass++) for (String target:List.copyOf(TARGETS)) {
            try { Class.forName(target,false,loader); }
            catch (ClassNotFoundException | LinkageError missing) { /* The affected capability remains unavailable. */ }
        }
    }
    public static boolean ready(String... hooks) {
        for (String name:hooks) if (!verified(name)) return false;
        return true;
    }
    public static String diagnostic() {
        var missing=new java.util.TreeSet<>(REQUIRED);
        missing.removeAll(VERIFIED);
        return "hooks="+(REQUIRED.size()-missing.size())+"/"+REQUIRED.size()+" unavailable="+missing;
    }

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
        return VERIFIED.contains(hook);
    }

    @Override
    public void postApply(String target, ClassNode type, String mixin, IMixinInfo info) {
        String name = mixin.substring(mixin.lastIndexOf('.') + 1);
        switch (name) {
            case "MatriarchMixin" -> {
                boolean complete = true;
                for (String method : List.of("summonVerva","summonOrganoid","summonCradle","summonWomb"))
                    complete &= sites(type,Set.of(method),HATCH,"carrier") > 0
                            && sites(type,Set.of(method),HATCH,"can") > 0;
                record("carrier",complete && sites(type,Set.of("spawnAndLearnStuff"),HATCH,"can") >= 2
                        && sites(type,Set.of("generateProtectiveWomb"),HATCH,"shell") > 0
                        && sites(type,Set.of("summonWombs"),HATCH,"can") > 0
                        && sites(type,Set.of("summonWombs"),HATCH,"beginShell")==1
                        && sites(type,Set.of("summonWombs"),HATCH,"endShell")>0
                        && injected(type,Set.of("summonOrganoid"),"mw$remember"));
            }
            case "VerwaMixin" -> {
                if (target.endsWith(".FungoidBlob"))
                    record("natural_child",sites(type,Set.of("summonEntity"),HATCH,"naturalChild")==1);
                else record("product",sites(type,Set.of("SummonStoredEntity"),HATCH,"product")>0);
            }
            case "WombMixin" -> {
                record("womb",sites(type,Set.of("summon"),HATCH,"product")>0
                        && sites(type,Set.of("summon"),HATCH,"wombPool")==1);
                record("salvage_womb",sites(type,Set.of("AssimilateNearbyInfected"),HATCH,"salvage")==1);
            }
            case "CradleMixin" -> record("cradle",sites(type,Set.of("summonBlob"),HATCH,"nativeAdd") > 0
                    && sites(type,TICK,INCOME,"observe") == 2);
            case "ProtoMixin" -> {
                record("proto",List.of("SummonHelpers","SummonConstructor","createMatriarch")
                        .stream().allMatch(method -> sites(type,Set.of(method),HATCH,"nativeAdd")>0));
                record("salvage_proto",sites(type,Set.of("harvestBiomassByDespawning"),HATCH,"salvage")==3);
            }
            case "ProtoIncomeMixin" -> record("income",sites(type,TICK,INCOME,"observe") == 2);
            case "ProtoScanMixin" -> {
                var scan = Set.of("scanForHosts");
                String link = BASE + "natural/NaturalLink";
                record("scan",sites(type,scan,link,"begin") == 1 && sites(type,scan,link+"$Scan","observe") == 1
                        && sites(type,scan,link+"$Scan","finish") > 0);
            }
            case "LivingEntityNetHurtMixin" -> {
                String hurts = BASE+"perception/NetHurtTracker";
                var hurt = Set.of("actuallyHurt","m_6475_");
                var write = Set.of("setHealth","m_21153_");
                var outer=Set.of("hurt","m_6469_");
                record("damage",sites(type,outer,hurts,"beginOuter")==1 && sites(type,outer,hurts,"endOuter")>0
                        && sites(type,hurt,hurts,"begin") > 0 && sites(type,hurt,hurts,"end") > 0
                        && sites(type,write,hurts,"beforeWrite") > 0 && sites(type,write,hurts,"afterWrite") > 0);
            }
            case "SporeVibrationMixin" -> record("vibration",sites(type,Set.of("onReceiveVibration","m_280271_"),
                    BASE+"perception/OwnDamageCapture","vibration") > 0);
            case "NativeMeleeGateMixin" -> gate("native_melee",target,info,
                    sites(type,Set.of("m_7327_","doHurtTarget"),BASE+"behavior/MatriarchTacticalGoal","meleeAllowed")==1
                            && (!target.endsWith(".Griefer") || sites(type,Set.of("explodeGriefer"),ORDNANCE,"canConvert")==1));
            case "NativeRangedGateMixin" -> {
                if (target.endsWith(".TumoroidNuke")) record("nuke_offset",
                        sites(type,Set.of("explodeNuke"),ORDNANCE,"explode")==1
                                && sites(type,Set.of("explodeNuke"),ORDNANCE,"canConvert")==1);
                else if (target.endsWith(".Sinker"))
                    record("sinker",sites(type,Set.of("blowUp"),HATCH,"mayDetonate")==2);
                else gate("native_ranged",target,info,
                        sites(type,SHOOT,BASE+"behavior/MatriarchTacticalGoal","rangedAllowed")==1);
            }
            case "HowitzerMixin" -> {
                boolean direct = type.interfaces.contains(FIRE+"$Weapon") && axes(type)
                        && sites(type,SHOOT,ORDNANCE,"add")==1 && sites(type,SHOOT,FIRE,"after") == 1 && sites(type,SHOOT,FIRE,"permitLaunch") == 1
                        && injected(type,SHOOT,"matriarchwill$height")
                        && List.of("nearby","box","armor","health","kind").stream().allMatch(suffix ->
                                injected(type,Set.of("compareEntity"),"matriarchwill$"+suffix));
                record("fire",direct);
                record("vector",direct && sites(type,SHOOT,FIRE,"capture") == 1
                        && sites(type,SHOOT,FIRE,"redirectPoint") == 1);
            }
            case "FleshBombMixin" -> record("guidance",type.interfaces.contains(FIRE+"$Guidance")
                    && sites(type,Set.of("setTarget"),FIRE,"currentPoint") > 0);
            case "HinderburgMixin" -> {
                boolean direct = type.interfaces.contains(FIRE+"$ArmedWeapon") && axes(type)
                        && injected(type,SHOOT,"matriarchwill$height") && sites(type,SHOOT,ORDNANCE,"add")==1 && sites(type,SHOOT,FIRE,"after") == 1;
                record("airship",direct);
                record("nuke",direct && sites(type,Set.of("SummonNuke"),ORDNANCE,"add")==1
                        && sites(type,Set.of("SummonNuke"),FIRE,"after") == 1);
            }
            case "InfectedHumanMixin" -> record("mutation",type.interfaces.contains(BASE+"evolution/MutationDraw$Host")
                    && sites(type,Set.of("baseTick","m_6075_"),BASE+"evolution/MutationDraw$Slot","candidates") == 1);
            case "MatriarchVentMixin" -> record("vent",type.interfaces.contains(BASE+"spore/SporeCoolingController$Vent")
                    && injected(type,Set.of("getHeatOpening"),"matriarchwill$opening"));
            case "EvolvingMigrationMixin" -> {
                if (target.endsWith(".Knight")) record("knight",sites(type,Set.of("HyperEvolve"),SPORE,"successor") > 0);
                if (target.endsWith("$WorkerSplitGoal")) record("split",sites(type,Set.of("spawnChild"),SPORE,"successor") > 0);
                if (target.endsWith("$WorkerMergeGoal")) record("merge",sites(type,Set.of("performMerge"),SPORE,"successor") > 0);
                if (target.endsWith(".ServerLevel")) record("evolve_add",sites(type,Set.of("addFreshEntity","m_7967_"),SPORE,"evolveAdded") > 0);
                if (target.endsWith(".Entity")) record("evolve_discard",sites(type,Set.of("discard","m_146870_"),SPORE,"evolveDiscard") > 0);
            }
            default -> record(name,false);
        }
    }

    private static boolean axes(ClassNode type) {
        return List.of("X","Y","Z").stream().allMatch(axis -> injected(type,SHOOT,"matriarchwill$"+axis))
                && sites(type,SHOOT,FIRE,"emptyPoint") >= 3;
    }

    /** The real invocation must survive weaving. Checking only for a merged handler is insufficient. */
    private static boolean injected(ClassNode type, Set<String> methods, String suffix) {
        for (var method : type.methods) if (methods.contains(method.name))
            for (var op : method.instructions)
                if (op instanceof MethodInsnNode call && type.name.equals(call.owner) && call.name.contains(suffix))
                    return true;
        return false;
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

    @Override public void onLoad(String mixinPackage) {
        if (!mixinPackage.startsWith("dev.matriarchwill.")) throw new IllegalArgumentException("Unexpected mixin package");
    }
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> mine, Set<String> others) {
        for (String target : mine) if (!target.startsWith("net.minecraft.world.")
                && !target.startsWith("net.minecraft.server.") && !target.startsWith("com.Harbinger.Spore."))
            throw new IllegalArgumentException("Unexpected mixin target");
    }
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String target, ClassNode type, String mixin, IMixinInfo info) {
        if (!target.replace('.','/').equals(type.name)) throw new IllegalArgumentException("Wrong mixin target");
    }
}
