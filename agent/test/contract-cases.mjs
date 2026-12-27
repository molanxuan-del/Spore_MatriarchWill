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
export const branches = [
  ['get_units',{species:anonymous},{species:'unknown_sample_'},{species:'unknown_sample_1x'}],
  ['query_units',{unit_refs:['u1'],species:anonymous},{species:anonymous},{unit_refs:['u1'],species:'unknown_sample_-1'}],
  ['get_units',{species},{species:'knight'}],
  ['read_intel',{mode:'mental_domain',cursor:'u1',limit:1},{mode:'events',cursor:'u1'},
    {mode:'mental_domain',cursor:'u1',target_ref:'u2'}],
  ['read_intel',see,{mode:see.mode},{mode:see.mode,observer_ref:'u1'},{mode:see.mode,target_ref:'u2'}],
  ['set_mind_rule',{...low,condition:{below_b:'0'}},low,{...low,condition:{}},{...low,condition:{below_b:'0',hit:true}}],
  ['set_mind_rule',alert({kind:'damage',hit:true,net_hp_loss_ge:1,channel:'net_hp_loss'}),
    ...[{x:1},{kind:'hit'},{channel:'self_hp'},{hit:false},{hp_ratio_lt:1.1},{window_ticks:1201},
        {kind:'enemy',channel:'vibration'},{contact_burst_ge:257},{target_ref:'u',hit:true}].map(alert)],
  ['set_mind_rule',{...alert({camera_ref:'u'}),rule_kind:'auto_capture'},alert({camera_ref:'u'})],
  ['set_mind_rule',{...local,contingency_action:reinforce},local,{...local,contingency_action:{...reinforce,unit_ref:'u'}}],
  ['set_mind_rule',{...local,contingency_action:retreat},{...local,contingency_action:{...retreat,species}}],
  ['set_mind_rule',{...mind,action:'disable',rule_id:'r1'},{...mind,action:'disable'}],
  ['set_mind_rule',{...mind,action:'list',limit:50,cursor:'r1'},{...mind,action:'list',limit:51},
    {...mind,action:'disable',rule_id:'r1',cursor:'r2'},{...alert({hit:true}),limit:1}],
  ['deploy_and_produce',{...quote,species},quote,{...quote,kind:'spore:verva'},{...quote,species:anonymous},
    {...quote,species,template_id:'t'},{...quote,species,placement:{mode:'program',radius:1}}],
  ['deploy_and_produce',{...quote,kind:'sinker'},{...quote,kind:'sinker',species},{...quote,kind:'sinker',variant:'0'}],
  ['deploy_and_produce',{...quote,species:'spore:inf_player',variant:'8'},{...quote,species,variant:'2147483648'},
    {...quote,species,variant:'2147483647'},{...quote,species,variant:'0'},{...quote,species,variant:'random'},
    {...quote,species:'spore:inf_player',variant:'9'},{...quote,species:'spore:griefer',variant:'5'}],
  ['deploy_and_produce',{...quote,...pool},{...quote,species:pool.species},{...quote,...pool,template_id:'t',template_ver:1}],
  ['deploy_and_produce',{...quote,...pool,action:'produce',variant:token},{...quote,...pool,variant:'random:'+'-'.repeat(36)}],
  ['deploy_and_produce',{...quote,kind:'spore:vigil',variant:'3'},{...quote,kind:'spore:vigil',variant:'4'}],
  ['deploy_and_produce',{...quote,action:'produce',species},{...quote,action:'produce',kind:'cradle',species}],
  ['deploy_and_produce',{...quote,action:'build_shell'},{...quote,action:'build_shell',species}],
  ['deploy_and_produce',{...quote,action:'deploy_organ',kind:'cradle'},{...quote,action:'deploy_organ',kind:'spore:verva'}],
  ['support_mind',support('observe_pulse',{limit:20,observer_ref:'u1',since_tick:'0'}),support('observe_pulse',{species}),support('observe_pulse',{limit:21})],
  ['support_mind',support('reinforce',{species,count:1}),support('reinforce',{}),support('reinforce',{species,limit:1}),support('reinforce',{species,extra:1})],
  ['support_mind',support('reinforce',pool),support('reinforce',{species,variant:'random'}),support('reinforce',{species,variant:'0'})],
  ['support_mind',support('deploy_organ',{kind:'spore:braurei',variant:'1'}),support('deploy_organ',{kind:'spore:braurei',variant:'2'})],
  ['support_mind',support('deploy_organ',{kind:'sinker'}),support('deploy_organ',{}),support('deploy_organ',{kind:'sinker',species}),support('deploy_organ',{kind:'sinker',action:'produce'}),support('deploy_organ',{kind:'sinker',variant:'0'})],
  ['edit_behavior',rule(200,256),rule(201),rule(0),rule(1,257),{...rule(1),species:anonymous}]
]
