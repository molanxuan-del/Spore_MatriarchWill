package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;
import java.util.Locale;

/** Behavior pricing keys. Amounts come from the current governance snapshot. */
public enum PricingTier {
    @SerializedName("tweak") TWEAK,
    @SerializedName("rule") RULE,
    @SerializedName("advanced") ADVANCED;

    public String wire() { return name().toLowerCase(Locale.ROOT); }
}
