package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;

/** The six tool groups. Letter codes are used in the shared manifest. */
public enum ToolGroup {
    @SerializedName("A") OVERVIEW("A"),
    @SerializedName("B") DOCS("B"),
    @SerializedName("C") INTEL_VISION("C"),
    @SerializedName("D") MIND("D"),
    @SerializedName("E") MILITARY("E"),
    @SerializedName("F") PRODUCTION("F");

    private final String code;

    ToolGroup(String code) { this.code = code; }

    public String code() { return code; }

    public static ToolGroup fromCode(String code) {
        for (var value : values()) if (value.code.equals(code)) return value;
        throw Protocol.invalid();
    }
}
