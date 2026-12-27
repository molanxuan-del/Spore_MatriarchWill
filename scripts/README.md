# 本地只读服务

双击打开只读看板.cmd，或从项目根执行 node scripts/desktop.mjs --world "<存档目录>" --open。默认 http://127.0.0.1:18731/，可用 --port 更改。Ctrl+C 结束。仅读取 session.json 与当前会话的 state.json、desk.json 和有界公开 replay.jsonl。快照不同刻、缺文件或符号链接均暂不展示。页面导入回放后停止实时刷新，刷新浏览器恢复。