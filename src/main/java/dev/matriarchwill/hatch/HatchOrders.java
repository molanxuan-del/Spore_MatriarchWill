package dev.matriarchwill.hatch;

import java.util.*;
import java.util.function.BooleanSupplier;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.economy.QueenLedger;
import static dev.matriarchwill.config.GovernanceSnapshot.toFixed;
import static dev.matriarchwill.core.Protocol.*;

/** Carrier identities are incarnation aliases. Early rupture and maturity share one key. */
public final class HatchOrders {
    public record Delivery(String order, String carrier, String product, String species) {}
    private final Map<String,String> carriers = new HashMap<>();
    private final Map<String,Delivery> results = new HashMap<>();
    private final Set<String> products = new HashSet<>();
    /** Natural children are never registered as paid carriers. */
    public record NaturalChild(String cradle,String blob,String worker,String status,long tick) {}
    private final Map<String,NaturalChild> natural=new LinkedHashMap<>();
    public void naturalBlob(String cradle,String blob,boolean added,long tick) {
        natural.putIfAbsent(blob,new NaturalChild(cradle,blob,null,added?"pending":"cancelled",tick));
    }
    public void naturalResult(String blob,String worker,String species,boolean added,long tick) {
        String state=!added?"cancelled":!"spore:worker".equals(species)?"species_mismatch":worker==null?"pending_review":"delivered";
        naturalStatus(blob,worker,state,tick);
    }
    void naturalReview(String blob,long tick) { naturalStatus(blob,null,"pending_review",tick); }
    public void naturalLost(String blob,boolean killed,long tick) { naturalStatus(blob,null,killed?"killed":"offline",tick); }
    private void naturalStatus(String blob,String worker,String status,long tick) {
        var old=natural.get(blob);
        if (old!=null && ("pending".equals(old.status) || "offline".equals(old.status)))
            natural.put(blob,new NaturalChild(old.cradle,blob,worker,status,tick));
    }
    public Optional<NaturalChild> natural(String blob) { return Optional.ofNullable(natural.get(blob)); }
    public record Failure(String order,String carrier,String reason) {}
    private final Map<String,Failure> failures=new LinkedHashMap<>();
    private final Set<String> offline=new HashSet<>(),review=new HashSet<>();
    public record ProductReview(String order,String carrier,String uuid,String product,String species,String reason) {}
    private final Map<String,ProductReview> evidence=new HashMap<>();
    private final Map<String,String> identities=new HashMap<>();
    public record ShellReceipt(int planned,int written,int wombs,long chargedB,long chargedE,String status) {}
    static final class ShellBatch {
        final GovernanceSnapshot g;
        int written,wombs;
        boolean stopped;
        String status="no_womb";
        ShellBatch(GovernanceSnapshot g) { this.g=g; }
        long costB() { return toFixed((wombs==0?g.shellBaseB():0L)+(long)g.wombUnitB()); }
        long costE() { return toFixed((wombs==0?g.shellBaseE():0L)+(long)g.wombUnitE()); }
        boolean affordable(QueenLedger ledger,java.util.function.Predicate<Float> fits) {
            return costB()<=ledger.availableB() && costE()<=ledger.availableE()
                    && (costE()==0 || fits.test(dev.matriarchwill.fire.QueenHeat.ordinary(g,costE())));
        }
        boolean place(int planned,BooleanSupplier allowed,List<BooleanSupplier> writes,BooleanSupplier insert) {
            if (stopped || planned==0) return false;
            if (wombs==0) {
                if (!allowed.getAsBoolean()) { stopped=true; status="protected"; return false; }
                for (var write:writes) {
                    if (!write.getAsBoolean()) { stopped=true; status="partial_shell"; return false; }
                    written++;
                }
            }
            if (!insert.getAsBoolean()) { stopped=true; status="addition_failed"; return false; }
            wombs++;
            status="built";
            return true;
        }
        ShellReceipt receipt(int planned) {
            return new ShellReceipt(planned,written,wombs,wombs==0?0:toFixed(g.shellBaseB()+(long)wombs*g.wombUnitB()),
                    wombs==0?0:toFixed(g.shellBaseE()+(long)wombs*g.wombUnitE()),status);
        }
    }
    private final Deque<ShellReceipt> shells=new ArrayDeque<>();
    void shell(ShellReceipt row) {
        while (shells.size()>=32) shells.removeFirst();
        shells.addLast(row);
    }
    public List<ShellReceipt> shellReceipts() { return List.copyOf(shells); }
    public record TemplateReceipt(String order,String template,int version,String product,boolean applied,
                                  String status,long contentB,long contentE) {}
    private final Deque<TemplateReceipt> custom=new ArrayDeque<>();
    void template(TemplateReceipt receipt) {
        while (custom.size()>=16) custom.removeFirst();
        custom.addLast(receipt);
    }
    public List<TemplateReceipt> templates() { return List.copyOf(custom); }
    public record State(Map<String,String> carriers, Map<String,Delivery> delivered,
                        Map<String,Failure> failures, Set<String> offline,Map<String,NaturalChild> natural,
                        Set<String> review,List<ShellReceipt> shells,List<TemplateReceipt> templates,
                        Map<String,ProductReview> evidence,Map<String,String> identities) {
        public State(Map<String,String> carriers,Map<String,Delivery> delivered,Map<String,Failure> failures,
                     Set<String> offline,Map<String,NaturalChild> natural,Set<String> review,
                     List<ShellReceipt> shells,List<TemplateReceipt> templates) {
            this(carriers,delivered,failures,offline,natural,review,shells,templates,Map.of(),Map.of());
        }
        public State(Map<String,String> carriers,Map<String,Delivery> delivered) { this(carriers,delivered,Map.of(),Set.of(),Map.of(),Set.of(),List.of(),List.of()); }
        public State {
            carriers=Map.copyOf(carriers);
            delivered=Map.copyOf(delivered);
            failures=failures==null?Map.of():Map.copyOf(failures);
            review=review==null?Set.of():Set.copyOf(review);
            evidence=evidence==null?Map.of():Map.copyOf(evidence);
            identities=identities==null?Map.of():Map.copyOf(identities);
            shells=shells==null?List.of():List.copyOf(shells);
            templates=templates==null?List.of():List.copyOf(templates);
            natural=natural==null?Map.of():Map.copyOf(natural);
            offline=offline==null?Set.of():Set.copyOf(offline);
        }
    }
    State save() { return new State(carriers,results,failures,offline,natural,review,shellReceipts(),templates(),evidence,identities); }
    void clear() { carriers.clear(); results.clear(); products.clear(); failures.clear(); offline.clear(); natural.clear(); review.clear(); evidence.clear(); identities.clear(); shells.clear(); custom.clear(); }
    void restore(State state) {
        require(carriers.isEmpty() && results.isEmpty());
        state.carriers.forEach((ref,order) -> register(order,ref));
        state.delivered.forEach((ref,d) -> require(product(ref,d.product,d.species).orElseThrow().equals(d)));
        failures.putAll(state.failures);
        offline.addAll(state.offline);
        natural.putAll(state.natural);
        review.addAll(state.review);
        evidence.putAll(state.evidence);
        identities.putAll(state.identities);
        evidence.forEach((carrier,row)->require(review.contains(carrier) && carrier.equals(row.carrier)
                && pending(carrier).filter(row.order::equals).isPresent()));
        shells.addAll(state.shells);
        state.templates.forEach(this::template);
        require(Collections.disjoint(results.keySet(),failures.keySet()));
    }
    boolean known(String ref) { return carriers.containsKey(ref); }
    public Optional<String> pending(String ref) {
        return failures.containsKey(ref) || results.containsKey(ref)?Optional.empty():Optional.ofNullable(carriers.get(ref));
    }
    public Optional<Failure> failure(String carrier) { return Optional.ofNullable(failures.get(carrier)); }
    void failedLine(String order,int line,String reason) {
        failures.putIfAbsent(order+"/"+line,new Failure(order,null,reason));
    }
    void fail(String carrier,String reason) {
        if (underReview(carrier)) return;
        pending(carrier).ifPresent(order->{
            failures.put(carrier,new Failure(order,carrier,reason));
            offline.remove(carrier);
        });
    }
    void offline(String carrier) { if (!underReview(carrier) && pending(carrier).isPresent()) offline.add(carrier); }
    void review(String ref,String uuid,String product,String species,String reason) {
        pending(ref).ifPresent(order -> {
            offline.remove(ref);
            review.add(ref);
            var prior=evidence.get(ref);
            if (prior==null || product!=null && (prior.product==null || prior.product.equals(product))
                    && Objects.equals(prior.uuid,uuid) && "binding_pending".equals(reason))
                evidence.put(ref,new ProductReview(order,ref,uuid,product,species,reason));
            if (uuid!=null) identities.putIfAbsent(uuid,ref);
        });
    }
    public Optional<ProductReview> evidence(String ref) { return Optional.ofNullable(evidence.get(ref)); }
    boolean available(String carrier,String uuid,String product) {
        return alias(product) && !products.contains(product) && (uuid==null || carrier.equals(identities.getOrDefault(uuid,carrier)))
                && evidence.values().stream().noneMatch(row -> !carrier.equals(row.carrier) && product.equals(row.product));
    }
    public boolean underReview(String ref) { return review.contains(ref); }
    boolean orderUnderReview(String order) {
        return review.stream().anyMatch(ref -> order.equals(carriers.get(ref)));
    }
    public List<ProductReview> reviews() {
        return evidence.values().stream().sorted(Comparator.comparing(ProductReview::carrier)).toList();
    }
    /** Either key can be the only surviving link while a joined product is unloaded. */
    public Set<String> reviewedIdentities() {
        var roots=new HashSet<String>();
        for (var proof:evidence.values()) {
            if (proof.uuid!=null) roots.add(proof.uuid);
            if (proof.product!=null) roots.add(proof.product);
        }
        return roots;
    }
    public int reviewCount() { return review.size(); }
    public int deliveredCount() { return results.size(); }
    public int failedCount() { return failures.size(); }
    public int offlineCount() { return offline.size(); }
    public int pendingCount() { return (int)carriers.keySet().stream().filter(ref->pending(ref).isPresent()).count(); }
    public boolean productUsed(String product) { return products.contains(product); }
    public boolean register(String order, String carrier) {
        return carriers.putIfAbsent(id(carrier),id(order)) == null;
    }
    public Optional<Delivery> product(String carrier, String product, String species) {
        if (underReview(carrier)) return Optional.empty();
        return confirm(carrier,null,product,species);
    }
    Optional<Delivery> confirm(String carrier,String uuid,String product,String species) {
        String order = pending(carrier).orElse(null);
        if (order == null || species == null || !available(carrier,uuid,product)) return Optional.empty();
        if (uuid!=null) identities.put(uuid,carrier);
        products.add(product);
        review.remove(carrier);
        evidence.remove(carrier);
        Delivery d = new Delivery(order,carrier,product,species);
        offline.remove(carrier);
        results.put(carrier,d);
        return Optional.of(d);
    }
    public Optional<Delivery> delivery(String carrier) { return Optional.ofNullable(results.get(carrier)); }
    public static boolean cradleReady(int biomass, int cost) { return biomass > cost && cost >= 0; }
    /** Mirrors native inclusive maturity and strictly greater-than-half early rupture. Never seeds biomass. */
    public static boolean wombReady(int biomass, int threshold, boolean early) {
        return threshold > 0 && (early ? biomass > threshold/2 : biomass >= threshold);
    }
}
