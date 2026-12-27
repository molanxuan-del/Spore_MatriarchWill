package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;
import java.util.Locale;

/** Mind rules, scoped to the current reign. */
public enum RuleKind {
    @SerializedName("alert") ALERT,
    @SerializedName("low_balance_alert") LOW_BALANCE_ALERT,
    @SerializedName("auto_capture") AUTO_CAPTURE,
    @SerializedName("local_contingency") LOCAL_CONTINGENCY;

    public String wire() { return name().toLowerCase(Locale.ROOT); }
}
