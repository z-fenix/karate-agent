> Karate JVM adaptation; exact source snapshot in resource-manifest.json. Canonical cases remain the only case truth; reference sheet JSON is interoperability format, not a second truth.

# 设计与导图证据

Pencil 快照：`roots` 根数组，`pages` 每项 `{root, nodes}`；节点保留 id、parent、type、name、bounds、文字/样式、metadata。这是 MCP 后的标准化交接，工具返回不同形状时先规范化，不声称未返回的属性已确认。

页面矩阵至少记录页面/根 ID、变体 ID、来源、状态、触发、目标/返回、视觉属性、测试点 ID、用例 ID、缺口。无截图只能核对结构属性，不能声称视觉验收通过；MCP 缺失不得降级为直接读取 .pen。

导图默认复用本次识别模板：右向树、蓝色根、浅灰模块、曲线分支；说明与模块同层，用例下有体验动作/预期结果/测试结果，完整八字段与前置条件在备注。实际不通过展示结果描述/BUG编号/负责人，未知为未记录，不凭图生成缺陷。

导出 XMind（JSON/XML 双内容、原源文件附件）、离线交互 HTML、FreeMind MM、校验 JSON，不生成 `.drawio` 文件。HTML 支持模块选择、搜索、折叠、拖动/缩放、备注；大数据默认折叠。模块/数量由输入计算；无 feature 仅按表结构「测试用例」归组，不伪造业务测试点。其他表完整放补充资料备注。

回读节点标题/备注、用例 ID、源附件 CRC/SHA256、源文件不变。这不等同于 XMind 桌面所有版本兼容或逐像素验证。PNG/SVG/PDF 预览按需另行生成并核对，不依赖 `.drawio` 中间产物；基本导出无 GUI 依赖。
