import { test } from 'node:test'
import assert from 'node:assert/strict'
import { fixture } from './fixtures.mjs'
import { openDocuments } from '../documents.mjs'
import { createTools } from '../tools.mjs'
import { calculate } from '../math-sandbox.mjs'

async function open(bridge) {
  const documents = await openDocuments(bridge)
  const tool = createTools({bridge,documents}).find(t=>t.name==='math_sandbox')
  return async args => {
    const {details} = await tool.execute('math',args)
    assert.equal(details.charged_e,'0')
    assert.equal(details.charged_b,'0')
    return details
  }
}
test('ballistic_drop solves low angle, apex and landing height at several distances', async () => {
  const {world,bridge} = await fixture()
  const run = await open(bridge)
  const name = 'ballistic_drop'
  const expression = [
    'let d = hypot(dx,dz); let v2 = v0^2;',
    'let angle = atan((v2-sqrt(v2^2-g*(g*d^2+2*dy*v2)))/(g*d));',
    'let t = d/(v0*cos(angle));',
    '[angle,v0*sin(angle)*t-g*t^2/2,(v0*sin(angle))^2/(2*g)]'
  ].join('\n')
  assert((await run({action:'save',name,params:['dx','dy','dz','v0','g'],expression})).saved)
  const reload = await open((await fixture(world,{session_epoch:'ep2'})).bridge)
  for (const [dx,dy,dz] of [[30,0,40],[48,12,14],[80,-10,60],[90,6,-40]]) {
    const v0 = 40, g = 9.81, d = Math.hypot(dx,dz)
    const {value:[angle,y,apex]} = await reload({action:'run',name,inputs:{dx,dy,dz,v0,g}})
    const theta = (Math.asin((dy+g*d*d/v0**2)/Math.hypot(d,dy))+Math.atan2(dy,d))/2
    for (const [actual,expected] of [[angle,theta],[y,dy],[apex,(v0*Math.sin(theta))**2/(2*g)]])
      assert(Math.abs(actual-expected)<0.0000005)
  }
  const inherited = await open((await fixture(world,{session_epoch:'ep3',queen_epoch:'q2',memory_policy:'inherit'})).bridge)
  assert.equal((await inherited({action:'list'})).algorithms[0].name,name)
  const reset = await open((await fixture(world,{session_epoch:'ep4',queen_epoch:'q3'})).bridge)
  assert.deepEqual((await reset({action:'list'})).algorithms,[])
  const original = await open((await fixture(world,{session_epoch:'ep5'})).bridge)
  assert((await original({action:'delete',name})).deleted)
  assert.equal((await original({action:'run',name})).error,'not_available')
})

test('econ_roi ten-minute net biomass, energy and optimal value per biomass', async () => {
  const run = await open((await fixture()).bridge)
  const name = 'econ_roi'
  const expression = [
    'let net = 10*(4*minds+6*cradles-upkeep);',
    'let energy = 600*(.2+.05*minds)-10*cradles;',
    'let ratios = [power[0]/cost[0],power[1]/cost[1],power[2]/cost[2]];',
    'let best = arr_max(ratios); let index = best==ratios[0]?0:best==ratios[1]?1:2;',
    '[net,energy,index,best,floor(net/cost[index])]'
  ].join('\n')
  assert((await run({action:'save',name,description:'10 min',params:['minds','cradles','upkeep','power','cost'],expression})).accepted)
  for (const [minds,cradles,upkeep,power,expected] of [[2,3,4,[2,8,10],[220,150,1,.4,11]],[1,2,1,[2,4,12],[150,130,2,.4,5]]]) {
    const {value} = await run({action:'run',name,inputs:{minds,cradles,upkeep,power,cost:[10,20,30]}})
    value.forEach((v,i)=>assert(Math.abs(v-expected[i])<1e-6))
  }
})
test('restricted grammar, immutable locals, bounded evaluation and finite output', async () => {
  const run = await open((await fixture()).bridge)
  for (const expression of ['process.exit(1)','globalThis',"constructor.constructor('return process')()",
    '__proto__',"require('fs')","fetch('https://example.invalid')",'[1].constructor','PI.toString()',
    '1;while(true){}','for(;;){}','loop(loop(0))','let x=1;let x=2;x','let a=a;a','[1][2]',
    'sqrt(-1)','0/0','1/0','1e999','NaN','Infinity','[1,[2]]','range(1025)','range(1,2,0)',
    '('.repeat(65)+'1'+')'.repeat(65),'-'.repeat(70)+'1',Array(66).fill('1').join('+'),
    '['+Array(1025).fill(1).join(',')+']','let a=range(1024);'+Array(10).fill('sum(a)').join('+')]) {
    assert.equal((await run({action:'eval',expression})).accepted,false,expression)
  }
  for (const x of [Infinity,NaN,[NaN],[[1]],{},Array(1025).fill(0),'1'])
    assert.equal((await run({action:'eval',expression:'x',inputs:{x}})).accepted,false)
  assert.equal((await run({action:'save',name:'../file',expression:'1'})).accepted,false)
  assert.equal((await run({action:'save',name:'bad',expression:'process'})).accepted,false)
  assert.equal(calculate('len(range(1024))'),1024)
  assert.deepEqual(calculate('[2^3^2,-2^2,5%2,!0,1||1/0,0&&1/0,clamp(8,0,3),avg(range(0,5)),arr_min([3,2])]'),[512,-4,1,1,1,0,3,2,2])
  assert.equal(calculate('1<2 && 2<=2 && 3>2 && 3>=3 && 4!=5 ? 3:1/0'),3)
})

test('monotonic deadline aborts an otherwise valid expression after 50 ms', t => {
  let now = 0
  t.mock.method(performance,'now',()=>now+=26)
  assert.throws(()=>calculate('1+1'),/budget_limit/)
})
