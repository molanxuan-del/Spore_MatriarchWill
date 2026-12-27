package dev.matriarchwill.forge;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import dev.matriarchwill.core.UnitCapability;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;
import org.spongepowered.asm.service.ServiceNotAvailableError;

/**
 * One plugin for all optional injections. Inspect untransformed Spore bytecode without
 * loading a target class. A matched mixin alone does not prove that an injection fired.
 */
public final class HookCheck implements IMixinConfigPlugin {
    private static final java.util.logging.Logger LOG=java.util.logging.Logger.getLogger(HookCheck.class.getName());
    private static final Set<String> VERIFIED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Set<String> REQUIRED=Set.of("damage","vibration","carrier","womb","product","cradle","proto",
            "income","scan","fire","vector","guidance","airship","nuke","mutation","vent","knight","split","merge",
            "evolve_add","evolve_discard","natural_child","salvage_proto","salvage_womb","native_melee","native_ranged",
            "nuke_offset","sinker","salvage_cradle","circle_write","explosion_write");
    private static final java.util.Map<String,Set<String>> GATES=new java.util.concurrent.ConcurrentHashMap<>();
    private static final Set<String> TARGETS=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final String ENTITY="com.Harbinger.Spore.Sentities.";
    private static final String BASE = "dev/matriarchwill/";
    private static final String FIRE = BASE + "fire/FireSupport";

    private static void record(String hook, boolean ready) {
        if (ready) VERIFIED.add(hook);
        else if (VERIFIED.remove(hook)) LOG.warning("MatriarchWill disabled hook "+hook);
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
        TARGETS.add("net.minecraft.world.level.Explosion");
        TARGETS.add("com.Harbinger.Spore.ExtremelySusThings.Utilities");
        for (String name:List.of("BasicInfected.InfectedHuman","Calamities.Howitzer","Calamities.Hinderburg",
                "Projectile.FleshBomb","Utility.TumoroidNuke","Matriarch.Matriarch","Matriarch.Others.Cradle",
                "Matriarch.Others.Sinker","Matriarch.CradleGrabTentacle","Organoids.Proto","Organoids.Womb","Organoids.Verwa","Fungoid.FungoidBlob",
                "EvolvedInfected.Knight","Fungoid.Worker$WorkerSplitGoal","Fungoid.Worker$WorkerMergeGoal","SporeVibrationUser"))
            TARGETS.add(ENTITY+name);
        for (int pass=0;pass<2;pass++) for (String target:List.copyOf(TARGETS)) {
            try { Class.forName(target,false,loader); }
            catch (ClassNotFoundException | LinkageError missing) { /* The affected capability remains unavailable. */ }
        }
        if (!VERIFIED.containsAll(REQUIRED)) LOG.warning("MatriarchWill "+diagnostic());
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

    /** The same pre-sale filter is used by list_blocks and rule compilation. */
    public static void filterCapabilities(String species,Set<UnitCapability> result) {
        if (!verified("vibration")) result.remove(UnitCapability.HAS_VIBRATION);
        if (!ready("native_melee","explosion_write")) result.remove(UnitCapability.CAN_EXPLODE);
        if (!ready("native_melee","native_ranged")) result.remove(UnitCapability.CAN_ATTACK);
        if (!verified("native_ranged") || ("spore:howitzer".equals(species)
                ? !ready("fire","guidance","vector","circle_write") : !ready("airship","explosion_write")))
            result.remove(UnitCapability.HAS_EXPLOSIVE_RANGED);
    }

    @Override
    public void postApply(String target, ClassNode type, String mixin, IMixinInfo info) {
        String name=mixin.substring(mixin.lastIndexOf('.')+1);
        var check=new Coverage(type,info.getClassNode(0));
        switch (name) {
            case "MatriarchMixin" -> record("carrier",
                    check.exact("summonVerva","beforeVerva","verva")
                    && check.exact("summonOrganoid","beforeOrganoid","remember","organ")
                    && check.exact("summonCradle","beforeCradle","cradle")
                    && check.exact("summonWomb","beforeWomb","womb")
                    && check.exact("spawnAndLearnStuff(Lnet/minecraft/world/entity/LivingEntity;)V","reinforcement")
                    && check.exact("spawnAndLearnStuff(Lnet/minecraft/world/entity/player/Player;)V","reinforcement")
                    && check.exact("generateProtectiveWomb","beforeShell","membrane","membrane")
                    && check.exact("summonWombs","startBuild","endBuild","endBuild","endBuild","endBuild"));
            case "VerwaMixin" -> {
                if (target.endsWith(".FungoidBlob")) record("natural_child",check.exact("summonEntity","worker"));
                else record("product",check.exact("SummonStoredEntity","product"));
            }
            case "WombMixin" -> {
                record("womb",check.exact("summon","directedPool","product"));
                record("salvage_womb",check.exact("AssimilateNearbyInfected","salvage"));
            }
            case "CradleMixin" -> record("cradle",check.exact("summonBlob","blob")
                    && check.exact("m_8119_|tick","beforeGain","afterGain"));
            case "CradleTentacleMixin" -> record("salvage_cradle",check.exact("moveTowardsLocation","salvage"));
            case "ProtoMixin" -> {
                record("proto",check.exact("SummonHelpers","helpers") && check.exact("SummonConstructor","constructor")
                        && check.exact("createMatriarch","queen"));
                record("salvage_proto",check.exact("harvestBiomassByDespawning","salvage","salvage","salvage"));
            }
            case "ProtoIncomeMixin" -> record("income",check.exact("m_8119_|tick","before","after"));
            case "ProtoScanMixin" -> record("scan",check.exact("scanForHosts","begin","observe","finish"));
            case "LivingEntityNetHurtMixin" -> record("damage",
                    check.exits("m_6469_|hurt","outerStart","outerEnd",7)
                    && check.exits("m_6475_|actuallyHurt","hurtStart","hurtEnd",2)
                    && check.exits("m_21153_|setHealth","writeStart","writeEnd",1));
            case "SporeVibrationMixin" -> record("vibration",check.exact("m_280271_|onReceiveVibration","arrived"));
            case "NativeMeleeGateMixin" -> gate("native_melee",target,info,check.exact("m_7327_","gateMelee")
                    && (!target.endsWith(".Griefer") || check.exact("explodeGriefer","beforeRelease","verifyConversion")));
            case "NativeRangedGateMixin" -> {
                if (target.endsWith(".TumoroidNuke")) record("nuke_offset",check.exact("explodeNuke","explosion","verifyConversion"));
                else if (target.endsWith(".Sinker")) record("sinker",check.exact("blowUp","checkMine","checkConversion"));
                else gate("native_ranged",target,info,check.exact("m_6504_","gateRanged"));
            }
            case "HowitzerMixin" -> {
                boolean direct=type.interfaces.contains(FIRE+"$Weapon")
                        && check.exact("compareEntity","box","nearby","health","armor","kind","armor")
                        && check.exact("m_6504_","X","Z","Y","height","capture","vector","joined");
                record("fire",direct);
                record("vector",direct);
            }
            case "FleshBombMixin" -> record("guidance",type.interfaces.contains(FIRE+"$Guidance")
                    && check.exact("setTarget","emptyTarget")
                    && check.exact("m_5790_","hitEntity","track","hitEntity","hitEntity")
                    && check.exact("m_8060_","hitBlock","track","hitBlock"));
            case "CircleWriteMixin" -> record("circle_write",check.exact("explodeCircle","destroy"));
            case "ExplosionWriteMixin" -> record("explosion_write",check.exact("m_46075_|finalizeExplosion","exploded"));
            case "HinderburgMixin" -> {
                boolean direct=type.interfaces.contains(FIRE+"$ArmedWeapon")
                        && check.exact("m_6504_","X","Y","height","Z","tumor");
                record("airship",direct);
                record("nuke",direct && check.exact("SummonNuke","nuke"));
            }
            case "InfectedHumanMixin" -> record("mutation",type.interfaces.contains(BASE+"evolution/MutationDraw$Host")
                    && check.exact("m_6075_|baseTick","mwG2HumanCandidates"));
            case "MatriarchVentMixin" -> record("vent",type.interfaces.contains(BASE+"spore/SporeCoolingController$Vent")
                    && check.exact("getHeatOpening","opening"));
            case "EvolvingMigrationMixin" -> {
                if (target.endsWith(".Knight")) record("knight",check.exact("HyperEvolve","knight"));
                if (target.endsWith("$WorkerSplitGoal")) record("split",check.exact("spawnChild","split"));
                if (target.endsWith("$WorkerMergeGoal")) record("merge",check.exact("performMerge","merge"));
                if (target.endsWith(".ServerLevel")) record("evolve_add",check.exits("m_7967_|addFreshEntity",null,"evolveAdded",1));
                if (target.endsWith(".Entity")) record("evolve_discard",check.exact("m_146870_|discard","evolveDiscard"));
            }
            default -> record(name,false);
        }
    }

    /** The injector annotation fixes the full target descriptor. Verify the actual ordered calls,
     * the linked handler descriptors and their original call bodies, even on multiply targeted classes. */
    private record Coverage(ClassNode type,ClassNode mixin) {
        private static Object value(AnnotationNode annotation,String key) {
            if (annotation==null || annotation.values==null) return null;
            int index=annotation.values.indexOf(key);
            return index<0 ? null : annotation.values.get(index+1);
        }
        private static AnnotationNode injector(MethodNode method) {
            if (method.visibleAnnotations!=null) for (var a:method.visibleAnnotations)
                if (a.desc.startsWith("Lorg/spongepowered/asm/mixin/injection/") && value(a,"method")!=null) return a;
            return null;
        }
        private static String key(String handler) {
            return handler.replaceFirst("^(?:mw|matriarchwill)\\$","").replaceFirst("[01]$","");
        }
        private List<String> calls(MethodNode method,String self) {
            var result=new java.util.ArrayList<String>();
            for (var op:method.instructions) if (op instanceof MethodInsnNode c)
                result.add((c.owner.equals(self) ? type.name : c.owner)+"."+c.name+c.desc);
            return result;
        }
        private static AbstractInsnNode next(AbstractInsnNode op) {
            do { op=op.getNext(); } while (op!=null && op.getOpcode()<0);
            return op;
        }
        boolean exits(String target,String start,String end,int count) {
            var expected=new java.util.ArrayList<String>();
            if (start!=null) expected.add(start);
            expected.addAll(java.util.Collections.nCopies(count,end));
            return exact(target,expected.toArray(String[]::new));
        }
        boolean exact(String target,String... expected) {
            var declarations=new java.util.LinkedHashMap<MethodNode,List<?>>();
            var redirects=new java.util.HashSet<String>();
            var targets=List.of(target.split("\\|"));
            for (var original:mixin.methods) {
                var annotation=injector(original);
                if (!(value(annotation,"method") instanceof List<?> selectors)) continue;
                if (selectors.stream().noneMatch(s -> targets.contains(s) ||
                        targets.contains(s.toString().split("\\(",2)[0]))) continue;
                declarations.put(original,selectors);
                if (annotation.desc.endsWith("/Redirect;") && value(annotation,"at") instanceof AnnotationNode at
                        && value(at,"target") instanceof String redirected) redirects.add(redirected);
            }
            MethodNode method=null;
            for (var m:type.methods) if ((targets.contains(m.name) || targets.contains(m.name+m.desc))
                    && declarations.values().stream().anyMatch(selectors -> selectors.contains(m.name+m.desc))) {
                if (method!=null) return false;
                method=m;
            }
            if (method==null) return false;
            int count=0,exits=0,conversions=0;
            MethodInsnNode lastCall=null;
            String end=switch (expected[expected.length-1]) {
                case "outerEnd","hurtEnd","writeEnd","evolveAdded","endBuild","finish" -> expected[expected.length-1];
                default -> null;
            };
            for (var op:method.instructions) {
                if (end!=null && op.getOpcode()>=Opcodes.IRETURN && op.getOpcode()<=Opcodes.RETURN) {
                    // The cancellable build HEAD has one extra early exit, before the shell transaction.
                    if (++exits==1 && end.equals("endBuild") && lastCall!=null && lastCall.name.equals("isCancelled")) continue;
                    if (lastCall==null || next(lastCall)!=op || !lastCall.name.endsWith("$"+end)) return false;
                }
                if (!(op instanceof MethodInsnNode call)) continue;
                if (redirects.contains("L"+call.owner+";"+call.name+call.desc)) return false;
                if (call.owner.equals("com/Harbinger/Spore/ExtremelySusThings/Utilities") && call.name.equals("convertBlocks")) {
                    if (lastCall==null || !lastCall.name.equals("isCancelled")) return false;
                    conversions++;
                }
                for (var entry:declarations.entrySet()) {
                    var source=entry.getKey();
                    if (!type.name.equals(call.owner) || !call.name.endsWith("$"+source.name)) continue;
                    String key=key(source.name);
                    if (count>=expected.length || !expected[count].equals(key) || !call.desc.equals(source.desc)
                            || !entry.getValue().contains(method.name+method.desc)) return false;
                    var handler=type.methods.stream().filter(h -> h.name.equals(call.name) && h.desc.equals(call.desc))
                            .findFirst().orElse(null);
                    if (handler==null || !calls(handler,type.name).equals(calls(source,mixin.name))) return false;
                    // Spore 2.2.1b has two different loop positions and two different armour thresholds.
                    if (key.equals("membrane") && (next(call)==null || next(call).getOpcode()!=Opcodes.POP
                            || !(next(next(call)) instanceof IincInsnNode loop) || loop.var!=(count==1?5:4))) return false;
                    if (key.equals("armor") && (!(next(call) instanceof IntInsnNode limit) || limit.operand!=(count==3?20:10))) return false;
                    if (key.equals("salvage") && method.name.equals("moveTowardsLocation")
                            && (lastCall==null || !lastCall.name.equals("addBiomass") || !lastCall.desc.equals("(I)V")
                            || !lastCall.owner.endsWith("/Matriarch/Others/Cradle"))) return false;
                    count++;
                }
                lastCall=call;
            }
            int requiredConversions=switch (method.name) {
                case "m_5790_" -> 2;
                case "m_8060_","explodeGriefer","explodeNuke","blowUp" -> 1;
                default -> 0;
            };
            return count==expected.length && conversions==requiredConversions;
        }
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
