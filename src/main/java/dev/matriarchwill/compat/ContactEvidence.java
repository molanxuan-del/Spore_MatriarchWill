package dev.matriarchwill.compat;

import java.util.Set;
import java.util.function.Predicate;

/** Server diagnostics only. A contact or a tag is never proof of origin or damage. */
final class ContactEvidence {
    private final Class<?> turret;
    private final Class<?> contraption;
    private final Class<?> ship;
    private final Class<?> shipMount;
    private long markedShieldEvents;
    private long contraptionMounts;
    private long shipMounts;
    private long convertedShipCenters;
    private long markedImpacts;
    private long contraptionContacts;
    private long turretContacts;
    private long shipContacts;

    ContactEvidence(Class<?> turret, Class<?> contraption, Class<?> ship) {
        this(turret, contraption, ship, null);
    }

    ContactEvidence(Class<?> turret, Class<?> contraption, Class<?> ship, Class<?> shipMount) {
        this.turret = turret;
        this.contraption = contraption;
        this.ship = ship;
        this.shipMount = shipMount;
    }

    static ContactEvidence detect(Predicate<String> loaded) {
        boolean vs = loaded.test("valkyrienskies");
        return new ContactEvidence(
                loaded.test("turretmod") && loaded.test("factions")
                        ? optional("com.turretmod.turretmod.TurretBlockEntity") : null,
                loaded.test("create")
                        ? optional("com.simibubi.create.content.contraptions.AbstractContraptionEntity") : null,
                vs ? optional("org.valkyrienskies.core.api.ships.Ship") : null,
                vs ? optional("org.valkyrienskies.mod.common.entity.ShipMountingEntity") : null);
    }

    private static Class<?> optional(String name) {
        try {
            return Class.forName(name, false, ContactEvidence.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError | RuntimeException unavailable) {
            return null;
        }
    }

    boolean checksTags() {
        return turret != null;
    }

    boolean listensForImpacts() {
        return checksTags() || contraption != null;
    }

    boolean listensForMounts() {
        return contraption != null || shipMount != null;
    }

    boolean checksShips() {
        return ship != null;
    }

    private boolean marked(Set<String> tags) {
        return checksTags() && tags != null && tags.contains("turret_projectile");
    }

    synchronized void shield(Set<String> tags) {
        if (marked(tags)) {
            markedShieldEvents++;
        }
    }

    synchronized void mount(Object target) {
        if (contraption != null && contraption.isInstance(target)) {
            contraptionMounts++;
        }
        if (shipMount != null && shipMount.isInstance(target)) {
            shipMounts++;
        }
    }

    synchronized void convertedShipCenter() {
        convertedShipCenters++;
    }

    synchronized void impact(Set<String> tags, Object hitEntity) {
        if (marked(tags)) {
            markedImpacts++;
        }
        if (contraption != null && contraption.isInstance(hitEntity)) {
            contraptionContacts++;
        }
    }

    synchronized void blockContact(Object blockEntity, Object managingShip) {
        if (turret != null && turret.isInstance(blockEntity)) {
            turretContacts++;
        }
        if (ship != null && ship.isInstance(managingShip)) {
            shipContacts++;
        }
    }

    // Counts of callbacks, possibly overlapping. No event history or world references.
    synchronized Counts counts() {
        return new Counts(markedImpacts, contraptionContacts, turretContacts, shipContacts);
    }

    // Keep these channels separate from projectile impacts and actual block contacts.
    synchronized CallbackCounts callbackCounts() {
        return new CallbackCounts(markedShieldEvents, contraptionMounts, shipMounts, convertedShipCenters);
    }

    record CallbackCounts(long markedShieldEvents, long contraptionMounts, long shipMounts,
                          long convertedShipCenters) {}

    record Counts(long markedImpacts, long contraptionContacts, long turretContacts, long shipContacts) {}
}
