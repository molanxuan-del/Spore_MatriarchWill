package dev.matriarchwill.behavior;

import com.google.gson.*;
import dev.matriarchwill.core.*;
import dev.matriarchwill.registry.*;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.core.SensoryChannel.*;
import static dev.matriarchwill.core.UnitCapability.*;
import static dev.matriarchwill.core.PricingTier.*;
import static dev.matriarchwill.tactics.MilitaryToolHandlers.strings;

public final class DefaultBehaviorBlocks {
    private DefaultBehaviorBlocks() {}

    /** The two health thresholds share a catalog row. Preserve the ratio form at compilation. */
    public static String canonical(String id) { return id.equals("self_hp_ratio_lt") ? "self_hp_lt" : id; }

    public static void register(BehaviorBlockRegistry r) {
        condition(r,"self_hp_lt",SELF_HP,"value:n ratio?:b");
        condition(r,"self_net_hp_loss_ge",NET_HP_LOSS,"window_ticks:i:1:200 ratio_or_hp:n");
        condition(r,"self_hit_count_ge",SELF_DAMAGE_EVENT,"window_ticks:i:1:200 count:i:1:128");
        condition(r,"self_state_is",SELF_STATE,"flag:on_ground|in_water|on_fire|ability_ready");
        condition(r,"self_dist_from_rally_gt",SELF_POS,"rally_ref:s blocks:n");
        condition(r,"visible_target_dist_in",VISIBLE_TARGET,"min?:n max?:n");
        condition(r,"target_unseen_ticks_ge",VISIBLE_TARGET,"ticks:i");
        condition(r,"target_in_focus_list",VISIBLE_TARGET,"");
        r.register(new Condition("target_outside_zone",Set.of(SELF_POS,VISIBLE_TARGET),schema("")));
        condition(r,"path_or_los_blocked",BLOCK_CONTACT,"max_distance?:n");
        condition(r,"last_contact_outcome_is",BLOCK_CONTACT,"outcome:broken|resisted|protected");
        condition(r,"last_contact_hardness_in",BLOCK_CONTACT,"tiers:a");
        condition(r,"mind_contact_burst_ge",MIND_SIGNAL,"window_ticks:i:1:200 count:i:1:256");
        condition(r,"squad_confirmed_loss_ratio_ge",SQUAD_LEDGER,"ratio:n:0:1");
        condition(r,"cooldown_elapsed",RULE_STATE,"ticks:i");
        condition(r,"always",null,"");

        action(r,"retreat_to_rally",TWEAK,"move","rally_ref:s speed_scale?:n:0.8:1",CAN_MOVE);
        action(r,"flee_from_target",RULE,"move","distance:n:4:40",CAN_MOVE);
        action(r,"kite_at_range",RULE,"move","min_dist:n:8:48 max_dist:n:12:64",CAN_MOVE,HAS_RANGED);
        action(r,"hold_position",TWEAK,"move","",CAN_MOVE);
        action(r,"toggle_native_attack",RULE,"attack","melee?:b ranged?:b",CAN_ATTACK);
        action(r,"prioritize_target",RULE,"target","mode:nearest|focus_list|ranged_visible indiscriminate?:b",CAN_TARGET);
        String pref = "target_preference?:blocking_only|visible_containers_or_beds|specific_blocks target_blocks?:blocks ";
        action(r,"breach_path",ADVANCED,"move attack",pref + "max_attempts?:i:1:5",CAN_BREAK_BLOCK,CAN_EXPLODE);
        action(r,"bombard_wall",ADVANCED,"attack",pref + "max_salvos?:i:1:3",HAS_EXPLOSIVE_RANGED);
        action(r,"escort_ally",RULE,"move","ally_ref:s max_dist:n:3:16",CAN_MOVE);
        action(r,"disperse_search",RULE,"move","radius:n:8:48",CAN_MOVE);
        action(r,"trigger_capture_image",ADVANCED,"image","cooldown_ticks:i:40:1200",HAS_EYE_VIEW);
        action(r,"emit_alert",TWEAK,"alert","tag:t cooldown_ticks:i:20:1200",HAS_UPLINK);
    }

    private static void condition(BehaviorBlockRegistry r, String id, SensoryChannel channel, String params) {
        r.register(new Condition(id, channel == null ? Set.of() : Set.of(channel), schema(params)));
    }
    private static void action(BehaviorBlockRegistry r, String id, PricingTier tier, String tags, String params,
                               UnitCapability... capabilities) {
        r.register(new Action(id, tier, Set.of(tags.split(" ")), Set.of(capabilities), schema(params)));
    }
    private record Action(String id, PricingTier pricingTier, Set<String> conflictTags,
                          Set<UnitCapability> requiredCapabilities, JsonObject schema) implements ActionBlock {
        @Override public JsonObject paramSchema() { return schema.deepCopy(); }
        @Override public boolean griefSensitive() { return id.equals("breach_path") || id.equals("bombard_wall"); }
        @Override public boolean supports(Set<UnitCapability> available) {
            return id.equals("breach_path") ? !Collections.disjoint(available, requiredCapabilities)
                    : ActionBlock.super.supports(available);
        }
        @Override public TacticalDirective compile(RuleEvalContext ctx, JsonObject p) {
            validate(schema, p);
            require(supports(ctx.capabilities()) && (!priority(p) || ctx.governance().structureGriefMode() == GriefMode.HARDCORE));
            return new TacticalDirective(ctx.unitRef(), id, p, Math.addExact(ctx.nowTick(), ctx.governance().ruleEvalIntervalTicks()));
        }
    }
    public static final String BLOCK_PATTERN="^#?[a-z0-9_.-]+:[a-z0-9_./-]+$";
    public static boolean specific(JsonObject p) {
        return p.has("target_preference") && "specific_blocks".equals(string(p,"target_preference"));
    }
    static void validateTarget(JsonObject p) {
        int size=0;
        if (p.has("target_blocks")) {
            require(p.get("target_blocks").isJsonArray());
            size=p.getAsJsonArray("target_blocks").size();
        }
        require(specific(p) ? size>=1 && size<=16 : size==0);
    }
    static boolean priority(JsonObject p) {
        return p.has("target_preference") && string(p,"target_preference").equals("visible_containers_or_beds");
    }
    private static double num(JsonObject e, String key) {
        return e.has(key) && e.get(key).isJsonPrimitive() && e.getAsJsonPrimitive(key).isNumber()
                ? e.get(key).getAsDouble() : Double.NaN;
    }
    private static boolean yes(JsonObject e, String key) { return e.has(key) && flag(e, key); }
    private static double window(JsonObject evidence, String key, JsonObject p) {
        if (!evidence.has(key)) return Double.NaN;
        double total = 0;
        for (var sample : evidence.getAsJsonArray(key)) {
            var row = sample.getAsJsonObject();
            if (integer(row, "age") < integer(p, "window_ticks"))
                total += key.equals("losses") ? num(row,"loss") : 1;
        }
        return total;
    }
    private record Condition(String id, Set<SensoryChannel> requiredChannels, JsonObject schema) implements ConditionBlock {
        @Override public JsonObject paramSchema() { return schema.deepCopy(); }
        @Override public boolean evaluate(RuleEvalContext c, JsonObject p) {
            if (!c.channels().containsAll(requiredChannels)) return false;
            validate(schema, p);
            JsonObject e = c.evidence();
            return switch (id) {
                case "always" -> true;
                case "self_hp_lt" -> num(e,"hp") < num(p,"value") * (yes(p,"ratio") ? num(e,"hp_max") : 1);
                case "self_net_hp_loss_ge" -> {
                    double limit = num(p,"ratio_or_hp");
                    yield window(e,"losses",p) >= (limit <= 1 ? limit * num(e,"hp_max") : limit);
                }
                case "self_hit_count_ge" -> window(e,"hits",p) >= num(p,"count");
                case "self_state_is" -> yes(e,string(p,"flag"));
                case "self_dist_from_rally_gt" -> e.has("rallies")
                        && num(object(e,"rallies"),string(p,"rally_ref")) > num(p,"blocks");
                case "visible_target_dist_in" -> {
                    double d = num(e,"target_distance");
                    yield yes(e,"visible") && Double.isFinite(d) && (!p.has("min") || d >= num(p,"min"))
                            && (!p.has("max") || d <= num(p,"max"));
                }
                case "target_unseen_ticks_ge" -> yes(e,"ever_seen") && !yes(e,"visible") && num(e,"unseen_ticks") >= num(p,"ticks");
                case "target_in_focus_list" -> yes(e,"visible") && yes(e,"in_focus_list");
                case "target_outside_zone" -> yes(e,"target_outside_zone");
                case "path_or_los_blocked" -> e.has("obstruction_source") && num(e,"block_distance")>0
                        && Arrays.stream(StructureGriefGuard.ObstructionSource.values())
                        .anyMatch(source -> source.name().equals(string(e,"obstruction_source")))
                        && (!p.has("max_distance") || num(e,"block_distance") <= num(p,"max_distance"));
                case "last_contact_outcome_is" -> p.get("outcome").equals(e.get("outcome"));
                case "last_contact_hardness_in" -> p.getAsJsonArray("tiers").contains(
                        e.has("coarse_hardness") ? e.get("coarse_hardness") : e.get("hardness"));
                case "mind_contact_burst_ge" -> mindCount(e,p) >= num(p,"count");
                case "squad_confirmed_loss_ratio_ge" -> num(e,"loss_ratio") >= num(p,"ratio");
                case "cooldown_elapsed" -> num(e,"elapsed_ticks") >= num(p,"ticks");
                default -> false;
            };
        }
    }

    public record AttackPolicy(boolean meleeAllowed,boolean rangedAllowed) {
        public static AttackPolicy from(TacticalDirective directive) {
            if (directive == null) return new AttackPolicy(true,true);
            require(directive.actionId().equals("toggle_native_attack"));
            var p = directive.params();
            return new AttackPolicy(!p.has("melee") || flag(p,"melee"),!p.has("ranged") || flag(p,"ranged"));
        }
    }
    public static String alertTag(TacticalDirective directive) {
        require(directive.actionId().equals("emit_alert"));
        return string(directive.params(),"tag");
    }
    // Only the owning node's authorized, deduplicated deliveries, never this unit's raw contacts.
    private static int mindCount(JsonObject e,JsonObject p) {
        if (!e.has("mind_contacts")) return 0;
        var seen = new HashSet<String>();
        for (var sample : e.getAsJsonArray("mind_contacts")) {
            var row = sample.getAsJsonObject();
            int age = integer(row,"age");
            if (age >= 0 && age < integer(p,"window_ticks")
                    && Set.of("block_contact","vibration").contains(string(row,"kind")))
                seen.add(string(row,"event_id"));
        }
        return seen.size();
    }

    private static JsonObject schema(String description) {
        JsonObject out = new JsonObject(), props = new JsonObject();
        JsonArray required = new JsonArray();
        for (String field : description.split(" ")) {
            if (field.isEmpty()) continue;
            String[] token = field.split(":");
            String key = token[0].replace("?","");
            if (!token[0].endsWith("?")) required.add(key);
            JsonObject item = new JsonObject();
            switch (token[1]) {
                case "i", "n" -> {
                    item.addProperty("type", token[1].equals("i") ? "integer" : "number");
                    item.addProperty("minimum", token.length >= 3 ? Double.parseDouble(token[2]) : 0);
                    if (token.length >= 4) item.addProperty("maximum", Double.parseDouble(token[3]));
                }
                case "b" -> item.addProperty("type","boolean");
                case "s", "t" -> {
                    item.addProperty("type","string");
                    item.addProperty("minLength",1);
                    item.addProperty("maxLength",token[1].equals("s") ? 32 : 64);
                    if (token[1].equals("s")) item.addProperty("pattern",ID_PATTERN.pattern());
                }
                case "blocks" -> {
                    item.addProperty("type","array");
                    item.addProperty("maxItems",16);
                    var selector=new JsonObject();
                    selector.addProperty("type","string");
                    selector.addProperty("maxLength",128);
                    selector.addProperty("pattern",BLOCK_PATTERN);
                    item.add("items",selector);
                }
                case "a" -> {
                    item.addProperty("type","array");
                    item.addProperty("minItems",1);
                    item.addProperty("maxItems",4);
                    var tiers = new JsonObject();
                    tiers.addProperty("type","string");
                    tiers.add("enum", strings(List.of("fragile","medium","hard","unbreakable")));
                    item.add("items",tiers);
                }
                default -> {
                    item.addProperty("type","string");
                    item.add("enum",strings(List.of(token[1].split("[|]"))));
                }
            }
            props.add(key,item);
        }
        out.addProperty("type","object");
        out.addProperty("additionalProperties",false);
        out.add("properties",props);
        out.add("required",required);
        if (props.has("target_blocks")) {
            out.add("if",parse("""
                    {"required":["target_preference"],"properties":{"target_preference":{"const":"specific_blocks"}}}
                    """));
            out.add("then",parse("""
                    {"required":["target_blocks"],"properties":{"target_blocks":{"minItems":1}}}
                    """));
            out.add("else",parse("""
                    {"properties":{"target_blocks":{"maxItems":0}}}
                    """));
        }
        return out;
    }

    static void validate(JsonObject schema, JsonObject p) {
        JsonObject props = object(schema,"properties");
        if (schema.has("required")) for (var field : schema.getAsJsonArray("required")) require(p.has(field.getAsString()));
        for (String k : p.keySet()) validateValue(object(props,k),p.get(k));
        if (props.has("target_blocks")) validateTarget(p);
        if (p.has("min") && p.has("max")) require(num(p,"min") <= num(p,"max"));
        if (p.has("min_dist") && p.has("max_dist")) require(num(p,"min_dist") < num(p,"max_dist"));
        if (p.has("value") && yes(p,"ratio")) require(num(p,"value") <= 1);
    }
    private static void validateValue(JsonObject spec, JsonElement value) {
        if (spec.has("enum")) require(spec.getAsJsonArray("enum").contains(value));
        String type = string(spec,"type");
        if (type.equals("array")) {
            require(value.isJsonArray());
            int size = value.getAsJsonArray().size();
            require(!spec.has("minItems") || size >= integer(spec,"minItems"));
            require(!spec.has("maxItems") || size <= integer(spec,"maxItems"));
            for (var item : value.getAsJsonArray()) validateValue(object(spec,"items"),item);
            return;
        }
        require(value.isJsonPrimitive());
        var v = value.getAsJsonPrimitive();
        switch (type) {
            case "boolean" -> require(v.isBoolean());
            case "string" -> {
                require(v.isString());
                String s = v.getAsString();
                require(!spec.has("minLength") || s.length() >= integer(spec,"minLength"));
                require(!spec.has("maxLength") || s.length() <= integer(spec,"maxLength"));
                require(!spec.has("pattern") || s.matches(string(spec,"pattern")));
            }
            case "integer","number" -> {
                require(v.isNumber());
                double n = v.getAsDouble();
                require(Double.isFinite(n) && (!type.equals("integer") || n == Math.rint(n) && n <= Integer.MAX_VALUE));
                require(!spec.has("minimum") || n >= num(spec,"minimum"));
                require(!spec.has("maximum") || n <= num(spec,"maximum"));
            }
            default -> throw invalid();
        }
    }
}
