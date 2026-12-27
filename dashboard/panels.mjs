import format from './format.cjs'
export const {project,describe}=format

// Each public snapshot replaces its predecessor. Only explicit event rows accumulate.
export function readDeskPanels(chunk, previous={}) {
  let panel=previous
  for(const row of typeof chunk==='string'?chunk.split(/\r?\n/).filter(Boolean).map(JSON.parse):[chunk]){
    const next=project(row)
    panel=next.op?{...project(panel),tick:next.tick??panel.tick,tools:[...(Array.isArray(panel.tools)?panel.tools.map(x=>project(x)):[]),next].slice(-200)}:next
  }
  return project(panel)
}