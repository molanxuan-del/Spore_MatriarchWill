package dev.matriarchwill.spore;

import dev.matriarchwill.core.UnitCapability;
import dev.matriarchwill.core.UnitTier;
import dev.matriarchwill.registry.SpeciesClassification;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static dev.matriarchwill.core.UnitCapability.*;
import static dev.matriarchwill.core.UnitTier.*;

/** Registry IDs from 2.2.1b. Species capabilities never imply a live link or a seat. */
public final class SporeCapabilityCatalog {
    private SporeCapabilityCatalog() {}

    private static final Set<String> BREAK = Set.of("brute", "busser", "ogre", "inf_contruct", "gargoyle", "grober");
    private static final Set<String> EXPLODE = Set.of("griefer", "sinker");
    private static final Set<String> ARTILLERY = Set.of("howitzer", "hindenburg");
    // Native RangedAttackMob implementations in Spore 2.2.1b, independent of point-fire support.
    private static final Set<String> RANGED = Set.of("inf_player","inf_witch","inf_pillager","gazenbreacher","kraken",
            "hindenburg","hohlfresser","howitzer","leviathan","sieger","verfall","brute","busser","mephitic",
            "nuclea","protector","spitter","biobloob","worker","hollen","hvindicator","ogre","ptero",
            "inf_contruct","reaper","vanguard");
    private static final Map<String, SpeciesClassification> TYPES = new LinkedHashMap<>();
    static {
        add(NORMAL, "inf_human inf_husk inf_player inf_villager inf_diseased_villager inf_wanderer inf_witch inf_pillager inf_hazmat bairn inf_drowned");
        add(EVOLVED, "knight griefer braiomil leaper charger slasher spitter thorn mephitic jagd scavenger bloater nuclea scamper protector inebriater "
                + "inf_vindicator inf_evoker howler gorgon stalker brute busser volatile chemist conductor gargoyle naiad saugling plagued lacerator biobloob");
        add(SPECIAL, "worker vanguard reaper specter gastgaber inf_contruct");
        add(HYPER, "wendigo inquisitor hollen grober berserker hevoker brot ogre hvindicator ptero uber");
        add(CALAMITY, "sieger howitzer stahl hindenburg verfall gazenbreacher kraken leviathan hohlfresser");
        add(ORGANOID, "sinker mound vigil usurper umarmed braurei delusioner verva reconstructor cradle proto hivetumor matriarch");
        // Sinker has an explosive effect but no soldier tier in the command matrix.
        add(UNKNOWN, "corpse_piece scent tendril wave nuke tumoroid_nuke arena_tendril tentacle illusion fungoid_blob");
        excluded(true, "sieger_tail howit_arm licker verfall_head stahl_arm hohlfresser_seg leviathan_seg hevoker_arm claw");
        excluded(false, "vomit_ball tar_ball pro_pearl echo drowned_flesh_bomb usurper_vomit_ball acid_ball chain_projectile acid "
                + "assassin_bullet gore_bullet bile_bullet toxin_bullet thrown_spear thrown_boomerang thrown_knife thrown_tumor "
                + "fallen_acid_sack bile spit stinger harpoon thrown_tool thrown_syringe thrown_sickle thrown_block flesh_bomb ptero_vomit_ball");
    }

    private static void add(UnitTier tier, String ids) {
        for (String name : ids.split(" ")) {
            boolean unit = tier != UNKNOWN && tier != ORGANOID;
            var caps = EnumSet.noneOf(UnitCapability.class);
            if (unit) caps.addAll(EnumSet.of(CAN_MOVE, CAN_TARGET, CAN_ATTACK));
            if (unit && tier != NORMAL || name.equals("vigil") || name.equals("matriarch"))
                caps.addAll(EnumSet.of(HAS_EYE_VIEW, HAS_UPLINK));
            if (name.equals("proto")) caps.add(HAS_UPLINK);
            if (tier == HYPER || tier == CALAMITY || name.equals("vigil") || name.equals("proto")) caps.add(CAN_SEE_THROUGH);
            if (BREAK.contains(name)) caps.add(CAN_BREAK_BLOCK);
            if (EXPLODE.contains(name)) caps.add(CAN_EXPLODE);
            if (RANGED.contains(name)) caps.add(HAS_RANGED);
            if (ARTILLERY.contains(name)) caps.add(HAS_EXPLOSIVE_RANGED);
            if (name.equals("charger") || name.equals("berserker")) caps.add(HAS_VIBRATION);
            String id = "spore:" + name;
            TYPES.put(id, new SpeciesClassification(id, tier, caps, false, false, tier == ORGANOID, unit));
        }
    }

    private static void excluded(boolean part, String ids) {
        for (String name : ids.split(" ")) {
            String id = "spore:" + name;
            TYPES.put(id, new SpeciesClassification(id, UNKNOWN, Set.of(), part, !part, false, false));
        }
    }

    public static java.util.Optional<SpeciesClassification> describe(String species) {
        return java.util.Optional.ofNullable(TYPES.get(species));
    }
    public static Set<String> ids() { return Set.copyOf(TYPES.keySet()); }

    public static SpeciesClassification classify(String id) {
        var known = TYPES.get(id);
        return known != null ? known : new SpeciesClassification(id == null || id.isBlank() ? "unknown" : id,
                UNKNOWN, Set.of(), false, false, false, false);
    }
}
