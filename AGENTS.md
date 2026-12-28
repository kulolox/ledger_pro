# LedgerPro — Agent 精简核心契约

> 所有可静态/反射/Hook 拦截的规范已下沉至可执行检查：
> - 命令红线门禁：[`.agents/scripts/safety_check.py`](.agents/scripts/safety_check.py)
> - 前端架构守护：[`front_end/src/__tests__/architecture.guard.test.ts`](front_end/src/__tests__/architecture.guard.test.ts)（`pnpm check:arch`）
> - 后端架构守护：[`back_end/src/test/java/com/example/back_end/unit/ArchitectureGuardTest.java`](back_end/src/test/java/com/example/back_end/unit/ArchitectureGuardTest.java)
>
> 本文件仅保留经 A/B 实证高收益、且无法仅靠静态检查提前告知的隐性业务契约。

## 1. 执行红线（已由 `safety_check.py` Hook 硬拦截）
- **禁止擅自 `git commit` / `git push` / `git tag`**：改动后先汇报文件列表与变更，获明确授权再执行。
- **禁止擅自全量测试**：日常仅跑精准验证；仅在用户明确要求“跑全量测试”时方可执行全量套件。
- **私有运维文件严禁入库**：`scripts/`、`*.bat`、`*.ps1`、`.env`、`build.config*.json` 绝不开源。

## 2. 核心隐性业务契约
- **多账本归属校验**：所有交易读写必须通过 `AuthUtils.getCurrentUserId()` 显式核验 `book_id` 归属当前登录用户。
- **金额与雪花 ID**：接口与存储金额一律使用整数**“分”**（前端展示元 `÷100`、提交 `×100`，复用 `src/types/domain.ts`）；64 位雪花 ID 前端一律 `string`（`SnowflakeId`），比对用 `isSameId(a, b)`。
- **认证与加密**：登录账号字段为 `email`；登录/注册密码前端须先调用 `@/utils/crypto` RSA 公钥加密再传，后端私钥解密后走 BCrypt；401 由 `@/utils/request` 自动无感刷新 Token。
- **离线同步状态机**（`front_end/src/utils/sync.ts`）：`sync_status` 为 `pending | synced | failed`；同步必须在 `syncing` 互斥锁保护下严格按 `pushDeletes -> pushPending -> pullFromServer` 顺序执行。
- **缓存与分类隔离**：交易查询按 `userId::bookId::month` 缓存，写操作后调用 `evictTransactionCache(bookId)` 精确淘汰；分类写操作仅面向 `user_category`（`category` 表只读）。
- **统一响应与 UI 包名**：后端统一 HTTP 200 + `Result<T>`（`code: 0` 成功，业务异常抛 `BizException`）；前端 Wot UI 包名为 `@wot-ui/ui`（**非** `wot-design-uni`）。

## 3. 日常精准验证命令
- **前端**：`cd front_end && pnpm type-check`、`pnpm check:arch`、`npx vitest run <单测文件>`
- **后端**：`cd back_end && mvn test-compile`、`mvn test -Dtest=ArchitectureGuardTest`、`mvn test -Dtest=XxxTest`、`mvn spotless:apply`
- **Hook**：`python -m unittest discover -s .agents/scripts -p "test_*.py"`
