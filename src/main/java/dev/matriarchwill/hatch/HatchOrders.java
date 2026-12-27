package dev.matriarchwill.hatch;

import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** Carrier identities are incarnation aliases. Early rupture and maturity share one key. */
public final class HatchOrders {
    public record Delivery(String order, String carrier, String product, String species) {}
    private final Map<String,String> carriers = new HashMap<>();
    private final Map<String,Delivery> results = new HashMap<>();
    private final Set<String> products = new HashSet<>();
    public record State(Map<String,String> carriers, Map<String,Delivery> delivered) {
        public State { carriers=Map.copyOf(carriers); delivered=Map.copyOf(delivered); }
    }
    State save() { return new State(carriers,results); }
    void restore(State state) {
        require(carriers.isEmpty() && results.isEmpty());
        state.carriers.forEach((ref,order) -> register(order,ref));
        state.delivered.forEach((ref,d) -> require(product(ref,d.product,d.species).orElseThrow().equals(d)));
    }
    public boolean register(String order, String carrier) {
        return carriers.putIfAbsent(id(carrier),id(order)) == null;
    }
    public Optional<Delivery> product(String carrier, String product, String species) {
        String order = carriers.get(carrier);
        if (order == null || results.containsKey(carrier) || species == null || !products.add(id(product))) return Optional.empty();
        Delivery d = new Delivery(order,carrier,product,species);
        results.put(carrier,d);
        return Optional.of(d);
    }
    public Optional<Delivery> delivery(String carrier) { return Optional.ofNullable(results.get(carrier)); }
    public static boolean cradleReady(int biomass, int cost) { return biomass > cost && cost >= 0; }
    public static boolean wombReady(int biomass, int threshold, boolean early) {
        return threshold > 0 && (early ? biomass > threshold/2 : biomass >= threshold);
    }
}
