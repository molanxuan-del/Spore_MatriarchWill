package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;
import java.util.Locale;

/** Military orders. Receipt-only delivery is a separate option. */
public enum OrderType {
    @SerializedName("march") MARCH,
    @SerializedName("attack_move") ATTACK_MOVE,
    @SerializedName("attack_area") ATTACK_AREA,
    @SerializedName("focus_targets") FOCUS_TARGETS,
    @SerializedName("guard") GUARD,
    @SerializedName("retreat") RETREAT,
    @SerializedName("expedition") EXPEDITION;

    public String wire() { return name().toLowerCase(Locale.ROOT); }
}
