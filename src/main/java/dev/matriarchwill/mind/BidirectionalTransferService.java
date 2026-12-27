package dev.matriarchwill.mind;

import com.google.gson.*;
import com.google.gson.annotations.SerializedName;
import dev.matriarchwill.economy.QueenLedger;
import dev.matriarchwill.registry.ToolContext;
import java.util.*;
import java.math.*;
import static dev.matriarchwill.core.Protocol.*;

/** Debit at admission. Only a main-thread START may turn a locked shipment into a credit or write-off. */
public final class BidirectionalTransferService {
    private static final int HISTORY=16;
    private static final long NATIVE_CAP=((long)Integer.MAX_VALUE+1)*FIXED_SCALE-1;
    private record Receipt(JsonObject args, JsonObject result) {}
    private final Map<QueenLedger.Key,Receipt> replay = new HashMap<>();
    private final MindNetworkManager network;
    private final QueenLedger ledger;
    private final Map<String,Shipment> pending=new LinkedHashMap<>();
    private final Deque<Settlement> closed=new ArrayDeque<>();
    private final Set<String> uncertain=new HashSet<>();
    private final Map<String,Settlement> refunds=new LinkedHashMap<>();
    public record DebitReview(QueenLedger.Key request,Shipment leg,long before,long expectedAfter) {}
    public record ReviewReceipt(QueenLedger.Key request,JsonObject args,JsonObject result) {}
    private final List<DebitReview> debits=new ArrayList<>();
    private final List<ReviewReceipt> reviews=new ArrayList<>();
    private long serial, inboundVault;

    public record Shipment(@SerializedName("transfer_id") String transferId, String from, String to,
            @SerializedName("amount_b") long amount, @SerializedName("distance_loss_b") long distanceLoss,
            @SerializedName("net_deliver_b") long net, @SerializedName("route_mode") String mode,
            @SerializedName("distance_blocks") double distance, @SerializedName("path_blocks") double length,
            @SerializedName("relay_node_refs") List<String> relays, @SerializedName("start_tick") long start,
            @SerializedName("arrive_tick") long arrive, @SerializedName("loss_ratio") BigDecimal lossRatio,
            @SerializedName("abort_ratio") BigDecimal abortRatio) {
        public Shipment {
            id(transferId); id(from); id(to);
            relays=List.copyOf(relays);
            require(!from.equals(to) && amount>0 && distanceLoss>=0 && net>=0 && amount-distanceLoss==net);
            require(start>=0 && arrive>start && Double.isFinite(distance) && distance>=0
                    && Double.isFinite(length) && length>=0 && mode.equals(relays.isEmpty()?"direct":"relay"));
            require(new HashSet<>(relays).size()==relays.size() && !relays.contains(from) && !relays.contains(to)
                    && !relays.contains("vault") && relays.stream().allMatch(dev.matriarchwill.core.Protocol::alias));
            require(distanceLoss==SupplyNetwork.portion(amount,lossRatio,RoundingMode.FLOOR)
                    && abortRatio.signum()>=0 && abortRatio.compareTo(BigDecimal.ONE)<=0);
        }
        boolean throughVault() { return from.equals("vault") || to.equals("vault"); }
        JsonObject row(String status,long tick,long credited,long refund,boolean full) {
            boolean transit=status.equals("in_transit") || status.equals("pending_review"), aborted=status.equals("aborted");
            long remaining=transit ? net : 0, lost=aborted ? net-refund : 0;
            require(amount-distanceLoss-remaining-lost-refund==credited);
            var row=new JsonObject();
            row.addProperty("transfer_id",transferId);
            row.addProperty("status",status);
            row.addProperty("tick",encodeTick(tick));
            row.addProperty("start_tick",encodeTick(start));
            row.addProperty("arrive_tick",encodeTick(arrive));
            row.addProperty("from",from);
            row.addProperty("to",to);
            row.addProperty("route_mode",mode);
            row.addProperty("distance_blocks",distance);
            row.addProperty("path_blocks",length);
            row.addProperty("loss_ratio",lossRatio);
            row.addProperty("relay_hops",relays.size());
            var via=new JsonArray();
            relays.stream().limit(full ? relays.size() : 8).forEach(via::add);
            row.add("relay_node_refs",via);
            row.addProperty("amount_b",encodeFixed(amount));
            row.addProperty("origin_debited_b",encodeFixed(amount));
            row.addProperty("distance_loss_b",encodeFixed(distanceLoss));
            row.addProperty("net_deliver_b",encodeFixed(net));
            row.addProperty("in_transit_b",encodeFixed(remaining));
            row.addProperty("destination_credited_b",encodeFixed(credited));
            row.addProperty("abort_loss_b",encodeFixed(lost));
            row.addProperty("refund_b",encodeFixed(refund));
            row.addProperty("origin_refunded_b",encodeFixed(refund));
            if (!status.equals("pending_review")) row.addProperty("total_conserved",true);
            if (throughVault()) {
                boolean sending=from.equals("vault");
                row.addProperty("direction",sending?"to_mind":"to_vault");
                row.addProperty("node_ref",sending ? to : from);
                row.addProperty("vault_delta_b",Long.toString(sending ? refund-amount : credited));
                row.addProperty("mind_delta_b",Long.toString(sending ? credited : refund-amount));
            } else row.addProperty("direction","mind_to_mind");
            return row;
        }
    }
    public record Settlement(Shipment shipment,boolean aborted,long tick,long refund,long outstanding) {
        public Settlement(Shipment s,boolean aborted,long tick,long refund) { this(s,aborted,tick,refund,0); }
        public Settlement {
            require(outstanding>=0 && outstanding<=refund && tick>=shipment.start && refund>=0 && refund<=shipment.net
                    && (aborted || tick>=shipment.arrive && refund==0));
        }
        JsonObject row() {
            var row=shipment.row(aborted?"aborted":"arrived",tick,aborted?0:shipment.net,refund,false);
            row.addProperty("pending_refund_b",encodeFixed(outstanding));
            row.addProperty("origin_refunded_b",encodeFixed(refund-outstanding));
            if (outstanding>0) {
                row.addProperty("status","pending_refund");
                if (shipment.throughVault()) row.addProperty(shipment.from.equals("vault")?"vault_delta_b":"mind_delta_b",
                        Long.toString(refund-outstanding-shipment.amount));
            }
            return row;
        }
    }
    public record State(long serial,List<Shipment> pending,List<Settlement> recent,Set<String> uncertain,
                        @SerializedName("pending_refunds") List<Settlement> pendingRefunds,
                        List<DebitReview> debitReviews,List<ReviewReceipt> reviewReceipts) {
        public State(long serial,List<Shipment> pending,List<Settlement> recent,Set<String> uncertain) {
            this(serial,pending,recent,uncertain,List.of(),List.of(),List.of());
        }
        public State {
            pendingRefunds=pendingRefunds==null?List.of():List.copyOf(pendingRefunds);
            debitReviews=debitReviews==null?List.of():List.copyOf(debitReviews);
            reviewReceipts=reviewReceipts==null?List.of():List.copyOf(reviewReceipts);
            pending=List.copyOf(pending);
            recent=List.copyOf(recent);
            uncertain=Set.copyOf(uncertain);
            require(serial>=0 && recent.size()<=HISTORY);
        }
    }
    BidirectionalTransferService(MindNetworkManager network, QueenLedger ledger) {
        this.network = network;
        this.ledger = ledger;
    }
    long inboundVault() { return inboundVault; }
    public State save() {
        trimReplay();
        return new State(serial,List.copyOf(pending.values()),List.copyOf(closed),uncertain,List.copyOf(refunds.values()),debits,reviews);
    }
    // The core ledger owns permanent paid fingerprints. Keep local payloads only while a leg is live or in recent history.
    private void trimReplay() {
        if (replay.isEmpty()) return;
        var recent=new HashSet<String>();
        closed.forEach(r -> recent.add(r.shipment.transferId));
        replay.values().removeIf(receipt -> {
            if (receipt.result.has("pending_review")) return false;
            for (var item:receipt.result.getAsJsonArray("results")) {
                var row=item.getAsJsonObject();
                if (!row.has("transfer_id")) continue;
                String ref=id(row,"transfer_id");
                if (pending.containsKey(ref) || refunds.containsKey(ref) || recent.contains(ref)) return false;
            }
            return true;
        });
    }
    void restore(State state) {
        require(pending.isEmpty() && closed.isEmpty());
        serial=state.serial;
        Set<String> seen=new HashSet<>();
        for (var r:state.recent) {
            require(seen.add(r.shipment.transferId));
            closed.addLast(r);
        }
        for (var s:state.pending) {
            require(seen.add(s.transferId) && known(s.from) && known(s.to) && s.relays.stream().allMatch(this::known));
            add(s);
        }
        for (var r:state.pendingRefunds) {
            require(r.aborted && r.outstanding>0 && known(r.shipment.from) && seen.add(r.shipment.transferId));
            require(r.refund==r.shipment.net-SupplyNetwork.portion(r.shipment.net,r.shipment.abortRatio,RoundingMode.CEILING));
            refunds.put(r.shipment.transferId,r);
        }
        for (var r:state.debitReviews) {
            require(seen.add(r.leg.transferId) && known(r.leg.from) && r.before-r.expectedAfter==r.leg.amount);
            debits.add(r);
        }
        for (var r:state.reviewReceipts) {
            reviews.add(r);
            replay.put(r.request,new Receipt(r.args.deepCopy(),r.result.deepCopy()));
        }
        for (String ref:state.uncertain) require(pending.containsKey(ref) || refunds.containsKey(ref));
        uncertain.addAll(state.uncertain);
        for (String ref:seen) require(ref.startsWith("t") && Long.parseLong(ref.substring(1),36)<=serial);
    }
    private boolean known(String ref) { return ref.equals("vault") || network.node(ref)!=null; }
    private void add(Shipment s) {
        require(pending.putIfAbsent(s.transferId,s)==null);
        if(s.to.equals("vault")) inboundVault=Math.addExact(inboundVault,s.net);
    }
    void clear() {
        refunds.clear();
        debits.clear();
        reviews.clear();
        pending.clear();
        uncertain.clear();
        closed.clear();
        inboundVault=0;
        replay.clear();
    }
    boolean replay(ToolContext ctx, JsonObject args) {
        Receipt prior = replay.get(QueenLedger.Key.of(ctx));
        if (prior == null) return false;
        require(prior.args.equals(args));
        return true;
    }
    private static void budget(boolean ok) { if (!ok) throw new ProtocolException(PublicError.BUDGET_LIMIT); }
    private static long accumulate(long a,long b) {
        budget(a<=Long.MAX_VALUE-b);
        return a+b;
    }
    private boolean locked(String ref) {
        if ("vault".equals(ref)) return false;
        if (network.frozen(ref)) return true;
        for (var d:debits) if (ref.equals(d.leg.from)) return true;
        for (String id:uncertain) {
            if (pending.containsKey(id) && ref.equals(pending.get(id).to)
                    || refunds.containsKey(id) && ref.equals(refunds.get(id).shipment.from)) return true;
        }
        return false;
    }
    List<Shipment> preflight(ToolContext ctx,JsonObject args) {
        var list=args.getAsJsonArray("transfers");
        require(list!=null && list.size()>=1 && list.size()<=10);
        Map<String,Long> outgoing=new HashMap<>(),incoming=new HashMap<>();
        List<Shipment> legs=new ArrayList<>();
        long total=0,now=ctx.nowTick();
        budget(serial<=Long.MAX_VALUE-list.size());
        for(var item:list) {
            var leg=item.getAsJsonObject();
            String from=id(leg,"from"),to=id(leg,"to");
            long amount=amount(leg,"amount_b");
            require(!from.equals(to) && amount>0);
            if (locked(from) || locked(to)) throw new ProtocolException(PublicError.PENDING_REVIEW);
            total=accumulate(total,amount);
            var route=network.route(network.position(from),network.position(to),ctx.governance());
            long loss=route.loss(amount),net=amount-loss;
            budget(now<=Long.MAX_VALUE-route.delayTicks());
            outgoing.merge(from,amount,BidirectionalTransferService::accumulate);
            incoming.merge(to,net,BidirectionalTransferService::accumulate);
            legs.add(new Shipment("t"+Long.toString(serial+legs.size()+1,36),from,to,amount,loss,net,
                    route.mode(),route.distanceBlocks(),route.pathBlocks(),route.relayNodeRefs(),now,now+route.delayTicks(),
                    route.lossRatio(),BigDecimal.valueOf(ctx.governance().transferAbortLossRatio())));
        }
        budget(total<=ctx.request().capB());
        outgoing.forEach((ref,b)->budget(b<=(ref.equals("vault")?ledger.availableB():network.active(ref).free())));
        incoming.forEach((ref,b)->budget(b<=space(ref)));
        return legs;
    }
    private BigInteger balances(Set<String> sources) {
        BigInteger sum=BigInteger.ZERO;
        for (String source:sources) sum=sum.add(BigInteger.valueOf(
                "vault".equals(source)?ledger.biomass():network.node(source).balance));
        return sum;
    }
    JsonObject batch(ToolContext ctx, JsonObject args) {
        var key=QueenLedger.Key.of(ctx);
        if (replay(ctx,args)) return replay.get(key).result.deepCopy();
        var legs=preflight(ctx,args);
        var sources=new HashSet<String>();
        legs.forEach(s->sources.add(s.from));
        var beforeBatch=balances(sources);
        var results=new JsonArray();
        boolean review=false;
        long sent=0;
        for (var s:legs) {
            JsonObject result=new JsonObject();
            result.addProperty("from",s.from);
            result.addProperty("to",s.to);
            result.addProperty("status","rejected");
            result.addProperty("error",review?"pending_review":"not_available");
            if (!review) {
                serial++;
                boolean paid=false;
                if (s.from.equals("vault")) paid=ledger.spend(s.amount,0);
                else {
                    var origin=network.node(s.from);
                    long before=origin.balance;
                    try {
                        paid=network.write(Map.of(s.from,before-s.amount),s.start);
                        if (paid) origin.transferred=s.start;
                    } catch (RuntimeException | LinkageError ambiguous) {
                        review=true;
                        debits.add(new DebitReview(key,s,before,before-s.amount));
                        result.addProperty("transfer_id",s.transferId);
                        result.addProperty("status","pending_review");
                        result.addProperty("error","pending_review");
                        result.addProperty("before_b",encodeFixed(before));
                        result.addProperty("expected_after_b",encodeFixed(before-s.amount));
                    }
                }
                if (paid) {
                    add(s);
                    sent+=s.amount;
                    result=s.row("in_transit",s.start,0,0,true);
                }
            }
            result.addProperty("requested_b",encodeFixed(s.amount));
            result.addProperty("transferred_b","0");
            results.add(result);
        }
        var out=new JsonObject();
        out.add("results",results);
        out.addProperty("principal_sent_b",encodeFixed(sent));
        out.addProperty("vault_after_b",encodeFixed(ledger.biomass()));
        if (review) {
            out.addProperty("pending_review",true);
            reviews.add(new ReviewReceipt(key,args.deepCopy(),out.deepCopy()));
        } else out.addProperty("total_conserved",beforeBatch.equals(balances(sources).add(BigInteger.valueOf(sent))));
        if (sent>0 || review) replay.put(key,new Receipt(args.deepCopy(),out.deepCopy()));
        return out;
    }
    private long space(String ref) {
        if (ref.equals("vault")) return ledger.space();
        long room=Math.max(0,NATIVE_CAP-network.active(ref).balance);
        for (var other:pending.values()) if (other.to.equals(ref)) room=Math.max(0,room-other.net);
        return room;
    }
    private boolean credit(String transfer,String ref,long amount,long now,boolean refund) {
        if (amount==0) return true;
        if (ref.equals("vault")) return refund ? ledger.transferIn(amount) : ledger.acceptInbound(amount);
        if (locked(ref)) return false;
        var node=network.active(ref);
        if (node.balance>NATIVE_CAP-amount) return false;
        try {
            if (!network.write(Map.of(ref,node.balance+amount),now)) return false;
        } catch (RuntimeException | LinkageError ambiguous) {
            // An unverified native write or failed rollback is never retried, including after a restart.
            uncertain.add(transfer);
            return false;
        }
        node.transferred=now;
        return true;
    }
    private boolean online(String ref) { return ref.equals("vault") || network.online(ref); }

    /** No rerouting after departure. Offline and dormant accounts wait for fresh live evidence. */
    void advance(long now) {
        for (var entry:List.copyOf(refunds.entrySet())) payRefund(entry.getValue(),now);
        var iterator=pending.values().iterator();
        while (iterator.hasNext()) {
            Shipment s=iterator.next();
            if (uncertain.contains(s.transferId)) continue;
            boolean aborted=network.destroyed(s.to) || s.relays.stream().anyMatch(network::destroyed);
            long refund=0;
            if(aborted) {
                if (!network.destroyed(s.from)) {
                    refund=s.net-SupplyNetwork.portion(s.net,s.abortRatio,RoundingMode.CEILING);
                }
            } else {
                if(now<s.arrive || !online(s.to) || !s.relays.stream().allMatch(network::online)) continue;
                if(!credit(s.transferId,s.to,s.net,now,false)) continue;
            }
            if(s.to.equals("vault")) inboundVault-=s.net;
            iterator.remove();
            payRefund(new Settlement(s,aborted,now,refund,refund),now);
        }
        closed.removeIf(r -> now-r.tick>=1200);
        trimReplay();
    }
    private void payRefund(Settlement r,long now) {
        var s=r.shipment;
        if (uncertain.contains(s.transferId)) return;
        long remaining=r.outstanding;
        if (remaining>0 && online(s.from)) {
            long part=Math.min(remaining,space(s.from));
            if (credit(s.transferId,s.from,part,now,true)) remaining-=part;
        }
        // An offline origin can return. A confirmed-destroyed one cannot claim an outstanding remainder.
        long due=r.refund;
        if (remaining>0 && network.destroyed(s.from)) {
            due-=remaining;
            remaining=0;
        }
        var next=new Settlement(s,r.aborted,r.tick,due,remaining);
        if (remaining>0) refunds.put(s.transferId,next);
        else {
            refunds.remove(s.transferId);
            if(closed.size()>=HISTORY) closed.removeFirst();
            closed.addLast(next);
        }
    }
    public JsonObject summary() {
        var out=new JsonObject();
        var rows=new JsonArray();
        BigInteger transit=BigInteger.ZERO;
        int relayed=0;
        for(var s:pending.values()) {
            transit=transit.add(BigInteger.valueOf(s.net));
            if (!s.relays.isEmpty()) relayed++;
            if(rows.size()<HISTORY) rows.add(s.row(uncertain.contains(s.transferId)?"pending_review":"in_transit",s.start,0,0,false));
        }
        BigInteger due=BigInteger.ZERO;
        for (var r:refunds.values()) {
            due=due.add(BigInteger.valueOf(r.outstanding));
            var row=r.row();
            if (uncertain.contains(r.shipment.transferId)) row.addProperty("status","pending_review");
            if (rows.size()<HISTORY) rows.add(row);
        }
        out.addProperty("pending_refund_count",refunds.size());
        out.addProperty("pending_refund_b",due.toString());
        var recent=closed.descendingIterator();
        while (recent.hasNext() && rows.size()<HISTORY) rows.add(recent.next().row());
        out.addProperty("in_transit_count",pending.size());
        out.addProperty("transfer_review_count",uncertain.size()+debits.size());
        out.addProperty("in_transit_b",transit.toString());
        out.addProperty("relay_transfer_count",relayed);
        out.addProperty("vault_inbound_b",encodeFixed(inboundVault));
        out.add("transfers",rows);
        return out;
    }
}
