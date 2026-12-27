package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;

/** Exact registry identifiers. Only RECONSTRUCTOR may be built inside a protective shell. */
public enum OrganKind {
    @SerializedName("spore:mound") MOUND("spore:mound"),
    @SerializedName("spore:vigil") VIGIL("spore:vigil"),
    @SerializedName("spore:usurper") USURPER("spore:usurper"),
    @SerializedName("spore:umarmed") UMARMED("spore:umarmed"),
    @SerializedName("spore:braurei") BRAUREI("spore:braurei"),
    @SerializedName("spore:delusioner") DELUSIONER("spore:delusioner"),
    @SerializedName("spore:verva") VERVA("spore:verva"),
    @SerializedName("spore:reconstructor") RECONSTRUCTOR("spore:reconstructor"),
    @SerializedName("spore:cradle") CRADLE("spore:cradle"),
    @SerializedName("spore:proto") PROTO("spore:proto"),
    @SerializedName("spore:hivetumor") HIVETUMOR("spore:hivetumor");

    private final String id;

    OrganKind(String id) { this.id = id; }

    public String id() { return id; }

    public static OrganKind fromId(String id) {
        for (var value : values()) if (value.id.equals(id)) return value;
        throw Protocol.invalid();
    }
}
