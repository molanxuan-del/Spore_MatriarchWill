package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;
import java.util.Locale;

/** Player feedback delivery mode. */
public enum EchoMode {
    @SerializedName("item") ITEM,
    @SerializedName("record_only") RECORD_ONLY;

    public String wire() { return name().toLowerCase(Locale.ROOT); }
}
