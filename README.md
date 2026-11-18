# camera-streaming

Cloned from orchestration-example. Multi-agent orchestration host: launchers,
policies, Landlock helper, group-refresh shell, setup/update/fix tooling.

## Layout

- `/home/dlang/git/camera-streaming/` — branch `orchestration` (managing tree)
- `/home/dlang/git/camera-streaming/master/` — worktree on branch `master`
- `/home/dlang/git/camera-streaming/sandbox/` — plans, research, PRs, failure logs

## Quick start

```bash
source ./orch/env
./setup_agent.sh my-feature
./run-grok-planner
```

Landlock (mutation-only) wraps agents via `agent-landlock` from `run-grok*`.
