# project-facts.md — camera-streaming

- Host: multi-agent host cloned from orchestration-example
- Sandbox: `@@SANDBOX_PATH@@/` (absolute: @@ORCH_ROOT@@/@@SANDBOX_PATH@@/)
- Layout: `@@ORCH_ROOT@@/` branch `orchestration`; `@@ORCH_ROOT@@/master/` branch `master`
- git_home: @@GIT_HOME@@
- Launch: `./run-grok-*` via `.grok/lib/grok-launch-common.sh` + `agent-landlock`
- Groups: source `./orch/env` (refresh-shell setuid)
- Before adding or changing user-visible wording, translations, or the user manual: read `docs/facts/translations.md`.

## Build and commit
- **Build type:** android-gradle
- **Standard build:** debug
- **Test build:** none
- Build: `./build_app --standard`. Never `--play`: it needs David at a terminal.
- Commit: `./build_app --standard "<message>"|@<msg_file> <paths...>` (commits exactly the named paths, builds, and tags builds). Do not push.
