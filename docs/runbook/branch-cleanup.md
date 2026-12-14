# 每晚清理已合并分支

用户 2026-12-14 要求：内容已合并进 main 的本地分支、对应 worktree 和远程分支（GitHub `github`、内部 Gogs `origin`）没必要留着，每天晚上 12 点自动清理，免得占磁盘。

- 脚本：`scripts/ops/cleanup-merged-branches.sh`（`--dry-run` 只列出不删），自测 `scripts/test_cleanup_merged_branches.py`
- 定时：launchd 用户服务 `com.yuanyuan.branch-cleanup`，模板 `deploy/launchd/com.yuanyuan.branch-cleanup.plist`，每天 00:00（本机时区，vs 为 America/New_York）；本机睡眠错过时唤醒后补跑一次
- 日志：`~/Library/Logs/shop-branch-cleanup.log`（每次一段：删了哪些、跳过哪些及原因、合计）

## 判定与跳过规则

已合并：
- 本地分支是 `github/main` 的祖先，或它的每个提交在 main 上都有等价补丁（`git cherry` 全为 `-`，如几个分支被拼成一个 PR 合并）。
- 远程分支是该远程自己 `main` 的祖先（远程只认祖先）。

一律不删：
- `main`、`master`、仓库默认分支与 GitHub 受保护分支；
- GitHub 上还有 open PR 的分支（合并列车与各线程在用的都在其中）；
- 同名远程分支还有没合进 main 的提交的本地分支；
- 检出在主仓库目录（主 worktree）的分支；
- worktree 有未提交改动（`__pycache__`、`*.pyc`、`.DS_Store` 不算）、被 `git worktree lock`、有进程以它为当前目录，或 6 小时内有过 git 操作（`SHOP_CLEANUP_FRESH_HOURS`）。

查不到 open PR 列表（gh 未登录、断网）或 fetch 失败时整次不删。分离 HEAD 的 worktree（如门禁的 `.worktrees/nightly`、部署用的 `.worktrees/deploy`）不归任何分支，不会被删。

## 安装、停用与手动运行

```bash
deploy/launchd/install-branch-cleanup.sh            # 安装或更新（复制当前检出里的脚本到 ~/.cache/shop-branch-cleanup/）
deploy/launchd/install-branch-cleanup.sh --status   # 状态与最近结果
deploy/launchd/install-branch-cleanup.sh --run-now  # 立即跑一次
deploy/launchd/install-branch-cleanup.sh --remove   # 停用并卸载
scripts/ops/cleanup-merged-branches.sh --dry-run    # 只看会删什么
```

脚本改动合并后，在主仓库拉取 main 再执行一次安装，定时任务才会用上新版本。删掉的分支可凭日志里的名字从 PR 页面或 `git reflog` 找回提交。
