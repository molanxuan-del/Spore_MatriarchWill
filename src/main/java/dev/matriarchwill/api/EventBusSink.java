package dev.matriarchwill.api;

import com.google.gson.JsonObject;
import static dev.matriarchwill.core.Protocol.*;

/** Enqueue authorized evidence only. Debit, reservation and delivery receipts use the durable ledger. */
@FunctionalInterface
public interface EventBusSink {
    /** Return false on overflow so the caller can mark a gap at the receiving mind. */
    boolean offer(Event event);

    /** Source observation time is distinct from receiver and delivery times. */
    record Event(String eventId, String kind, String sourceRef, String nodeRef, long seenTick, JsonObject payload) {
        public Event {
            id(eventId);
            id(kind);
            id(sourceRef);
            if (nodeRef != null) id(nodeRef);
            require(seenTick >= 0);
            payload = payload.deepCopy();
        }

        @Override public JsonObject payload() { return payload.deepCopy(); }
    }
}
