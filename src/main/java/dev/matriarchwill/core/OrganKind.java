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
    @SerializedName("spore:sinker") SINKER("spore:sinker"),
    @SerializedName("spore:hivetumor") HIVETUMOR("spore:hivetumor");

    private final String id;

    OrganKind(String id) { this.id = id; }

    public String id() { return id; }

    /** Neither physical carriers nor the controlling queen can be scrapped as facilities. */
    public static boolean recyclable(String species) {
        for (var kind : values()) if (kind.id.equals(species)) return kind != VERVA && kind != RECONSTRUCTOR;
        return false;
    }

    public static OrganKind fromId(String id) {
        for (var value : values()) if (value.id.equals(id) || value == CRADLE && "cradle".equals(id)
                || value == SINKER && "sinker".equals(id)) return value;
        throw Protocol.invalid();
    }
}
