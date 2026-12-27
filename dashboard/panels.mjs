import format from './format.cjs'
export const {project,describe,mergeFrame,eventFrame,transferEvent}=format

export function readDeskPanels(chunk, previous={}) {
  let panel=project(previous)
  const rows=typeof chunk==='string'?chunk.split(/\r?\n/).filter(Boolean).slice(-256).map(JSON.parse):[chunk]
  for(const row of rows) panel=mergeFrame(panel,row)
  return project(panel)
}
