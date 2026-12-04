# Commit Message 规范（Conventional Commits）

本仓库采用 [Conventional Commits](https://www.conventionalcommits.org/) 约定式提交。统一的提交信息让历史可读、可检索，也方便以后自动生成 changelog 与版本号。

## 格式

```
<type>(<scope>): <subject>

[body]

[footer]
```

- 首行（header）必填，body / footer 可选。
- `type` 与 `scope` 用英文，`subject` 可用中文或英文，但同一提交保持一致。

## type（必填）

| type | 含义 |
|---|---|
| `feat` | 新功能 |
| `fix` | 修复 bug |
| `docs` | 文档改动 |
| `style` | 代码风格（格式化、空格、分号等，不影响逻辑） |
| `refactor` | 重构（既不加功能也不修 bug） |
| `perf` | 性能优化 |
| `test` | 测试相关 |
| `build` | 构建系统或依赖（Maven / npm 等） |
| `ci` | CI 配置（GitHub Actions 等） |
| `chore` | 其他不影响 src 的杂项 |
| `revert` | 回滚某次提交 |

## scope（可选）

针对本仓库建议使用以下 scope（也可省略）：

- `agent` — Python Agent 服务
- `auth` / `product` / `inventory` / `order` / `payment` / `notification` — 后端六域
- `miniapp` — 小程序端（uni-app）
- `admin` — 管理端（Vue）
- `deps` / `build` / `ci` / `docs` — 工程与文档

## subject（必填）

- 用祈使句（现在时）描述**做了什么**，不要写"做了什么/完成了什么"。
- 首字母小写（英文）；中文无此要求。
- 不以句号结尾。
- 简短，建议 ≤ 50 字符，硬性 ≤ 100 字符。

## body（可选）

- 说明**为什么改**、改了什么、有什么影响，而不是复述代码。
- 每行不超过 72 字符。

## footer（可选）

- 破坏性变更：`BREAKING CHANGE: <描述>`
- 关联 issue：`Closes #123` / `Refs #123`

## 示例

✅ 好的：

```
feat(agent): add ReAct loop and product search tool
fix(order): prevent null userId from leaking all orders
feat(miniapp): support order status self-pickup display
refactor(payment): extract callback crypto into service
docs: add commit message convention
```

❌ 差的：

```
update files
fixed login bug
修改了一些东西
提交
```

## 校验

本地已配置 commit-msg 钩子（`.githooks/commit-msg`）自动校验格式。新克隆仓库后需手动启用一次：

```bash
git config core.hooksPath .githooks
```

## 推送前测试

每次 `git push` 前会自动运行一次**完整测试**（`mvn -B -f sky-take-out/pom.xml verify`，含单元测试、集成测试、架构规则、契约测试）。测试失败或前置条件不满足（未装 Maven、Docker 未运行）时**阻止推送**。

- 正常推送：直接 `git push`（会自动先跑完整测试）。
- 紧急跳过：`git push --no-verify` 或 `SKIP_TESTS=1 git push`。

## 参考

- [Conventional Commits](https://www.conventionalcommits.org/)
- [阮一峰：Commit message 和 Change log 编写指南](https://www.ruanyifeng.com/blog/2016/01/commit_message_change_log.html)
