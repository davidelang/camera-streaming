# Dispatcher wrappers

`run-script-grok-coder`, `run-script-grok-reviewer` and `run-script-grok-tester` replace a long-lived coder session with the pinned headless dispatcher (`third_party/agent-coordination-tickets/artifact/dispatch/dispatch`, upstream `docs/dispatch.md`). The dispatcher serves one channel node and starts **one fresh agent per job**. The wrappers add only what is local to this project: which plan file, which user, which Landlock profile, which Grok config home.

| Wrapper | Dispatcher role | Landlock profile | roles.config row |
|--|--|--|--|
| `run-script-grok-coder` | executor | `executor_landlock`, else `coder` | `executor` |
| `run-script-grok-reviewer` | reviewer (read-only) | `reviewer_landlock`, else `planner` | `reviewer` |
| `run-script-grok-tester` | tester (report-only) | `tester_landlock`, else `coder` | `tester` |

**One user, Landlock per role.** Every role runs as project.config `coder_user`. Each wrapper switches to it once, at start, with run-grok-coder's own mechanism: it sources `.grok/lib/grok-launch-common.sh` as the coder role and starts itself again through its `start_role_process` + `sudo -u <coder_user> -- env ... bash -c "$(role_exec_bash 002)"` line. The dispatcher and every agent it starts then run as that user, so there is at most one sudo password prompt per script start (none with NOPASSWD or a cached sudo timestamp) and no sudo per job. Roles are kept apart only by Landlock: `coder` for the executor and tester (builds write build directories), `planner` for the reviewer, including the blocking review the executor runs inside each job. The `*_landlock` keys are optional. `-U/--as-me` skips the switch (tests). Inboxes, logs, `costs.tsv` and job directories must be writable by `coder_user`: keep the sandbox's `connect/` tree group `ai-sandbox`, setgid, group-writable (2775), as `channel-setup` makes it.

## Running

```sh
./run-script-grok-coder 2>&1 | tee "$T/coder.log"            # asks before using <sandbox_dir>/connect/<branch>/config.diag
./run-script-grok-coder -y                                    # use it without asking
./run-script-grok-coder -d sandbox/connect/feature-x/config.diag -1   # oldest message only
./run-script-grok-coder -d DIAG -p sandbox/plans/x-plan.md     # one plan, no channel
./run-script-grok-reviewer -d DIAG -p PLAN -R A..B             # one review, no channel
./run-script-grok-coder -d DIAG -n                             # dry run: settings and agent command lines
```

Options are GNU `getopt` (short and long). The wrapper's own: `-d/--diag`, `-y/--yes`, `-U/--as-me` (stay the current user: no switch to `coder_user`, no sudo; for tests), `-h/--help`. Every dispatcher option passes through (`-t/--max-turns`, `-N/--node`, `-s/--sidecar`, `-v`, ...); `-h` prints both. The wrapper adds `-l orch/dispatch-launch-hook -c <pin>/artifact/channel -C <worktree>` (and for the coder `-N coder` unless the diag or its sidecar sets `executor.node`); giving one again overrides it.

**Plan file.** Without `-d`, the wrapper offers the standard plan of the channel tools, `<sandbox_dir>/connect/<git-branch>/config.diag`, where `<sandbox_dir>` is project.config `sandbox_dir` resolved the way `grok-launch-common.sh` does (relative to the worktree, or absolute). On a terminal it asks `Use ...? [y/N]` (before the user switch; the re-run gets the answer as `-d`); `-y` accepts without asking; with no terminal and no `-y` it exits 2. The dispatcher itself never prompts. With `-n` the wrapper prints the switch command it would run and does the dry run as the current user.

## The launch hook

`orch/dispatch-launch-hook` implements the dispatcher's hook contract

```
dispatch-launch-hook --role ROLE --access read-write|read-only --job-dir DIR --worktree DIR -- AGENT-ARGV...
```

It runs as the user it is called as (already `coder_user`; no sudo). It maps ROLE to the Landlock profile above, replaces the program name (`grok`, `cursor-agent`, `agy`) with `grok_bin_default` / `cursor_bin` / `antigravity_bin`, adds `--model` and `--reasoning-effort` from the role's `roles.config` row when the dispatcher passed none (this also covers the reviews an executor runs), and, in the worktree with umask 002, execs

```
env GIT_HOME=... ROLE_KEY=PROFILE DISPATCH_ROLE=... DISPATCH_ACCESS=... [GROK_HOME=...] \
  orch/agent-landlock --role PROFILE --worktree WT -- AGENT-ARGV...
```

Its notes go to stderr (the dispatcher keeps them in the run's `agent.err`); stdout is the agent's.

## Context window

`roles.config` `context=` is applied for headless runs. `256k` is Grok's default and needs nothing. For any other value (`500k`) the hook runs `orch/grok-context-home` (as the current user, i.e. `coder_user`), which makes or refreshes

```
<sandbox_dir>/grok-home/<user>/ctx-500000/
  config.toml        the user's ~/.grok/config.toml plus  [model."grok-4.7"] context_window = 500000
  everything else    symlinks to ~/.grok/... (sign-in, sessions, settings stay there)
```

and starts grok with `GROK_HOME` set to it. This is the only route that works headless: grok has no CLI flag, `/context-window` is just prompt text in `--single` mode, and the `GROK_CONFIG` overlay ignores `context_window`. It was verified with grok 1.0.92 (the session recorded `contextWindowTokens: 500000`; one without it recorded 256000). Sessions still land in the user's `~/.grok/sessions`.

To give the executor 500K, change its row: `executor ... context=500k`.

## Example

`docs/dispatch-wrappers.example.dispatch` is a sidecar for `sandbox/connect/<workspace>/config.diag`: copy it to `sandbox/connect/<workspace>/config.diag.dispatch`. The diag needs `COMPLETE`, `FAILURE`, `BLOCKED` and `STOPPED` message blocks on the coder-to-planner arrow (as in the channel example).

## Not covered here

- `sudo -u <coder_user>` must work for the person running the wrappers (as it does for `run-grok-coder`); it may ask for a password once per start.
- `coder_user` must have signed in to grok once, so `~/.grok` exists for the config home.

## Reviews and retries

The coder's dispatcher sends each blocking review straight to the reviewer node (`executor.review_node=reviewer` in the sidecar, with a `coder >-> reviewer` arrow and REVIEW / REVIEW-PASS / REVIEW-FAIL / REVIEW-ERROR verbs carrying `REF` and `ROUND`) and waits for the verdict itself, so reviews never wake the planner. Each job gets at most 3 review cycles: after a FAIL a fresh coder session fixes from the full review (`review-N.md`), then the range is reviewed again. A review without fewer problems (`PROBLEMS: N`) than the one before, or a third FAIL, sends FAILURE "re-plan needed" to the planner with `review-history.md` (copied to `executor.failure_log_dir`). A session that ends not done gets one retry at `executor.retry_effort`. The dispatcher never resets the tree, and the prompts forbid resets past the `builds` tag; build slips (the 3-strikes rule in `AGENTS.md`) stay inside the coder's own session. BLOCKED is only for something outside the code that prevents progress (permissions, contradictory instructions, missing access). Details: the pinned `docs/dispatch.md`.
