# 母皇意志观察台

直接打开 HTML，导入 sample-replay.jsonl，拖动滑条逐帧查看。每行一份公开 JSON 快照，最大 8 MiB。仅使用公开字段，数值按固定比例 120000 换算，未报告字段显示横线。触手按数组顺序显示，守恒使用原始定点整数相加。热量没有 heat_cap 时以 100 作为显示刻度。样例仅演示界面，不代表游戏已发布全部字段。

Node 侧 readDeskPanels(chunk, previous) 接受对象或完整 JSONL 行。普通快照替换旧值，独立 op 事件保留最近 200 条。HTML 内嵌 format.cjs 和 viewer.mjs，修改后同步脚本，再运行 node dashboard/test.mjs 检查一致性。