package dev.matriarchwill.api;

/** Main-thread, per-recipient effects. No global broadcasts, true identities or private evidence. */
public interface FeedbackService {
    enum Cue { FIRST_RECEIPT, RELAY_LOST, TAKEOVER_STARTED }

    /** Call only after the corresponding business transaction commits. */
    void cue(Cue cue, String nodeRef, long nowTick);
    /** At most one echo per business key, independent of native item drops. */
    void issueEcho(String businessKey, String sourceRef, long nowTick);
    void tickEnd(long nowTick);
}
