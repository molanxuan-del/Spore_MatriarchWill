package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;
import java.util.Locale;

/** Observed outcomes of a physical contact, never inferred from an image. */
public enum ContactOutcome {
    @SerializedName("broken") BROKEN,
    @SerializedName("resisted") RESISTED,
    @SerializedName("protected") PROTECTED;

    public String wire() { return name().toLowerCase(Locale.ROOT); }
}
