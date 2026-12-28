---
name: fullstack-verify
description: 仅在用户明确指令“跑全量测试 / 走全量验证”时激活，执行前后端全量测试、架构门禁、类型检查与格式校验。
---

# LedgerPro 全量验证流程（需用户显式授权）

1. **Hook 与架构门禁**
   - `python -m unittest discover -s .agents/scripts -p "test_*.py"`
   - `cd front_end && pnpm check:arch`
   - `cd back_end && mvn test -Dtest=ArchitectureGuardTest`
2. **后端全量**
   - `cd back_end && mvn test-compile && mvn spotless:check && mvn test`
3. **前端全量**
   - `cd front_end && pnpm type-check && pnpm test:unit`
