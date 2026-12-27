package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;

/** Exactly two or three supplied axes. Missing axes are never synthesized. */
public enum AimKind {
    @SerializedName("XZ") XZ,
    @SerializedName("XY") XY,
    @SerializedName("YZ") YZ,
    @SerializedName("XYZ") XYZ;

    public String wire() { return name(); }
}
