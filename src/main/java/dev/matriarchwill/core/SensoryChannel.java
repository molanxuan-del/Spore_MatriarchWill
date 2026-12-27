package dev.matriarchwill.core;

import com.google.gson.annotations.SerializedName;
import java.util.Locale;

/** Evidence a condition may read, subject to current uplink authorization. */
public enum SensoryChannel {
    @SerializedName("self_hp") SELF_HP,
    @SerializedName("net_hp_loss") NET_HP_LOSS,
    @SerializedName("self_damage_event") SELF_DAMAGE_EVENT,
    @SerializedName("self_state") SELF_STATE,
    @SerializedName("self_pos") SELF_POS,
    @SerializedName("visible_target") VISIBLE_TARGET,
    @SerializedName("block_contact") BLOCK_CONTACT,
    @SerializedName("mind_signal") MIND_SIGNAL,
    @SerializedName("squad_ledger") SQUAD_LEDGER,
    @SerializedName("rule_state") RULE_STATE,
    @SerializedName("vibration") VIBRATION,
    @SerializedName("eye_view") EYE_VIEW,
    @SerializedName("see_through") SEE_THROUGH,
    @SerializedName("mental_domain") MENTAL_DOMAIN;

    public String wire() { return name().toLowerCase(Locale.ROOT); }
}
