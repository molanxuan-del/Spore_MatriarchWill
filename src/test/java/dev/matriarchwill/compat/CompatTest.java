package dev.matriarchwill.compat;

import java.util.Set;

public final class CompatTest {
    public static void main(String[] args) {
        for (boolean loaded : new boolean[]{false,true}) {
            var evidence = ContactEvidence.detect(id -> loaded);
            assert !evidence.listensForImpacts() && !evidence.listensForMounts() && !evidence.checksShips();
            evidence.impact(Set.of("turret_projectile"), new Object());
            evidence.mount(null);
            evidence.blockContact(null, null);
            assert evidence.counts().equals(new ContactEvidence.Counts(0,0,0,0));
        }
        System.out.println("PASS optional adapters absent or classes unavailable");
    }
}
