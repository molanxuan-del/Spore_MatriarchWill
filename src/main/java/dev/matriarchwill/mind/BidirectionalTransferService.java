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
    public record Settlement(Shipment shipment,boolean aborted,long tick,long refund) {
        public Settlement {
            require(tick>=shipment.start && refund>=0 && refund<=shipment.net
                    && (aborted || tick>=shipment.arrive && refund==0));
        }
        JsonObject row() { return shipment.row(aborted?"aborted":"arrived",tick,aborted?0:shipment.net,refund,false); }
    }
    public record State(long serial,List<Shipment> pending,List<Settlement> recent,Set<String> uncertain) {
        public State {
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
    public State save() { return new State(serial,List.copyOf(pending.values()),List.copyOf(closed),uncertain); }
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
        require(pending.keySet().containsAll(state.uncertain));
        uncertain.addAll(state.uncertain);
        for (String ref:seen) require(ref.startsWith("t") && Long.parseLong(ref.substring(1),36)<=serial);
    }
    private boolean known(String ref) { return ref.equals("vault") || network.node(ref)!=null; }
    private void add(Shipment s) {
        require(pending.putIfAbsent(s.transferId,s)==null);
        if(s.to.equals("vault")) inboundVault=Math.addExact(inboundVault,s.net);
    }
    void clear() {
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
    JsonObject batch(ToolContext ctx, JsonObject args) {
        var key=QueenLedger.Key.of(ctx);
        if (replay(ctx,args)) return replay.get(key).result.deepCopy();
        var list=args.getAsJsonArray("transfers");
        require(list!=null && list.size()>=1 && list.size()<=10);
        Set<String> touched=new HashSet<>();
        for(var item:list) {
            var leg=item.getAsJsonObject();
            touched.add(id(leg,"from")); touched.add(id(leg,"to"));
            require(amount(leg,"amount_b")>0);
        }
        BigInteger before=total(touched), sent=BigInteger.ZERO;
        var results=new JsonArray();
        for(var item:list) {
            var leg=item.getAsJsonObject();
            String from=id(leg,"from"), to=id(leg,"to");
            long b=amount(leg,"amount_b");
            JsonObject result;
            try {
                var s=dispatch(ctx,from,to,b);
                result=s.row("in_transit",s.start,0,0,true);
                sent=sent.add(BigInteger.valueOf(s.net)).add(BigInteger.valueOf(s.distanceLoss));
            } catch (ProtocolException denied) {
                if (denied.error()==PublicError.PENDING_REVIEW) throw denied;
                result=new JsonObject();
                result.addProperty("from",from);
                result.addProperty("to",to);
                result.addProperty("status","rejected");
                result.addProperty("error",denied.error().code());
            }
            result.addProperty("requested_b",encodeFixed(b));
            result.addProperty("transferred_b","0");
            results.add(result);
        }
        if (!before.equals(total(touched).add(sent))) throw new IllegalStateException("transfer reconciliation");
        var out=new JsonObject();
        out.add("results",results);
        out.addProperty("vault_after_b",encodeFixed(ledger.biomass()));
        out.addProperty("total_conserved",true);
        replay.put(key,new Receipt(args.deepCopy(),out.deepCopy()));
        return out;
    }
    private BigInteger total(Set<String> refs) {
        BigInteger sum = BigInteger.valueOf(ledger.biomass());
        for (String ref : refs) {
            var node = network.node(ref);
            if (node != null) sum = sum.add(BigInteger.valueOf(node.balance));
        }
        return sum;
    }
    private Shipment dispatch(ToolContext ctx,String from,String to,long amount) {
        require(!from.equals(to));
        var route=network.route(network.position(from),network.position(to),ctx.governance());
        long loss=route.loss(amount),net=amount-loss,now=ctx.nowTick();
        boolean sourceVault=from.equals("vault");
        if (amount>(sourceVault?ledger.availableB():network.active(from).free())
                || net>space(to) || now>Long.MAX_VALUE-route.delayTicks())
            throw new ProtocolException(PublicError.BUDGET_LIMIT);
        var s=new Shipment("t"+Long.toString(Math.incrementExact(serial),36),from,to,amount,loss,net,
                route.mode(),route.distanceBlocks(),route.pathBlocks(),route.relayNodeRefs(),now,now+route.delayTicks(),
                route.lossRatio(),BigDecimal.valueOf(ctx.governance().transferAbortLossRatio()));
        if (sourceVault) require(ledger.spend(amount,0));
        else {
            var origin=network.active(from);
            if (!network.write(Map.of(from,origin.balance-amount),now)) throw new ProtocolException(PublicError.NOT_AVAILABLE);
            origin.transferred=now;
        }
        serial++;
        add(s);
        return s;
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
        var iterator=pending.values().iterator();
        while (iterator.hasNext()) {
            Shipment s=iterator.next();
            if (uncertain.contains(s.transferId)) continue;
            boolean aborted=network.destroyed(s.to) || s.relays.stream().anyMatch(network::destroyed);
            long refund=0;
            if(aborted) {
                if (!network.destroyed(s.from)) {
                    if (!online(s.from)) continue;
                    long lost=SupplyNetwork.portion(s.net,s.abortRatio,RoundingMode.CEILING);
                    refund=Math.min(s.net-lost,space(s.from));
                    if (!credit(s.transferId,s.from,refund,now,true)) continue;
                }
            } else {
                if(now<s.arrive || !online(s.to) || !s.relays.stream().allMatch(network::online)) continue;
                if(!credit(s.transferId,s.to,s.net,now,false)) continue;
            }
            if(s.to.equals("vault")) inboundVault-=s.net;
            iterator.remove();
            if(closed.size()>=HISTORY) closed.removeFirst();
            closed.addLast(new Settlement(s,aborted,now,refund));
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
        var recent=closed.descendingIterator();
        while (recent.hasNext() && rows.size()<HISTORY) rows.add(recent.next().row());
        out.addProperty("in_transit_count",pending.size());
        out.addProperty("transfer_review_count",uncertain.size());
        out.addProperty("in_transit_b",transit.toString());
        out.addProperty("relay_transfer_count",relayed);
        out.addProperty("vault_inbound_b",encodeFixed(inboundVault));
        out.add("transfers",rows);
        return out;
    }
}
