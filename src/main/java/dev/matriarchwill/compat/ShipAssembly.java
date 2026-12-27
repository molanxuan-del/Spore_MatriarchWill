package dev.matriarchwill.compat;

import java.util.function.Consumer;
import net.minecraft.server.level.ServerLevel;

/** VS 2.4.11 supplies both the source ship and the copy center in its storage frame. */
final class ShipAssembly {
    private ShipAssembly() {}

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, ShipAssembly.class.getClassLoader());
    }

    static void register(ContactEvidence evidence) {
        try {
            var events = type("org.valkyrienskies.mod.common.assembly.VSAssemblyEvents");
            var before = type(events.getName() + "$BeforeCopy");
            var level = before.getMethod("getLevel");
            var source = before.getMethod("getShipAssembledFrom");
            var center = before.getMethod("getCenter");
            var ship = type("org.valkyrienskies.core.api.ships.Ship");
            var matrix = ship.getMethod("getShipToWorld");
            var vector = type("org.joml.Vector3d");
            var copy = vector.getConstructor(type("org.joml.Vector3dc"));
            var finite = vector.getMethod("isFinite");
            var transform = type("org.joml.Matrix4dc").getMethod("transformPosition", vector);
            var on = type("org.valkyrienskies.core.api.event.ListenableEvent")
                    .getMethod("on", Consumer.class);

            Consumer<Object> listener = event -> {
                try {
                    if (!before.isInstance(event) || !(level.invoke(event) instanceof ServerLevel server)
                            || !PassiveCompat.onServerThread()) {
                        return;
                    }
                    Object from = source.invoke(event);
                    if (!ship.isInstance(from)) {
                        return;
                    }
                    Object local = center.invoke(event);
                    if (local == null) {
                        return;
                    }
                    // JOML transforms in place. Only touch a private copy, never retain either point.
                    Object point = copy.newInstance(local);
                    if (Boolean.TRUE.equals(finite.invoke(point))) {
                        Object world = transform.invoke(matrix.invoke(from), point);
                        if (world == point && Boolean.TRUE.equals(finite.invoke(world))) {
                            evidence.convertedShipCenter();
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                    // No fallback to storage coordinates, world lookup or guessed result.
                }
            };
            Object instance = events.getField("INSTANCE").get(null);
            Object emitter = events.getMethod("getBeforeCopy").invoke(instance);
            on.invoke(emitter, listener);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // The optional assembly channel is independent of Forge contacts.
        }
    }
}
