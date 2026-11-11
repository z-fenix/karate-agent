> Karate JVM adaptation; exact source snapshot in resource-manifest.json. Canonical cases remain the only case truth; reference sheet JSON is interoperability format, not a second truth.

# 文件契约

JSON 顶层 `title`、`generated_at`、`skill_invocation`、`sheets`；可附 `input_quality: {level: L0/L1/L2}`。每表 `name`、`kind`（test_cases/analysis）、`columns`、`rows`；行含 `values`。`divider: true` 分隔行不计用例。候选表 `case_set: candidate`，每条 `gap` 非空，`feature` 可辅助导图归组。旧输入自定义 ID 保留，不强迫重编号。示例不是当前事实；只接受明确输入。

八列表头固定顺序；正式非空必填、唯一 ID、有效优先级/状态且无 gap。结构检查不证明业务正确或覆盖，追踪另需人工评审。

用例按[分组契约](test-suite-grouping.md)记录 `test_type` 与 `automation` 元数据；分组工具按功能/接口/性能/UI 分主表，并以分析型索引引用用户交互自动化等执行视图，不增加八列或复制用例。正式/候选、脚本状态与执行结果分开；专项最低要求见[专项标准](test-type-standards.md)。旧输入无分类保持待分类。

## JVM 交付边界

源与目标必须显式指定且限制在项目/工作区内。

JVM 内置服务负责导入、校验、分组、合并和导出；不运行参考包 Python/Node/Bash 脚本。

JVM 导出器规范化八列，回读 XLSX 字段及 ZIP CRC。默认安全去重且绝不覆盖输入；交付前检查实际产物、源 hash 和导出结果，生成代码不等于导出完成。

XLSX：黑体 SimHei、冻结表头、自动筛选/换行、状态下拉、优先级颜色，不通过整行红、待定整行灰。HTML：离线筛选、搜索、修改执行状态；localStorage 按报告隔离，修改不会反写 XLSX/JSON。存储不可用时提示，既有状态保留；同一报告浏览器保存状态可覆盖显示值。
