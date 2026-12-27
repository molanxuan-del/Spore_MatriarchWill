import { check } from './files.mjs'

// Values have just two types. Names resolve only through private Maps.
const MAX = 1024
const variables = /^[a-zA-Z][a-zA-Z0-9_]{0,31}$/
const reserved = new Set(['let','constructor','prototype','globalThis','this','process','require','fetch','NaN','Infinity'])
const constants = new Map([['PI', Math.PI], ['E', Math.E]])
const unary = new Map([
  ['sin', Math.sin], ['cos', Math.cos], ['tan', Math.tan], ['asin', Math.asin], ['acos', Math.acos],
  ['atan', Math.atan], ['sqrt', Math.sqrt], ['cbrt', Math.cbrt], ['abs', Math.abs], ['floor', Math.floor],
  ['ceil', Math.ceil], ['round', Math.round], ['trunc', Math.trunc], ['sign', Math.sign],
  ['log', Math.log], ['log10', Math.log10], ['exp', Math.exp]
])
const binary = new Map([
  ['+', (a,b)=>a+b], ['-', (a,b)=>a-b], ['*', (a,b)=>a*b], ['/', (a,b)=>a/b], ['%', (a,b)=>a%b],
  ['^', Math.pow], ['==', (a,b)=>+(a===b)], ['!=', (a,b)=>+(a!==b)], ['<', (a,b)=>+(a<b)],
  ['<=', (a,b)=>+(a<=b)], ['>', (a,b)=>+(a>b)], ['>=', (a,b)=>+(a>=b)]
])
const precedence = new Map([['||',1], ['&&',2], ['==',3], ['!=',3], ['<',4], ['>',4], ['<=',4],
  ['>=',4], ['+',5], ['-',5], ['*',6], ['/',6], ['%',6], ['^',7]])
const aggregates = new Set(['len','sum','avg','arr_min','arr_max'])
const calls = new Set([...unary.keys(), ...aggregates, 'atan2','min','max','pow','clamp','hypot','range'])
const number = x => { check(Number.isFinite(x)); return x }
const nameOK = x => typeof x === 'string' && variables.test(x) && !reserved.has(x) && !constants.has(x) && !calls.has(x)

function budget() {
  const deadline = performance.now() + 50
  let remaining = 10000
  return (cost = 1) => check((remaining -= cost) >= 0 && performance.now() <= deadline, 'budget_limit')
}

// Sticky tokens reject unrecognized input at its exact position. No member access or strings.
function parse(source, params, step) {
  check(typeof source === 'string' && source.length <= 8192)
  check(Array.isArray(params) && params.length <= 32 && params.every(nameOK) && new Set(params).size === params.length)
  const names = new Set(params)
  const lexer = /\s+|(?:\d+(?:\.\d+)?|\.\d+)(?:[eE][+-]?\d+)?|[A-Za-z][A-Za-z_0-9]*|==|!=|<=|>=|&&|\|\||[+\-*/%^!<>=?:;()[\],]/y
  let token
  function next() {
    step(0)
    const old = token
    do {
      if (lexer.lastIndex === source.length) { token = ''; break }
      const match = lexer.exec(source)
      check(match)
      token = match[0]
    } while (/^\s/.test(token))
    return old
  }
  function take(s) { if (token !== s) return false; next(); return true }
  function need(s) { check(take(s)) }
  function node(op, args, value) {
    const depth = 1 + args.reduce((d,x) => Math.max(d,x.depth), 0)
    check(depth <= 64, 'budget_limit')
    return {op, args, value, depth}
  }
  function list(end, depth) {
    const args = []
    if (!take(end)) {
      do {
        check(args.length < MAX, 'budget_limit')
        args.push(expr(0, depth+1))
      } while (take(','))
      need(end)
    }
    return args
  }
  function expr(min = 0, depth = 1) {
    check(depth <= 64, 'budget_limit')
    const first = next()
    let left
    if (first === '(') { left = expr(0,depth+1); need(')') }
    else if (first === '[') left = node('array',list(']',depth))
    else if (first === '-' || first === '!') left = node('unary',[expr(7,depth+1)],first)
    else if (/^[\d.]/.test(first)) left = node('literal',[],number(Number(first)))
    else if (take('(')) {
      check(calls.has(first))
      left = node('call',list(')',depth),first)
    } else {
      check(names.has(first) || constants.has(first))
      left = node('variable',[],first)
    }
    for (;;) {
      if (take('[')) {
        left = node('index',[left,expr(0,depth+1)])
        need(']')
      } else if (precedence.get(token) >= min) {
        const op = next()
        left = node(op,[left,expr(precedence.get(op) + (op === '^' ? 0 : 1),depth+1)])
      } else if (min === 0 && take('?')) {
        const yes = expr(0,depth+1)
        need(':')
        left = node('choose',[left,yes,expr(0,depth+1)])
      } else return left
    }
  }
  next()
  const bindings = []
  while (take('let')) {
    const key = next()
    check(nameOK(key) && !names.has(key))
    need('=')
    bindings.push([key,expr()])
    names.add(key)
    need(';')
  }
  const last = expr()
  take(';')
  check(token === '')
  step(0)
  return {bindings,last}
}

function call(fn,args,step) {
  const [a,b,c] = args
  if (aggregates.has(fn)) {
    check(args.length === 1 && Array.isArray(a))
    if (fn === 'len') return a.length
    step(a.length)
    if (fn === 'arr_min') return Math.min(...a)
    if (fn === 'arr_max') return Math.max(...a)
    const sum = a.reduce((s,v)=>number(s+v),0)
    return fn === 'avg' ? sum/a.length : sum
  }
  args.forEach(number)
  if (unary.has(fn)) { check(args.length === 1); return unary.get(fn)(a) }
  if (fn === 'range') {
    check(args.length >= 1 && args.length <= 3)
    const start = b === undefined ? 0 : a, end = b ?? a, stride = c ?? 1
    check(stride !== 0)
    const length = Math.max(0,Math.ceil((end-start)/stride))
    check(length <= MAX, 'budget_limit')
    step(length)
    return Array.from({length},(_,i)=>number(start+i*stride))
  }
  if (fn === 'clamp') { check(args.length === 3 && b <= c); return Math.max(b, Math.min(a,c)) }
  if (fn === 'min') return Math.min(...args)
  if (fn === 'max') return Math.max(...args)
  if (fn === 'hypot') return Math.hypot(...args)
  check(args.length === 2 && (fn === 'atan2' || fn === 'pow'))
  return fn === 'atan2' ? Math.atan2(a,b) : Math.pow(a,b)
}

export function calculate(expression, inputs = {}, params = Object.keys(inputs)) {
  const step = budget()
  const {bindings,last} = parse(expression,params,step)
  check(Object.keys(inputs).length === params.length)
  const env = new Map(constants)
  for (const key of params) {
    check(Object.hasOwn(inputs,key))
    const value = inputs[key]
    if (Array.isArray(value)) {
      check(value.length <= MAX, 'budget_limit')
      step(value.length)
      env.set(key,Array.from(value,number))
    } else env.set(key,number(value))
  }
  function visit({op,args,value}) {
    step()
    if (op === 'literal') return value
    if (op === 'variable') return env.get(value)
    if (op === 'array') return args.map(x=>number(visit(x)))
    if (op === 'call') {
      const result = call(value,args.map(visit),step)
      return Array.isArray(result) ? result : number(result)
    }
    const a = visit(args[0])
    if (op === 'index') {
      const index = visit(args[1])
      check(Array.isArray(a) && Number.isInteger(index) && index >= 0 && index < a.length)
      return number(a[index])
    }
    number(a)
    if (op === 'unary') return value === '-' ? -a : +!a
    if (op === 'choose') return visit(args[a ? 1 : 2])
    if (op === '&&') return +(!!a && !!number(visit(args[1])))
    if (op === '||') return +(!!a || !!number(visit(args[1])))
    return number(binary.get(op)(a,number(visit(args[1]))))
  }
  for (const [name,tree] of bindings) { step(); env.set(name,visit(tree)) }
  const result = visit(last)
  step(0)
  return result
}

export async function mathSandbox({action,name,description = '',params,expression,inputs = {}}, documents) {
  if (action === 'eval') return {value:calculate(expression,inputs,params)}
  if (action === 'save') parse(expression,params ?? [],budget())
  return documents.algorithms(action === 'save' || action === 'delete', rows => {
    if (action === 'list') return {algorithms:rows.map(({name,description,params})=>({name,description,params}))}
    const i = rows.findIndex(row => row.name === name)
    if (action === 'save') {
      check(i >= 0 || rows.length < 64, 'budget_limit')
      rows[i < 0 ? rows.length : i] = {name,description,params:params ?? [],expression}
      return {name,saved:true}
    }
    check(i >= 0, 'not_available')
    if (action === 'delete') { rows.splice(i,1); return {name,deleted:true} }
    check(action === 'run')
    return {name,value:calculate(rows[i].expression,inputs,rows[i].params)}
  })
}
