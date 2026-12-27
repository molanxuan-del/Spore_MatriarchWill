package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;
import java.util.Locale;

/** Coarse evidence after actual contact. */
public enum HardnessTier {
    @SerializedName("fragile") FRAGILE,
    @SerializedName("medium") MEDIUM,
    @SerializedName("hard") HARD,
    @SerializedName("unbreakable") UNBREAKABLE;

    public String wire() { return name().toLowerCase(Locale.ROOT); }
}
