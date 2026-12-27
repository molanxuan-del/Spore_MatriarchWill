package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;
import java.util.Locale;

/** Exactly the tiers accepted by get_units. */
public enum UnitTier {
    @SerializedName("normal") NORMAL,
    @SerializedName("evolved") EVOLVED,
    @SerializedName("hyper") HYPER,
    @SerializedName("special") SPECIAL,
    @SerializedName("calamity") CALAMITY,
    @SerializedName("organoid") ORGANOID,
    @SerializedName("unknown") UNKNOWN;

    public String wire() { return name().toLowerCase(Locale.ROOT); }
}
