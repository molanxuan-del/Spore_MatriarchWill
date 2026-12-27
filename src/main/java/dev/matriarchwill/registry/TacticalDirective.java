package dev.matriarchwill.registry;

import com.google.gson.JsonObject;
import static dev.matriarchwill.core.Protocol.*;

/** Transient instruction slot. Drop at expiry, on disconnect or after losing authorization. */
public record TacticalDirective(String unitRef, String actionId, JsonObject params, long expiresTick) {
    public TacticalDirective {
        id(unitRef);
        id(actionId);
        require(expiresTick >= 0);
        params = params.deepCopy();
    }

    @Override public JsonObject params() { return params.deepCopy(); }
}
