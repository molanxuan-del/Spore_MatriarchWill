package dev.matriarchwill.registry;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.matriarchwill.core.Protocol.PublicError;
import dev.matriarchwill.core.ToolGroup;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static dev.matriarchwill.core.Protocol.*;

/** Manifest metadata. Default prices are reference points, not a debit or a maximum. */
public record ToolSpec(String op, ToolGroup group, String layer, String description,
                       JsonObject parameters, boolean mutatesState, boolean requiresQueen,
                       boolean requiresRenderer, double defaultCostE, double defaultCostB,
                       String pricingMode, List<String> mergedLegacyOps, Set<PublicError> publicErrors) {
    public static final String JAVA_BRIDGE = "java_bridge";
    public static final String NODE_LOCAL = "node_local";
    public static final String NODE_LOCAL_DOCS = "node_local_docs";

    public ToolSpec {
        id(op);
        require(group != null && (group == ToolGroup.DOCS
                ? NODE_LOCAL_DOCS.equals(layer) || NODE_LOCAL.equals(layer) : JAVA_BRIDGE.equals(layer)));
        require(description != null && !description.isBlank() && pricingMode != null && !pricingMode.isBlank());
        require(Double.isFinite(defaultCostE) && defaultCostE >= 0 && Double.isFinite(defaultCostB) && defaultCostB >= 0);
        require(group != ToolGroup.DOCS || (defaultCostE == 0 && defaultCostB == 0));
        require("object".equals(string(parameters, "type")) && !flag(parameters, "additionalProperties"));
        object(parameters, "properties");
        parameters = parameters.deepCopy();
        mergedLegacyOps = List.copyOf(mergedLegacyOps);
        publicErrors = Set.copyOf(publicErrors);
        require(publicErrors.contains(PublicError.INVALID_REQUEST));
    }

    @Override public JsonObject parameters() { return parameters.deepCopy(); }

    public static ToolSpec fromJson(JsonObject input) {
        only(input, "op", "group", "layer", "description", "parameters", "mutates_state",
                "requires_queen", "requires_renderer", "default_cost_e", "default_cost_b",
                "pricing_mode", "merged_legacy_ops", "public_errors");
        return new ToolSpec(id(input, "op"), ToolGroup.fromCode(string(input, "group")),
                string(input, "layer"), string(input, "description"), object(input, "parameters"),
                flag(input, "mutates_state"), flag(input, "requires_queen"), flag(input, "requires_renderer"),
                cost(input, "default_cost_e"), cost(input, "default_cost_b"), string(input, "pricing_mode"),
                strings(input, "merged_legacy_ops"), errors(input));
    }

    private static double cost(JsonObject input, String key) {
        var item = scalar(input, key);
        require(item.isNumber());
        return item.getAsDouble();
    }

    static Set<PublicError> errors(JsonObject input) {
        var errors = new HashSet<PublicError>();
        for (String code : strings(input, "public_errors")) require(errors.add(PublicError.fromCode(code)));
        return Set.copyOf(errors);
    }

    private static List<String> strings(JsonObject input, String key) {
        require(input.has(key) && input.get(key).isJsonArray());
        var values = new ArrayList<String>();
        for (JsonElement value : input.getAsJsonArray(key)) {
            require(value.isJsonPrimitive() && value.getAsJsonPrimitive().isString());
            values.add(value.getAsString());
        }
        return List.copyOf(values);
    }
}
