package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;
import java.util.Locale;

/** Server policy below the universal gamerule and territory checks. */
public enum GriefMode {
    @SerializedName("standard") STANDARD,
    @SerializedName("hardcore") HARDCORE,
    @SerializedName("safe_base") SAFE_BASE;

    public String wire() { return name().toLowerCase(Locale.ROOT); }
}
