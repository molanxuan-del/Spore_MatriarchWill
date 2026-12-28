import { randomUUID } from 'node:crypto'
import { existsSync } from 'node:fs'
import { setTimeout as delay } from 'node:timers/promises'
import { recordManual, scrubSecrets } from './spectator-service.mjs'

const agent = new URL(existsSync(new URL('./agent/tools.mjs', import.meta.url)) ? './agent/' : '../agent/', import.meta.url)
const { createTools, loadManifest } = await import(new URL('tools.mjs', agent))
const { BridgeClient, readSession, requestId, active } = await import(new URL('bridge-client.mjs', agent))
const { openDocuments } = await import(new URL('documents.mjs', agent))
const manifest = loadManifest()
const node_ref = 'mind1', unit_ref = 'unit1', doc_id = 'doc1', expected_rev = 1
const samples = {
  catalog: {}, balance: {}, schedule_wakeup: {action:'read'}, vent_heat: {action:'status'},
  doc_list: {}, doc_read: {doc_id}, doc_search: {query:'巡查'},
  doc_write: {mode:'create',category:'archive',title:'巡查',section:'记录',body:'已完成巡查'},
  doc_organize: {doc_id,expected_rev,title:'巡查'}, doc_archive: {doc_id,expected_rev,action:'archive'},
  math_sandbox: {action:'eval',expression:'2+3*4'}, get_units: {}, query_units: {unit_refs:[unit_ref]},
  read_intel: {mode:'events'}, observe_unit: {unit_ref}, capture_image: {unit_ref},
  list_images: {}, read_image: {image_id:'image1'}, query_minds: {},
  transfer_biomass: {transfers:[{from:'vault',to:node_ref,amount_b:'1'}]},
  set_mind_rule: {action:'list',node_ref}, assign_research: {action:'assign',node_ref},
  support_mind: {node_ref,ability:'observe_pulse',params:{}}, manage_direct: {action:'list'},
  manage_force: {action:'create_team',unit_refs:[unit_ref]}, order_force: {order_type:'guard',scope:{team_ref:'team1'}},
  bombard_point: {shooters:[unit_ref],aim:{kind:'XYZ',x:0,y:64,z:0},max_rounds:1},
  order_status: {action:'status',order_id:'order1'},
  deploy_and_produce: {action:'quote',species:'spore:random',variant:'random',count:1,placement:{mode:'program'}},
  edit_behavior: {action:'list_blocks'},
  tune_mutation: {action:'quote',node_ref,source_species:'spore:inf_human',target_species:'spore:inf_zombie',level:1}
}
export const schemas = manifest.tools.map(({op,parameters}) => ({op,parameters,sample:samples[op]}))

export async function takeControl(world, config) {
  if (!world) throw Error('请先选择存档')
  const session = await readSession(world).catch(() => null)
  if (!active(session)) throw Error('请进入存档，执行 /matriarchwill setup 并确认母皇存活')
  const bridge = new BridgeClient(world, session, { manifestHash:manifest.sha256,
    timeoutMs:config.limits?.requestTimeoutMs, cap_b:config.cap_b, cap_e:config.cap_e })
  await bridge.snapshot('state').catch(() => { throw Error('存档状态或工具版本不匹配') })
  let seq = 0
  return async ({op,args}, secrets) => {
    const start = Date.now()
    let h = await bridge.verifySession()
    for (let i=0; i<30; i++) {
      await delay(100)
      const next = await bridge.verifySession()
      if (BigInt(next.tick) > BigInt(h.tick)) { h = next; break }
      if (i===29) throw Error('会话未推进，请恢复游戏并检查授权')
    }
    const documents = await openDocuments(bridge)
    const turn = ++seq, call = randomUUID()
    const tool = createTools({manifest,bridge,documents,secrets,supportsImages:true,getTurn:()=>turn}).find(t=>t.name===op)
    if (!tool) throw Error('未知工具')
    const {details,content} = await tool.execute(call,args)
    const result = scrubSecrets(details,secrets)
    const elapsed = Date.now()-start
    const row = {request_id:requestId(session.session_epoch,turn,call),source:'manual',seq:turn,
      op,tick:h.tick,args:scrubSecrets(args,secrets),...result,elapsed,session_epoch:session.session_epoch}
    const saved = await recordManual(bridge,row).then(()=>true,()=>false)
    return {result,elapsed,saved,image:content[1]?.data}
  }
}
