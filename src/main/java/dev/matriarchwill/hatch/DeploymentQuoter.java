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
        /** Spore 2.2.1b VariantKeeper.amountOfMutations and the corresponding enum IDs, all zero-based. */
        default boolean validVariant(String species,int value) {
            int count=switch (species) {
                case "spore:braurei","spore:delusioner","spore:inf_pillager" -> 2;
                case "spore:inf_hazmat","spore:scamper","spore:usurper" -> 3;
                case "spore:umarmed","spore:vigil" -> 4;
                case "spore:bairn","spore:busser","spore:chemist","spore:conductor","spore:gargoyle",
                        "spore:griefer","spore:howler","spore:naiad","spore:protector","spore:slasher",
                        "spore:spitter","spore:thorn" -> 5;
                case "spore:inf_villager","spore:inf_diseased_villager" -> 7;
                case "spore:inf_player" -> 9;
                default -> 0;
            };
            return value>=0 && value<count;
        }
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
        /** Old program prices carried no route. Only upgrade an already funded zero-loss core placement. */
        Plan upgrade() {
            var d=price.details();
            if (d.has("zone_tier") || !"program".equals(mode()) || local || center==null
                    || d.has("out_of_range_b") && amount(d,"out_of_range_b")!=0
                    || d.has("out_of_range_e") && amount(d,"out_of_range_e")!=0
                    || d.has("distance_surcharge_b") && amount(d,"distance_surcharge_b")!=0
                    || price.costE()!=Math.addExact(Math.multiplyExact((long)count,extraE),
                            d.has("placement_e")?amount(d,"placement_e"):0)
                    || !center.equals(site.center) || d.has("in_coverage") && !flag(d,"in_coverage")
                    || d.has("loss_ratio") && d.get("loss_ratio").getAsBigDecimal().signum()!=0
                    || price.costB()!=Math.addExact(Math.multiplyExact((long)count,Math.addExact(baseB,extraB)),
                            d.has("placement_b")?amount(d,"placement_b"):0)) return this;
            d.addProperty("in_coverage",true);
            d.addProperty("zone_tier","queen_core");
            d.addProperty("route_mode","direct");
            d.addProperty("relay_hops",0);
            d.addProperty("distance_blocks",0);
            d.addProperty("loss_ratio",0);
            d.addProperty("distance_surcharge_b","0");
            if (!d.has("placement_b")) d.addProperty("placement_b","0");
            var upgraded=new ToolQuote(price.costB(),price.costE(),price.heatDelta(),price.expiresTick(),price.error(),d);
            return new Plan(kind,site,pos,species,variant,template,version,count,baseB,extraB,extraE,durationTicks,
                    upgraded,farMultiplier,farMinimum,center,radius,local);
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
    private record Draw(dev.matriarchwill.core.Envelope.ReignScopes scope,String request,String pool) {}
    private record Offer(Draw draw,String token,String choice,Site site,JsonObject placement,int count,
                         long b,long e,float heat,long expires) {}
    private final Map<Draw,Offer> offers=new LinkedHashMap<>();
    private final long drawSeed=java.util.concurrent.ThreadLocalRandom.current().nextLong();
    private Offer offer(ToolContext c,String pool,String variant,Site site,JsonObject args,int count) {
        if ("random".equals(variant)) {
            var same=offers.get(new Draw(c.scopes(),c.request().requestId(),pool));
            if (same!=null && same.expires<=c.nowTick()) same=null;
            if (same!=null || "quote".equals(string(args,"action"))) return same;
            // Existing clients repeat variant=random. Reuse their most recent matching quote.
            Offer latest=null;
            for (var o:offers.values()) if (o.draw.scope.equals(c.scopes()) && o.draw.pool.equals(pool)
                    && o.expires>c.nowTick() && o.site.equals(site) && o.count==count && o.placement.equals(object(args,"placement")))
                latest=o;
            return latest;
        }
        return offers.values().stream().filter(o -> o.token.equals(variant) && o.draw.scope.equals(c.scopes())
                && o.draw.pool.equals(pool)).findFirst().orElseThrow(()->new ProtocolException(PublicError.STALE_ORDER));
    }
    /** Only a successful explicit quote may allocate or evict a binding. */
    void commitOffer(ToolContext c,JsonObject args,Plan plan) {
        var price=plan.price;
        var details=price.details();
        if (!details.has("quote_token")) return;
        var key=new Draw(c.scopes(),c.request().requestId(),string(details,"native_pool"));
        var offer=new Offer(key,string(details,"quote_token"),plan.species,plan.site,object(args,"placement").deepCopy(),
                plan.count,price.costB(),price.costE(),price.heatDelta(),price.expiresTick());
        c.afterRead(()->{
            offers.values().removeIf(o->o.expires<=c.nowTick());
            if (offers.values().stream().anyMatch(o -> o.token.equals(offer.token))) return;
            offers.put(key,offer);
            if (offers.size()>256) offers.remove(offers.keySet().iterator().next());
        });
    }
    void consume(Plan plan) {
        var d=plan.price.details();
        if (d.has("quote_token")) offers.values().removeIf(o -> o.token.equals(string(d,"quote_token")));
    }
    java.util.List<String> candidates(String pool) {
        return catalog.nativeCandidates(pool).stream().filter(java.util.Objects::nonNull)
                .filter(s->switch (catalog.tier(s)) {
                    case NORMAL,EVOLVED,HYPER,SPECIAL -> true;
                    default -> false;
                }).toList();
    }
    private String draw(ToolContext c,String pool,Offer offer) {
        var choices=candidates(pool);
        if (choices.isEmpty()) throw new ProtocolException(PublicError.CAPABILITY_UNAVAILABLE);
        // The same request gets the same weighted sample in quote and execute, without storing a draft.
        if (offer==null) {
            var key=new Draw(c.scopes(),c.request().requestId(),pool);
            return choices.get(new java.util.SplittableRandom(drawSeed ^ key.hashCode()).nextInt(choices.size()));
        }
        if (!choices.contains(offer.choice)) throw new ProtocolException(PublicError.STALE_ORDER);
        return offer.choice;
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
        boolean random="random".equals(variant) || variant!=null && variant.startsWith("random:");
        if (carrier && species!=null && !"spore:random".equals(species) && !catalog.discovered(species))
            throw new ProtocolException(PublicError.NOT_AVAILABLE);
        if (random || "spore:random".equals(species)) require(random && "spore:random".equals(species));
        String nativePool=random ? species : null;
        Offer offer=null;
        if (variant!=null && !random) {
            require(variant.matches("[0-9]{1,10}"));
            require(Long.parseLong(variant)<=Integer.MAX_VALUE && kind!=OrganKind.SINKER && !shell && (!carrier || species!=null)
                    && catalog.validVariant(carrier?species:kind.id(),Integer.parseInt(variant)));
        }
        String template = a.has("template_id") ? id(a,"template_id") : null;
        Integer version = a.has("template_ver") ? integer(a,"template_ver") : null;
        require((template == null) == (version == null));
        int base, durationTicks = 0, unitE = 0, extra = 0;
        if (carrier) {
            require(species != null);
            if (random) {
                require(template == null && kind==OrganKind.VERVA);
                offer=offer(c,species,variant,site,a,count);
                species = draw(c,species,offer);
                variant = null;
            }
            if (!catalog.discovered(species) && !(random && g.blindSpeciesDiscovery())) throw new ProtocolException(PublicError.NOT_AVAILABLE);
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
            require(species == null && template == null && !random);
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
        if (nativePool!=null) {
            float heat=(float)(e/(double)FIXED_SCALE*g.heatPerEnergy());
            if (offer!=null) {
                if (c.nowTick()>=offer.expires || !site.equals(offer.site) || !placement.equals(offer.placement)
                        || count!=offer.count || b!=offer.b || e!=offer.e || heat!=offer.heat)
                    throw new ProtocolException(PublicError.STALE_ORDER);
                until=Math.min(until,offer.expires);
                details.addProperty("quote_token",offer.token);
            } else if (action.equals("quote")) details.addProperty("quote_token","random:"+java.util.UUID.randomUUID());
            details.addProperty("native_pool",nativePool);
        }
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
            details.addProperty("species",catalog.discovered(species)?species:"unknown");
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
