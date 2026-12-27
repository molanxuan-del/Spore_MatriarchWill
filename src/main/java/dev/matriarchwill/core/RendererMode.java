package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;
import java.util.Locale;

/** Configured provider selection. Runtime availability is checked separately. */
public enum RendererMode {
    @SerializedName("auto") AUTO,
    @SerializedName("local_client") LOCAL_CLIENT,
    @SerializedName("external") EXTERNAL,
    @SerializedName("disabled") DISABLED;

    public String wire() { return name().toLowerCase(Locale.ROOT); }
}
