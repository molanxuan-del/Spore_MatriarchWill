package dev.matriarchwill.hatch;

import com.google.gson.*;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.ToolQuote;
import dev.matriarchwill.mind.MindNetworkManager;
import dev.matriarchwill.mind.SupplyNetwork;
import dev.matriarchwill.registry.ToolContext;
import java.math.*;
import java.util.Optional;
import java.util.Map;
import java.util.LinkedHashMap;
import static dev.matriarchwill.config.GovernanceSnapshot.toFixed;
import static dev.matriarchwill.core.Protocol.*;

/** Geometry and published prices only. No entity probes or hidden-player queries. */
public final class DeploymentQuoter {
    public record Site(String producer, String dimension, BlockPos center) {
        public Site { id(producer); require(dimension != null && center != null); }
    }
    public interface Catalog {
        UnitTier tier(String species);
        default boolean discovered(String species) { return true; }
        default boolean available(OrganKind kind,String species) { return true; }
        /** A stable draw for this request from a prepriced pool. No world probes or RNG mutation. */
        default Optional<String> randomContent(String pool, String request) { return Optional.empty(); }
        /** Already filtered, installed native pool. A tier catalogue alone cannot authorize a draw. */
        default java.util.List<String> nativeCandidates(String pool) { return java.util.List.of(); }
        boolean finalized(String species, String template, int version);
        /** Flat minimum unless a catalog explicitly prices this species within the inclusive bounds. */
        default int calamityPrice(String species, GovernanceSnapshot g) { return g.costUnitCalamityMin(); }
    }
    public record Plan(OrganKind kind, Site site, BlockPos pos, String species, String variant,
                       String template, Integer version, int count, long baseB, long extraB,
                       long extraE, int durationTicks, ToolQuote price, double farMultiplier, int farMinimum,
                       BlockPos center,double radius,boolean local) {
        public Plan(OrganKind kind,Site site,BlockPos pos,String species,String variant,String template,Integer version,
                    int count,long baseB,long extraB,long extraE,int durationTicks,ToolQuote price,double farMultiplier,int farMinimum) {
            this(kind,site,pos,species,variant,template,version,count,baseB,extraB,extraE,durationTicks,price,
                    farMultiplier,farMinimum,pos,0,!"queen".equals(site.producer));
        }
        public Plan {
            if (center==null) {
                center=pos;
                local=!"queen".equals(site.producer);
            }
        }
        public String mode() { return string(price.details(),"placement_mode"); }
        public boolean directedWomb() { return kind==OrganKind.RECONSTRUCTOR && carrier(); }
        Plan resolved(BlockPos at) {
            return new Plan(kind,site,at,species,variant,template,version,count,baseB,extraB,extraE,durationTicks,
                    price,farMultiplier,farMinimum,center,radius,local);
        }
        /** Cumulative surcharge for confirmed carrier additions only. */
        long surchargeB(int delivered) {
            if (delivered==0) return 0;
            var d = price.details();
            long location = amount(d,"placement_b");
            if (d.has("zone_tier") && string(d,"zone_tier").equals("mind_zone")) {
                return location+SupplyNetwork.portion(delivered*(baseB+extraB),
                        d.get("loss_ratio").getAsBigDecimal(),RoundingMode.CEILING);
            }
            if (flag(d,"in_coverage")) return location;
            long content = delivered*((baseB+extraB)/FIXED_SCALE);
            return location + toFixed(Math.max(farMinimum,BigDecimal.valueOf(content)
                    .multiply(BigDecimal.valueOf(farMultiplier)).setScale(0,RoundingMode.CEILING).longValueExact()));
        }
        public boolean shell() { return kind == OrganKind.RECONSTRUCTOR && species == null; }
        public boolean carrier() { return species != null; }
    }
    private final MindNetworkManager minds;
    private final Catalog catalog;
    public DeploymentQuoter(MindNetworkManager minds, Catalog catalog) {
        this.minds = minds;
        this.catalog = catalog;
    }
    public static int organPrice(OrganKind kind, GovernanceSnapshot g) {
        return switch (kind) {
            case SINKER -> g.costOrganSinker();
            case MOUND -> g.costOrganMound();
            case VIGIL -> g.costOrganVigil();
            case USURPER -> g.costOrganUsurper();
            case UMARMED -> g.costOrganUmarmed();
            case BRAUREI -> g.costOrganBraurei();
            case DELUSIONER -> g.costOrganDelusioner();
            case CRADLE -> g.costOrganCradle();
            case HIVETUMOR -> g.costOrganHivetumor();
            case PROTO -> g.costOrganProto();
            case RECONSTRUCTOR -> g.wombUnitB();
            case VERVA -> throw invalid();
        };
    }
    public static int unitPrice(UnitTier tier, GovernanceSnapshot g) {
        return switch (tier) {
            case NORMAL -> g.costUnitNormal();
            case EVOLVED -> g.costUnitEvolved();
            case HYPER -> g.costUnitHyper();
            case SPECIAL -> g.costUnitSpecial();
            case CALAMITY -> g.costUnitCalamityMin();
            default -> throw new ProtocolException(PublicError.CAPABILITY_UNAVAILABLE);
        };
    }
    private static int axis(JsonObject pos, String axis) {
        var v = scalar(pos,axis);
        require(v.isNumber());
        double value = Math.floor(v.getAsDouble());
        require(value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE);
        return (int)value;
    }
    /** Only the verified block may be inserted. A changed bracket requires a fresh quote. */
    boolean samePriceAt(Plan p,BlockPos at,GovernanceSnapshot g) {
        if (at==null || p.center==null) return false;
        if ("exact".equals(p.mode()) && !at.equals(p.center)) return false;
        if ("area".equals(p.mode()) && (!(p.radius>0) || SupplyNetwork.distance(at,p.center)>p.radius)) return false;
        if (p.local && !MindNetworkManager.inside(p.site.center,at,128,128)) return false;
        BlockPos vault=minds.queenPos(p.site.dimension);
        boolean core=SupplyNetwork.distance(vault,at)<=g.supplyFreeRadiusBlocks() && Math.abs((long)vault.y()-at.y())<=64;
        boolean remote=!core && minds.covers(p.site.dimension,at);
        var details=p.price.details();
        if (details.has("native_pool") && !catalog.nativeCandidates(string(details,"native_pool")).contains(p.species()))
            return false;
        if (!(core?"queen_core":remote?"mind_zone":"out_of_range").equals(string(details,"zone_tier"))) return false;
        return !remote || minds.route(vault,at,g).lossRatio().compareTo(details.get("loss_ratio").getAsBigDecimal())==0;
    }
    private record Draw(String epoch,String request,String pool) {}
    private final Map<Draw,String> draws=new LinkedHashMap<>();
    private String draw(ToolContext c,String pool) {
        var choices=catalog.nativeCandidates(pool).stream().filter(java.util.Objects::nonNull)
                .filter(s->switch (catalog.tier(s)) {
                    case NORMAL,EVOLVED,HYPER,SPECIAL -> true;
                    default -> false;
                }).distinct().sorted().toList();
        if (choices.isEmpty()) throw new ProtocolException(PublicError.CAPABILITY_UNAVAILABLE);
        var key=new Draw(c.scopes().queenEpoch(),c.request().requestId(),pool);
        String choice=draws.computeIfAbsent(key,k->choices.get(Math.floorMod(k.hashCode(),choices.size())));
        if (!choices.contains(choice)) throw new ProtocolException(PublicError.STALE_ORDER);
        if (draws.size()>256) draws.remove(draws.keySet().iterator().next());
        return choice;
    }
    public Plan plan(ToolContext c, JsonObject a, Site site, int count, boolean local) {
        require(count >= 1 && count <= 32);
        var g = c.governance();
        String action = string(a,"action");
        OrganKind kind = a.has("kind") ? OrganKind.fromId(string(a,"kind"))
                : action.equals("build_shell") ? OrganKind.RECONSTRUCTOR : OrganKind.VERVA;
        boolean directed = kind == OrganKind.RECONSTRUCTOR && a.has("species")
                && (action.equals("quote") || action.equals("produce"));
        boolean shell = kind == OrganKind.RECONSTRUCTOR && !directed, carrier = kind == OrganKind.VERVA || directed;
        require(switch (action) {
            case "quote" -> true;
            case "build_shell" -> shell;
            case "deploy_organ" -> !shell;
            case "produce" -> carrier;
            default -> false;
        });
        String species = a.has("species") ? string(a,"species") : null;
        String variant = a.has("variant") ? string(a,"variant") : null;
        String nativePool="random".equals(variant) ? species : null;
        if (variant!=null && !"random".equals(variant)) {
            require(variant.matches("[0-9]{1,10}"));
            require(Long.parseLong(variant)<=Integer.MAX_VALUE);
        }
        String template = a.has("template_id") ? id(a,"template_id") : null;
        Integer version = a.has("template_ver") ? integer(a,"template_ver") : null;
        require((template == null) == (version == null));
        int base, durationTicks = 0, unitE = 0, extra = 0;
        if (carrier) {
            require(species != null);
            if ("random".equals(variant)) {
                require(template == null);
                species = draw(c,species);
                variant = null;
            }
            if (!catalog.discovered(species)) throw new ProtocolException(PublicError.NOT_AVAILABLE);
            UnitTier tier = catalog.tier(species);
            require(!directed || tier == UnitTier.CALAMITY);
            base = unitPrice(tier,g);
            if (tier == UnitTier.CALAMITY) {
                base = catalog.calamityPrice(species,g);
                require(base >= g.costUnitCalamityMin() && base <= g.costUnitCalamityMax());
            }
            if (template != null) {
                require(tier == UnitTier.EVOLVED && catalog.finalized(species,template,version));
                extra = g.costUnitCustomEvolvedB()-base;
                unitE = g.costUnitCustomEvolvedE();
                require(extra >= 0);
            }
            require(base > 0);
            durationTicks = g.hatchTicks(tier);
            if (tier == UnitTier.CALAMITY) {
                require(variant == null);
                kind = OrganKind.RECONSTRUCTOR;
            }
        } else {
            require(species == null && template == null && !"random".equals(variant));
            base = organPrice(kind,g);
            if (kind==OrganKind.SINKER) unitE=g.costOrganSinkerE();
            else if (shell) unitE = g.wombUnitE();
            else if (kind == OrganKind.CRADLE) unitE = g.costOrganCradleE();
        }
        if (!catalog.available(kind,species) || local && kind==OrganKind.RECONSTRUCTOR)
            throw new ProtocolException(PublicError.CAPABILITY_UNAVAILABLE);
        JsonObject placement = object(a,"placement");
        String mode = string(placement,"mode");
        BlockPos pos = site.center;
        double radius=0;
        int locationB, locationE;
        switch (mode) {
            case "program" -> {
                require(!placement.has("pos") && !placement.has("radius"));
                locationB = g.placementProgramB(); locationE = g.placementProgramE();
            }
            case "area", "exact" -> {
                JsonObject p = object(placement,"pos");
                pos = new BlockPos(axis(p,"x"),axis(p,"y"),axis(p,"z"));
                boolean area = mode.equals("area");
                if (area) {
                    radius=reading(placement,"radius");
                    require(radius>0);
                } else require(!placement.has("radius"));
                locationB = area ? g.placementAreaB() : g.placementExactB();
                locationE = area ? g.placementAreaE() : g.placementExactE();
            }
            default -> throw invalid();
        }
        // A supported mind is the physical producer, never the origin of treasury-backed resources.
        if (local && !MindNetworkManager.inside(site.center,pos,128,128)) throw new ProtocolException(PublicError.NOT_AVAILABLE);
        BlockPos vault=local ? minds.queenPos(site.dimension) : site.center;
        double distance=SupplyNetwork.distance(vault,pos);
        boolean core=distance<=g.supplyFreeRadiusBlocks() && Math.abs((long)vault.y()-pos.y())<=64;
        boolean remote=!core && minds.covers(site.dimension,pos);
        boolean covered=core || remote;
        if (!covered && (local || !action.equals("quote") && !(a.has("allow_out_of_range") && flag(a,"allow_out_of_range"))))
            throw new ProtocolException(PublicError.NOT_AVAILABLE);
        var route=remote ? minds.route(vault,pos,g) : null;
        long contentB = (shell ? g.shellBaseB() : 0L) + count*(long)(base+extra);
        long contentE = (shell ? g.shellBaseE() : 0L) + count*(long)unitE;
        long farB = covered ? 0 : Math.max(g.outOfRangeBMin(), BigDecimal.valueOf(contentB)
                .multiply(BigDecimal.valueOf(g.outOfRangeBMult())).setScale(0,RoundingMode.CEILING).longValueExact());
        int farE = covered ? 0 : g.outOfRangeE();
        long distanceB=remote ? SupplyNetwork.portion(toFixed(contentB),route.lossRatio(),RoundingMode.CEILING) : toFixed(farB);
        long b = Math.addExact(toFixed(contentB+locationB),distanceB);
        long e = toFixed(contentE+locationE+farE);
        long until = c.request().expiresTick();
        var details = new JsonObject();
        details.addProperty("placement_mode",mode);
        if (nativePool!=null) details.addProperty("native_pool",nativePool);
        if (mode.equals("area")) {
            details.add("center",object(placement,"pos").deepCopy());
            details.addProperty("radius",radius);
        }
        if (kind==OrganKind.SINKER) details.addProperty("protected_impact_check",true);
        details.addProperty("content_b",encodeFixed(toFixed(contentB)));
        details.addProperty("content_e",encodeFixed(toFixed(contentE)));
        details.addProperty("placement_b",encodeFixed(toFixed(locationB)));
        details.addProperty("placement_e",encodeFixed(toFixed(locationE)));
        details.addProperty("out_of_range_b",encodeFixed(toFixed(farB)));
        details.addProperty("out_of_range_e",encodeFixed(toFixed(farE)));
        details.addProperty("in_coverage",covered);
        details.addProperty("zone_tier",core ? "queen_core" : remote ? "mind_zone" : "out_of_range");
        details.addProperty("route_mode",remote ? route.mode() : "direct");
        details.addProperty("relay_hops",remote ? route.relayNodeRefs().size() : 0);
        details.addProperty("distance_blocks",distance);
        details.addProperty("loss_ratio",remote ? route.lossRatio() : BigDecimal.valueOf(core ? 0 : g.outOfRangeBMult()));
        details.addProperty("distance_surcharge_b",encodeFixed(distanceB));
        details.addProperty("total_b",encodeFixed(b));
        details.addProperty("total_e",encodeFixed(e));
        details.addProperty("quote_expires_tick",encodeTick(until));
        details.addProperty("count",count);
        if (carrier) {
            details.addProperty("species",species);
            if (kind==OrganKind.RECONSTRUCTOR) {
                details.addProperty("requires_shell",true);
                details.addProperty("native_maturation",true);
                details.addProperty("calamity_price_b",encodeFixed(toFixed(base)));
            }
            details.addProperty("hatch_ticks",durationTicks);
            details.addProperty("carrier_kind",kind.id());
        }
        var q = new ToolQuote(b,e,(float)(e/(double)FIXED_SCALE*g.heatPerEnergy()),until,null,details);
        return new Plan(kind,site,mode.equals("area")?null:pos,species,variant,template,version,count,toFixed(base),toFixed(extra),
                toFixed(unitE),durationTicks,q,g.outOfRangeBMult(),g.outOfRangeBMin(),pos,radius,local);
    }
}
