// Shared cases for raw TypeBox and the Pi prepareArguments entrypoint.
const species = 'spore:knight', anonymous = 'unknown_sample_01'
const placement = {mode:'program'}, quote = {action:'quote',placement}
const mind = {node_ref:'m1'}, upsert = {...mind,action:'upsert'}
const alert = condition => ({...upsert,rule_kind:'alert',condition})
const low = {...upsert,rule_kind:'low_balance_alert'}
const local = {...upsert,rule_kind:'local_contingency',budget_cap_b:'120000',expires_tick:'200',max_uses:1,cooldown_ticks:1}
const reinforce = {kind:'local_reinforce',species,count:1}
const retreat = {kind:'unit_retreat',unit_ref:'u1',rally_ref:'r1'}
const support = (ability,params) => ({...mind,ability,params})
const rule = (window_ticks,count=1) => ({action:'unit_rule',unit_ref:'u1',rules:[{priority:0,
  conditions:[{id:'mind_contact_burst_ge',params:{window_ticks,count}}],actions:[{id:'breach_path',params:{}}]}]})
const see = {mode:'see_through',observer_ref:'u1',target_ref:'u2'}
const pool = { species:'spore:random',variant:'random' }
const token = 'random:07af5528-956d-4131-ad04-fe32620147ca'
// Minimal positive payloads. Removing any supplied field must invalidate that block.
export const builtins = {
  conditions: {
    self_hp_lt:{value:1}, self_net_hp_loss_ge:{window_ticks:200,ratio_or_hp:1},
    self_hit_count_ge:{window_ticks:200,count:128}, self_state_is:{flag:'on_ground'},
    self_dist_from_rally_gt:{rally_ref:'r1',blocks:1}, visible_target_dist_in:{}, target_unseen_ticks_ge:{ticks:0},
    target_in_focus_list:{}, target_outside_zone:{}, path_or_los_blocked:{}, last_contact_outcome_is:{outcome:'broken'},
    last_contact_hardness_in:{tiers:['hard']}, mind_contact_burst_ge:{window_ticks:1,count:256},
    squad_confirmed_loss_ratio_ge:{ratio:1}, cooldown_elapsed:{ticks:0}, always:{}
  },
  actions: {
    retreat_to_rally:{rally_ref:'r1'}, flee_from_target:{distance:4}, kite_at_range:{min_dist:8,max_dist:12},
    hold_position:{}, toggle_native_attack:{melee:false}, prioritize_target:{mode:'nearest'},
    breach_path:{}, bombard_wall:{}, escort_ally:{ally_ref:'a',max_dist:3}, disperse_search:{radius:8},
    trigger_capture_image:{cooldown_ticks:40}, emit_alert:{tag:'tag',cooldown_ticks:20}
  }
}
function block(kind,id,params) {
  const args = rule(10)
  args.rules[0][kind] = [{id,params}]
  return args
}
const hit = count => block('conditions','self_hit_count_ge',{window_ticks:1,count})
export const branches = [
  ...Object.entries(builtins).flatMap(([kind,blocks]) => Object.entries(blocks).map(([id,params]) => {
    const make = values => block(kind,id,values)
    return ['edit_behavior',make(params),make({...params,extra:1}),...Object.keys(params).map(k => {
      const subset = {...params}
      delete subset[k]
      return make(subset)
    })]
  })),
  ['edit_behavior',hit(128),hit(0),hit(129),hit(2147483647)],
  ['get_units',{species:anonymous},{species:'unknown_sample_'},{species:'unknown_sample_1x'}],
  ['query_units',{unit_refs:['u1'],species:anonymous},{species:anonymous},{unit_refs:['u1'],species:'unknown_sample_-1'}],
  ['get_units',{species},{species:'knight'}],
  ['read_intel',{mode:'mental_domain',cursor:'u1',limit:1},{mode:'events',cursor:'u1'},
    {mode:'mental_domain',cursor:'u1',target_ref:'u2'}],
  ['read_intel',see,{mode:see.mode},{mode:see.mode,observer_ref:'u1'},{mode:see.mode,target_ref:'u2'}],
  ['set_mind_rule',{...low,condition:{below_b:'1'}},low,{...low,condition:{}},{...low,condition:{below_b:'0'}},
    {...low,condition:{below_b:'1',hit:true}},alert({below_b:'1'})],
  ['set_mind_rule',alert({kind:'damage',hit:true,net_hp_loss_ge:1,channel:'net_hp_loss'}),
    ...[{x:1},{kind:'hit'},{channel:'self_hp'},{hit:false},{hp_ratio_lt:1.1},{window_ticks:1201},
        {kind:'enemy',channel:'vibration'},{contact_burst_ge:257},{target_ref:'u',hit:true}].map(alert)],
  ['set_mind_rule',{...alert({camera_ref:'u'}),rule_kind:'auto_capture'},alert({camera_ref:'u'})],
  ['set_mind_rule',{...local,contingency_action:reinforce},local,{...local,contingency_action:{...reinforce,unit_ref:'u'}}],
  ['set_mind_rule',{...local,contingency_action:retreat},{...local,contingency_action:{...retreat,species}},
    {...local,contingency_action:retreat,condition:{kind:'constructor_paid'}}],
  ['set_mind_rule',{...mind,action:'disable',rule_id:'r1'},{...mind,action:'disable'}],
  ['set_mind_rule',{...mind,action:'list',limit:50,cursor:'r1'},{...mind,action:'list',limit:51},
    {...mind,action:'disable',rule_id:'r1',cursor:'r2'},{...alert({hit:true}),limit:1}],
  ['deploy_and_produce',{...quote,species},quote,{...quote,kind:'spore:verva'},{...quote,species:anonymous},
    {...quote,species,template_id:'t'},{...quote,species,placement:{mode:'program',radius:1}}],
  ['deploy_and_produce',{...quote,kind:'sinker'},{...quote,kind:'sinker',species},{...quote,kind:'sinker',variant:'-1'}],
  ['deploy_and_produce',{action:'queue_list',cursor:'100',limit:100},{action:'queue_list',limit:101},
    {action:'queue_list',cursor:''},{action:'queue_cancel',queue_id:'q1',cursor:'100'}],
  // The discovery gate belongs to Java. Pi must not encode which species has how many variants.
  ...['0','5','9','2147483648','random'].flatMap(variant => ['spore:griefer','spore:knight','spore:unseen'].map(species =>
    ['deploy_and_produce',{...quote,species,variant},{...quote,species,variant:'1.5'}])),
  ['deploy_and_produce',{...quote,...pool},{...quote,species:pool.species},{...quote,...pool,template_id:'t',template_ver:1}],
  ['deploy_and_produce',{...quote,...pool,action:'produce',variant:token},{...quote,...pool,variant:'random:'+'-'.repeat(36)}],
  ['deploy_and_produce',{...quote,kind:'spore:vigil',variant:'4'},{...quote,kind:'spore:vigil',variant:'four'}],
  ['deploy_and_produce',{...quote,action:'produce',species},{...quote,action:'produce',kind:'cradle',species}],
  ['deploy_and_produce',{...quote,action:'build_shell'},{...quote,action:'build_shell',species}],
  ['deploy_and_produce',{...quote,action:'deploy_organ',kind:'cradle'},{...quote,action:'deploy_organ',kind:'spore:verva'}],
  ['support_mind',support('observe_pulse',{limit:20,observer_ref:'u1',since_tick:'0'}),support('observe_pulse',{species}),support('observe_pulse',{limit:21})],
  ['support_mind',support('reinforce',{species,count:1}),support('reinforce',{}),support('reinforce',{species,limit:1}),support('reinforce',{species,extra:1})],
  ['support_mind',support('reinforce',pool),support('reinforce',{species,variant:'random:'}),support('reinforce',{species,variant:'-1'})],
  ['support_mind',support('reinforce',{species,variant:'0'}),support('reinforce',{species,variant:'0a'})],
  ['support_mind',support('deploy_organ',{kind:'spore:braurei',variant:'2'}),support('deploy_organ',{kind:'spore:braurei',variant:'a'})],
  ['support_mind',support('deploy_organ',{kind:'sinker'}),support('deploy_organ',{}),support('deploy_organ',{kind:'sinker',species}),support('deploy_organ',{kind:'sinker',action:'produce'}),support('deploy_organ',{kind:'sinker',variant:'-1'})],
  ['edit_behavior',rule(200,256),rule(201),rule(0),rule(1,257),{...rule(1),species:anonymous}]
]
