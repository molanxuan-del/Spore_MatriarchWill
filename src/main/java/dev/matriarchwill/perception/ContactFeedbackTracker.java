package dev.matriarchwill.perception;

import com.google.gson.JsonObject;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.core.*;
import dev.matriarchwill.registry.SpeciesClassification;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.core.UnitCapability.*;

/** Inputs are actual contact callbacks. No terrain pre-scan or construction provenance. */
public final class ContactFeedbackTracker {
    private final PerceptionEngine engine;
    private final Set<Object> impacted = Collections.newSetFromMap(new WeakHashMap<>());

    @FunctionalInterface public interface ImpactListener {
        void confirmed(Object projectile, BlockPos pos, ContactOutcome result, long tick);
    }
    private record Impact(Object projectile,BlockPos pos,ContactOutcome outcome,long tick,BooleanSupplier valid) {}
    private final List<Impact> pending=new ArrayList<>();
    private ImpactListener listener;
    public void onImpact(ImpactListener listener) { this.listener=Objects.requireNonNull(listener); }

    public ContactFeedbackTracker(PerceptionEngine engine) { this.engine = engine; }

    public static HardnessTier hardness(float strength) {
        require(Float.isFinite(strength));
        return strength < 0 ? HardnessTier.UNBREAKABLE : strength < 1 ? HardnessTier.FRAGILE
                : strength < 5 ? HardnessTier.MEDIUM : HardnessTier.HARD;
    }

    public void projectile(Object projectile, String owner, String type, BlockPos pos, String face,
                           float strength, long tick, BooleanSupplier valid, Supplier<ContactOutcome> result) {
        if (projectile == null || !engine.authorized(owner, SensoryChannel.BLOCK_CONTACT)
                || !valid.getAsBoolean() || !impacted.add(projectile)) return;
        // Freeze outcome at impact. Only cancellation may still invalidate this proof at END.
        ContactOutcome outcome=result.get();
        contact(owner, pos, face, hardness(strength), "projectile", type, outcome, tick, valid);
        if (listener!=null && outcome!=null) pending.add(new Impact(projectile,pos,outcome,tick,valid));
    }

    /** External projectile listeners run only after all Forge cancellation callbacks have finished. */
    public void tickEnd() {
        var impacts=List.copyOf(pending);
        pending.clear();
        for (var impact:impacts) if (impact.valid.getAsBoolean())
            listener.confirmed(impact.projectile,impact.pos,impact.outcome,impact.tick);
    }

    public void attemptedBreak(String owner, BlockPos pos, String face, float strength, boolean explosion,
                               ContactOutcome result, long tick) {
        attemptedBreak(owner,pos,face,hardness(strength),explosion,result,tick);
    }

    public void attemptedBreak(String owner, BlockPos pos, String face, HardnessTier hardness, boolean explosion,
                               ContactOutcome result, long tick) {
        // The legacy path also reports guard preflight rejections, which prove no contact.
        if (result != ContactOutcome.PROTECTED) confirmedBreak(owner, pos, face, hardness, explosion, result, tick);
    }

    public void confirmedBreak(String owner, BlockPos pos, String face, HardnessTier hardness, boolean explosion,
                               ContactOutcome result, long tick) {
        contact(owner, pos, face, hardness, explosion ? "explosion" : "break", null, result, tick, () -> true);
    }

    private void contact(String owner, BlockPos pos, String face, HardnessTier tier, String method,
                         String projectile, ContactOutcome result, long tick, BooleanSupplier valid) {
        if (result == null || !engine.authorized(owner, SensoryChannel.BLOCK_CONTACT)) return;
        JsonObject raw = new JsonObject();
        raw.add("pos", PerceptionEngine.position(pos.x(), pos.y(), pos.z()));
        raw.addProperty("face", face);
        raw.addProperty("action_method", method);
        if (projectile != null) raw.addProperty("projectile_type", projectile);
        raw.addProperty("outcome", result.wire());
        raw.addProperty("coarse_hardness", tier.wire());
        engine.witnessedContact(owner, tick, raw, valid);
    }

    static JsonObject sanitize(JsonObject raw, SpeciesClassification type) {
        JsonObject out = new JsonObject(), pos = object(raw, "pos");
        JsonObject block = new JsonObject();
        for (String axis : List.of("x", "y", "z")) {
            double coordinate = scalar(pos, axis).getAsDouble();
            require(coordinate == (int) coordinate);
            block.addProperty(axis, (int) coordinate);
        }
        out.add("pos", block);
        String face = string(raw, "face"), method = string(raw, "action_method");
        require(Set.of("north", "south", "east", "west", "up", "down").contains(face));
        var caps = type.capabilities();
        switch (method) {
            case "projectile" -> {
                require(caps.contains(HAS_RANGED) || caps.contains(HAS_EXPLOSIVE_RANGED));
                String projectile = string(raw, "projectile_type");
                require(projectile.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") && projectile.length() <= 128);
                out.addProperty("projectile_type", projectile);
            }
            case "break" -> require(caps.contains(CAN_BREAK_BLOCK));
            case "explosion" -> require(caps.contains(CAN_EXPLODE));
            default -> throw invalid();
        }
        out.addProperty("attacker_species", type.species());
        out.addProperty("capability_tier", type.tier().wire());
        out.addProperty("action_method", method);
        out.addProperty("face", face);
        out.addProperty("outcome", ContactOutcome.valueOf(string(raw, "outcome").toUpperCase(Locale.ROOT)).wire());
        out.addProperty("coarse_hardness", HardnessTier.valueOf(string(raw, "coarse_hardness").toUpperCase(Locale.ROOT)).wire());
        return out;
    }
}
