package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;
import java.util.Locale;

/** Intent of an expedition order. */
public enum ExpeditionMode {
    @SerializedName("scout") SCOUT,
    @SerializedName("assault") ASSAULT,
    @SerializedName("expand") EXPAND;

    public String wire() { return name().toLowerCase(Locale.ROOT); }
}
