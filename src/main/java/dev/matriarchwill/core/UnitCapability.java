package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;
import java.util.Locale;

/** Native capabilities only. A directive cannot grant a missing capability. */
public enum UnitCapability {
    @SerializedName("can_move") CAN_MOVE,
    @SerializedName("can_attack") CAN_ATTACK,
    @SerializedName("can_target") CAN_TARGET,
    @SerializedName("can_break_block") CAN_BREAK_BLOCK,
    @SerializedName("can_explode") CAN_EXPLODE,
    @SerializedName("has_ranged") HAS_RANGED,
    @SerializedName("has_explosive_ranged") HAS_EXPLOSIVE_RANGED,
    @SerializedName("has_vibration") HAS_VIBRATION,
    @SerializedName("has_eye_view") HAS_EYE_VIEW,
    @SerializedName("can_see_through") CAN_SEE_THROUGH,
    @SerializedName("has_uplink") HAS_UPLINK;

    public String wire() { return name().toLowerCase(Locale.ROOT); }
}
