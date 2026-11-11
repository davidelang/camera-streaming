# build-examples/makefile

Build type `makefile`. A project selects it with the line
`- **Build type:** makefile` in the `## Build and commit` section of its committed
project-facts.md.

The clone copies `Makefile` into `master/` and records `local Makefile` on the
orchestration root. This README is not installed. The type does not install
`build_app`.

`make` is the build. The skeleton's `test` recipe fails until the project
replaces it. Commit stays `git add` of the named files, then `git commit`.
