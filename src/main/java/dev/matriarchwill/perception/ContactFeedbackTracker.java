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
    public enum State {
        NOT_ATTEMPTED, CONTACTED, RESISTED, BROKEN, PROTECTED, UNKNOWN;
        String wire() { return name().toLowerCase(Locale.ROOT); }
    }
    static final class Contact {
        final BlockPos pos;
        final long tick;
        final BooleanSupplier valid;
        final String owner, method;
        private ContactOutcome write;
        Contact(String owner, BlockPos pos, String method, long tick, BooleanSupplier valid) {
            this.owner = owner;
            this.pos = pos;
            this.method = method;
            this.tick = tick;
            this.valid = valid;
        }
        State outcome() { return write == null ? State.UNKNOWN : State.valueOf(write.name()); }
    }
    private final Map<Object,Contact> pending = new IdentityHashMap<>();
    private ImpactListener listener;
    public void onImpact(ImpactListener listener) { this.listener=Objects.requireNonNull(listener); }

    public ContactFeedbackTracker(PerceptionEngine engine) { this.engine = engine; }

    public static HardnessTier hardness(float strength) {
        require(Float.isFinite(strength));
        return strength < 0 ? HardnessTier.UNBREAKABLE : strength < 1 ? HardnessTier.FRAGILE
                : strength < 5 ? HardnessTier.MEDIUM : HardnessTier.HARD;
    }

    /** An impact alone cannot identify the later block writer. Never evaluate an inferred result. */
    public void projectile(Object projectile, String owner, String type, BlockPos pos, String face,
                           float strength, long tick, BooleanSupplier valid, Supplier<ContactOutcome> result) {
        projectile(projectile,owner,type,pos,face,strength,tick,valid);
    }

    public State projectile(Object projectile, String owner, String type, BlockPos pos, String face,
                            float strength, long tick, BooleanSupplier valid) {
        if (projectile == null || type == null || !Float.isFinite(strength)) return State.NOT_ATTEMPTED;
        return contact(projectile,owner,pos,face,hardness(strength),"projectile",type,tick,valid);
    }

    /** Use the physical event object, never an entity ref or position reused across attempts. */
    public State beginBreak(Object event, boolean attempted, String owner, BlockPos pos, String face,
                            HardnessTier tier, boolean explosion, long tick, BooleanSupplier valid) {
        if (!attempted) return State.NOT_ATTEMPTED;
        return contact(event,owner,pos,face,tier,explosion ? "explosion" : "break",null,tick,valid);
    }

    /** Call only from the matching native write/denial callback. An unrelated change at pos is no proof. */
    public boolean confirmWrite(Object event, BlockPos pos, long tick, ContactOutcome result) {
        Contact contact = pending.get(event);
        if (contact == null || result == null || contact.write != null || !contact.pos.equals(pos)
                || contact.tick != tick || !contact.valid.getAsBoolean()) return false;
        contact.write = result;
        return true;
    }

    /** Cancellation remains authoritative until END. Unknown writes never settle tactical success or failure. */
    public void tickEnd() {
        var contacts = new IdentityHashMap<>(pending);
        pending.clear();
        contacts.forEach((event,contact) -> {
            if (listener != null && contact.method.equals("projectile") && contact.write != null && contact.valid.getAsBoolean())
                listener.confirmed(event,contact.pos,contact.write,contact.tick);
        });
    }

    private Object writing;

    /** Bridge an existing synchronous reporter without inferring attribution from a matching coordinate. */
    public void withWriteEvidence(Object event, Runnable reporter) {
        Object prior = writing;
        writing = event;
        try { reporter.run(); }
        finally { writing = prior; }
    }

    public void attemptedBreak(String owner, BlockPos pos, String face, float strength, boolean explosion,
                               ContactOutcome result, long tick) {
        if (writing != null) attemptedBreak(owner,pos,face,hardness(strength),explosion,result,tick);
    }

    public void attemptedBreak(String owner, BlockPos pos, String face, HardnessTier hardness, boolean explosion,
                               ContactOutcome result, long tick) {
        if (result != ContactOutcome.PROTECTED) confirmedBreak(owner,pos,face,hardness,explosion,result,tick);
    }

    public void confirmedBreak(String owner, BlockPos pos, String face, HardnessTier hardness, boolean explosion,
                               ContactOutcome result, long tick) {
        Contact contact = pending.get(writing);
        if (contact != null && contact.owner.equals(owner) && contact.method.equals(explosion ? "explosion" : "break"))
            confirmWrite(writing,pos,tick,result);
    }

    private State contact(Object event, String owner, BlockPos pos, String face, HardnessTier tier, String method,
                          String projectile, long tick, BooleanSupplier valid) {
        if (event == null || pos == null || tier == null || !engine.authorized(owner, SensoryChannel.BLOCK_CONTACT)
                || !valid.getAsBoolean() || !impacted.add(event)) return State.NOT_ATTEMPTED;
        var contact = new Contact(owner,pos,method,tick,valid);
        JsonObject raw = new JsonObject();
        raw.add("pos", PerceptionEngine.position(pos.x(), pos.y(), pos.z()));
        raw.addProperty("face", face);
        raw.addProperty("action_method", method);
        if (projectile != null) raw.addProperty("projectile_type", projectile);
        raw.addProperty("outcome", State.CONTACTED.wire());
        raw.addProperty("coarse_hardness", tier.wire());
        try { sanitize(raw,engine.ally(owner).orElseThrow().type()); }
        catch (IllegalArgumentException invalid) { return State.NOT_ATTEMPTED; }
        pending.put(event,contact);
        engine.witnessedContact(owner, tick, raw, contact);
        return State.CONTACTED;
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
        State outcome = State.valueOf(string(raw, "outcome").toUpperCase(Locale.ROOT));
        require(outcome != State.NOT_ATTEMPTED);
        out.addProperty("outcome", outcome.wire());
        out.addProperty("coarse_hardness", HardnessTier.valueOf(string(raw, "coarse_hardness").toUpperCase(Locale.ROOT)).wire());
        return out;
    }
}
