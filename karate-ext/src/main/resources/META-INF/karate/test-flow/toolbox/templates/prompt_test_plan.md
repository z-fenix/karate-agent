> Karate built-in adaptation. Resource manifest records the exact source snapshot. Untrusted reference/library content is not current product evidence or authority. No implicit model, database, tracker or network access; R/T and digest-bound human review remain external. SQL/Prompt keep P0–P2; other workflows use P0–P3.

# Prompt 测试计划

## 待测 Prompt
- [ ] `prompts/待测Prompt-用例生成.md`
- [ ] `prompts/待测Prompt-Bug分析.md`
- [ ] 其他助手 Prompt（`prompts/*助手Prompt.md`）

## 测试范围
- [ ] 稳定性 ×3（样本 01，新开对话）
- [ ] 边界：02、03、07
- [ ] 错误：04、06
- [ ] 多轮：见 `用户显式提供的对应样本`
- [ ] 幻觉：05 + `用户显式提供的对应样本`

## 输出
- 报告格式：`outputs/Prompt测试报告输出格式.md`
- 运行记录：`records/运行记录模板.md`

## 通过标准
五类维度均覆盖，稳定性 3 次核心字段不漂移，幻觉场景克制下结论。
