package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;
import java.util.Locale;

/** Private document provenance. Stored hypotheses are not fresh observations. */
public enum EvidenceGrade {
    @SerializedName("observed") OBSERVED,
    @SerializedName("reported") REPORTED,
    @SerializedName("hypothesis") HYPOTHESIS,
    @SerializedName("counterexample") COUNTEREXAMPLE,
    @SerializedName("sop") SOP;

    public String wire() { return name().toLowerCase(Locale.ROOT); }
}
