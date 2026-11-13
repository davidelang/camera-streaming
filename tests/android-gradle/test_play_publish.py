#!/usr/bin/env python3
"""Regression tests for play-publish notes-base, play tag, release-name provenance, auth order,
build_app's Play query-before-re-exec, and detached-HEAD moving tags.

Scratch git repos and caches stay under ~/playstore (never /tmp). No live Play calls.
Run from anywhere:
  PYTHONDONTWRITEBYTECODE=1 PYTHONPYCACHEPREFIX=$HOME/playstore/pycache \\
    python3 tests/android-gradle/test_play_publish.py
"""
from __future__ import annotations

import importlib.util
import os
import shutil
import subprocess
import sys
import tempfile
import traceback
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PP_PATH = ROOT / "build-examples/android-gradle/play-publish"
SCRATCH = Path(os.path.expanduser("~/playstore/play-publish-test"))
PASS = FAIL = 0


def load_pp():
    import importlib.machinery
    loader = importlib.machinery.SourceFileLoader("play_publish", str(PP_PATH))
    spec = importlib.util.spec_from_loader(loader.name, loader)
    mod = importlib.util.module_from_spec(spec)
    loader.exec_module(mod)
    return mod


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("PASS  " + name)
    else:
        FAIL += 1
        print("FAIL  " + name + (("  " + detail) if detail else ""))


def run(cmd, cwd, check_rc=True, env=None):
    e = os.environ.copy()
    e["PYTHONDONTWRITEBYTECODE"] = "1"
    e["PYTHONPYCACHEPREFIX"] = str(SCRATCH / "pycache")
    if env:
        e.update(env)
    p = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True, env=e)
    if check_rc and p.returncode:
        raise RuntimeError("%s failed in %s: %s%s" % (cmd, cwd, p.stdout, p.stderr))
    return p


def git_repo(name):
    d = SCRATCH / name
    if d.exists():
        shutil.rmtree(d)
    d.mkdir(parents=True)
    run(["git", "init", "-b", "master"], d)
    run(["git", "config", "user.name", "Test"], d)
    run(["git", "config", "user.email", "test@example.com"], d)
    (d / "f").write_text("a\n")
    run(["git", "add", "f"], d)
    run(["git", "commit", "-m", "root"], d)
    return d


def sha(cwd, rev="HEAD"):
    return run(["git", "rev-parse", rev], cwd).stdout.strip()


def die_caught(fn, *a, **k):
    try:
        fn(*a, **k)
        return None
    except SystemExit as e:
        return e.code


def test_format_and_parse(pp):
    c = "a36abf76ad089e82173e76bb4e598543026ecd52"
    check("format exact-tag versionName",
          pp.format_release_name(25, "v0.9.3", c) == "25 (v0.9.3 @a36abf76ad08)")
    check("format describe versionName",
          pp.format_release_name(25, "v0.9.3-5-ga36abf76", c) ==
          "25 (v0.9.3-5-ga36abf76 @a36abf76ad08)")
    check("reject unsafe versionName paren",
          die_caught(pp.format_release_name, 1, "x(y)", c) == 1)
    check("parse provenance prefers @ over -g",
          pp.notes_base_from_release_name("25 (v0.9.3-5-ga36abf76 @a36abf76ad08)") ==
          ("provenance", "a36abf76ad08"))
    check("parse legacy describe -g",
          pp.notes_base_from_release_name("15 (v0.9.2-38-gb2c2ca61)") ==
          ("describe-hash", "b2c2ca61"))
    check("parse legacy exact-tag name",
          pp.notes_base_from_release_name("24 (v0.9.3)") == ("tag", "v0.9.3"))
    check("parse empty name fails",
          pp.notes_base_from_release_name("")[0] is None)
    check("NOTES_LIMIT is 500", pp.NOTES_LIMIT == 500)


def test_git_resolution(pp):
    repo = git_repo("tag-ancestor")
    root = sha(repo)
    (repo / "f").write_text("b\n")
    run(["git", "add", "f"], repo)
    run(["git", "commit", "-m", "second"], repo)
    head = sha(repo)
    run(["git", "tag", "-a", "v0.9.3", "-m", "v0.9.3", root], repo)

    # cwd must be the repo for git helpers
    old = os.getcwd()
    os.chdir(repo)
    try:
        check("resolve_exact_tag finds annotated tag",
              pp.resolve_exact_tag("v0.9.3") == root)
        check("resolve_exact_tag ignores missing",
              pp.resolve_exact_tag("v9.9.9") is None)
        # branch with same name must not count as tag
        run(["git", "branch", "not-a-release"], repo)
        check("resolve_exact_tag refuses branch name",
              pp.resolve_exact_tag("not-a-release") is None)

        # provenance path via require_ancestor
        check("require_ancestor accepts ancestor",
              die_caught(pp.require_ancestor, root, "tag v0.9.3") is None)
        # non-ancestor: create divergent commit
        run(["git", "checkout", "-q", "--orphan", "other"], repo)
        (repo / "f").write_text("z\n")
        run(["git", "add", "f"], repo)
        run(["git", "commit", "-m", "orphan"], repo)
        orphan = sha(repo)
        run(["git", "checkout", "-q", "master"], repo)
        check("require_ancestor rejects non-ancestor",
              die_caught(pp.require_ancestor, orphan, "orphan") == 1)

        # Simulate notes_base_from_release_name + tag resolution for "24 (v0.9.3)"
        kind, token = pp.notes_base_from_release_name("24 (v0.9.3)")
        base = pp.resolve_exact_tag(token)
        check("legacy hashless tag resolves to root", kind == "tag" and base == root)
        check("legacy hashless tag is ancestor of HEAD",
              die_caught(pp.require_ancestor, base, "tag v0.9.3") is None)

        # absent tag name in release
        kind2, tok2 = pp.notes_base_from_release_name("24 (v0.9.9)")
        check("absent tag candidate stays tag kind", kind2 == "tag" and tok2 == "v0.9.9")
        check("absent tag does not resolve", pp.resolve_exact_tag(tok2) is None)

        # new provenance name
        name = pp.format_release_name(25, "v0.9.3", head)
        kind3, tok3 = pp.notes_base_from_release_name(name)
        check("new provenance kind", kind3 == "provenance")
        check("new provenance token is short hash prefix of HEAD",
              head.startswith(tok3) and len(tok3) == 12)
    finally:
        os.chdir(old)


def test_mocked_dry_run_notes_base(pp):
    """Drive notes-base selection with a fake highest release; no HTTP upload."""
    repo = git_repo("mock-play")
    root = sha(repo)
    run(["git", "tag", "-a", "v0.9.3", "-m", "v0.9.3", root], repo)
    (repo / "f").write_text("c\n")
    run(["git", "add", "f"], repo)
    run(["git", "commit", "-m", "feature"], repo)
    head = sha(repo)
    # write notes exclude next to play-publish (already exists in tree); also local empty
    work = SCRATCH / "mock-work"
    if work.exists():
        shutil.rmtree(work)
    work.mkdir()
    # exclude file is loaded from dirname of play-publish

    old = os.getcwd()
    os.chdir(repo)
    try:
        # Build a tiny harness that calls the resolution block logic
        cases = [
            ("24 (v0.9.3)", "tag", root),
            ("15 (v0.9.2-38-g%s)" % root[:8], "describe-hash", root),
            ("25 (v0.9.3 @%s)" % head[:12], "provenance", head),
        ]
        for name, expect_kind, expect_full in cases:
            kind, token = pp.notes_base_from_release_name(name)
            if kind == "tag":
                base = pp.resolve_exact_tag(token)
            else:
                base = pp.git_commit(token)
            check("mock resolve %s -> %s" % (name, expect_kind),
                  kind == expect_kind and base == expect_full,
                  detail="got %s %s" % (kind, base))

        # notes-file path only (editor path needs a TTY and WORK_DIR; covered by limits below)
        nf = work / "notes.txt"
        nf.write_text("custom notes for play\n")
        check("get_notes from file ignores base",
              pp.get_notes(None, str(nf)) == "custom notes for play")
        empty = work / "empty.txt"
        empty.write_text("  \n")
        check("empty notes-file dies", die_caught(pp.get_notes, None, str(empty)) == 1)
        big = work / "big.txt"
        big.write_text("x" * 501)
        check("oversize notes-file dies", die_caught(pp.get_notes, None, str(big)) == 1)
        # git log subjects used for generated notes (no editor): mirror get_notes filter
        subjects = subprocess.run(
            ["git", "log", "--no-merges", "--format=%s", root + "..HEAD"],
            capture_output=True, text=True, check=True).stdout.splitlines()
        check("generated notes would include feature commit", "feature" in subjects)

    finally:
        os.chdir(old)


def test_main_does_not_shadow_token_helper(pp):
    """t213u regression: a later `token = ...` in main() made token(a.key) UnboundLocalError."""
    names = pp.main.__code__.co_varnames
    check("main() does not bind local name 'token' (would shadow helper)",
          "token" not in names, detail="co_varnames=%r" % (names,))
    shadowed = [fn for fn in (
        "local_notes_base", "play_tag_name", "play_tag_commit", "move_play_tag",
        "notes_base_from_release_name", "get_notes",
    ) if "token" in getattr(pp, fn).__code__.co_varnames]
    check("notes-base and play-tag helpers do not bind local name 'token'",
          not shadowed, detail="shadowed: %r" % (shadowed,))
    check("module-level token() is callable", callable(pp.token))

    # Runtime proof: after the release-name prints, calling the helper must not raise
    # UnboundLocalError. Stub everything before auth; stop inside token() with a sentinel.
    repo = git_repo("token-shadow")
    head = sha(repo)
    work = SCRATCH / "token-shadow-work"
    if work.exists():
        shutil.rmtree(work)
    work.mkdir()
    aab = work / "app.aab"
    aab.write_bytes(b"not-a-real-aab")
    key = work / "sa.json"
    key.write_text('{"client_email":"bot@example.com","private_key":"x","token_uri":"https://example/token"}')

    class StopAuth(Exception):
        pass

    old_cwd = os.getcwd()
    os.chdir(repo)
    notes = work / "notes.txt"
    notes.write_text("notes for token-shadow test\n")
    argv = [
        "play-publish",
        "--aab", str(aab),
        "--version-code", "36",
        "--build-commit", head,
        "--aapt2", "/bin/true",
        "--key", str(key),
        "--work-dir", str(work),
        "--notes-file", str(notes),
        "--dry-run",
    ]
    old_argv = sys.argv
    real_token = pp.token

    def fake_badging(aab_path, aapt2):
        return "com.example.app", 36, "v0.9.10-8-g1bd75c80b"

    def fake_token(key_path):
        # Reaching here means the name resolved to the helper, not an unbound local.
        raise StopAuth("auth reached with key=%s" % key_path)

    try:
        sys.argv = argv
        pp.badging = fake_badging
        pp.token = fake_token
        try:
            pp.main()
            check("main() reached token() helper before Play auth", False, detail="main returned without StopAuth")
        except StopAuth as e:
            check("main() reached token() helper before Play auth", True, detail=str(e))
        except UnboundLocalError as e:
            check("main() reached token() helper before Play auth", False, detail="UnboundLocalError: %s" % e)
        except SystemExit as e:
            check("main() reached token() helper before Play auth", False, detail="SystemExit %s" % e.code)
    finally:
        sys.argv = old_argv
        pp.token = real_token
        # badging may not have been on module before; restore if we overwrote
        if hasattr(pp, "badging") and pp.badging is fake_badging:
            # reload original from source would be heavy; re-exec loader for cleanliness next test
            pass
        os.chdir(old_cwd)



def test_play_tag_helpers(pp):
    repo = git_repo("play-tag-helpers")
    root = sha(repo)
    old = os.getcwd()
    os.chdir(repo)
    try:
        check("play_tag_name on master is play", pp.play_tag_name() == "play")
        check("play_tag_commit missing is None", pp.play_tag_commit("play") is None)
        code = die_caught(pp.local_notes_base, None, None)
        check("missing play tag dies before any need for Play", code == 1)

        run(["git", "tag", "play", root], repo)
        check("play_tag_commit finds lightweight tag", pp.play_tag_commit("play") == root)
        base, src = pp.local_notes_base(None, None)
        check("local_notes_base uses play tag", base == root and src == "play-tag")

        (repo / "f").write_text("b\n")
        run(["git", "add", "f"], repo)
        run(["git", "commit", "-m", "feature"], repo)
        head = sha(repo)
        name = pp.move_play_tag(head)
        check("move_play_tag name on master", name == "play")
        check("move_play_tag points at commit", pp.play_tag_commit("play") == head)

        run(["git", "checkout", "-q", "-b", "agent-1"], repo)
        check("play_tag_name on a branch is <branch>/play", pp.play_tag_name() == "agent-1/play")
        check("branch play tag does not exist yet", pp.play_tag_commit("agent-1/play") is None)
        # -B still works with no branch play tag
        base2, src2 = pp.local_notes_base(None, root)
        check("--notes-base works without the branch play tag", base2 == root and src2 == "notes-base")
        pp.move_play_tag(head)
        check("move_play_tag on a branch", pp.play_tag_commit("agent-1/play") == head)
        # master play tag is unchanged
        check("master play tag left alone", pp.play_tag_commit("play") == head)

        # non-ancestor tag
        run(["git", "checkout", "-q", "--orphan", "other"], repo)
        (repo / "f").write_text("z\n")
        run(["git", "add", "f"], repo)
        run(["git", "commit", "-m", "orphan"], repo)
        orphan = sha(repo)
        run(["git", "checkout", "-q", "master"], repo)
        run(["git", "tag", "-f", "play", orphan], repo)
        check("play tag that is not an ancestor of HEAD dies",
              die_caught(pp.local_notes_base, None, None) == 1)
    finally:
        os.chdir(old)


def _main_argv(repo, work, *, vc=36, notes_file=None, notes_base=None, dry_run=True):
    head = sha(repo)
    aab = work / "app.aab"
    if not aab.exists():
        aab.write_bytes(b"not-a-real-aab")
    key = work / "sa.json"
    if not key.exists():
        key.write_text('{"client_email":"bot@example.com","private_key":"x","token_uri":"https://example/token"}')
    argv = [
        "play-publish",
        "--aab", str(aab),
        "--version-code", str(vc),
        "--build-commit", head,
        "--aapt2", "/bin/true",
        "--key", str(key),
        "--work-dir", str(work),
    ]
    if notes_file:
        argv += ["--notes-file", notes_file]
    if notes_base:
        argv += ["--notes-base", notes_base]
    if dry_run:
        argv += ["--dry-run"]
    return argv


def test_no_auth_before_notes_and_tag_move(pp):
    """Notes (and a missing play tag) are resolved before token() or any Play HTTP.

    The play tag moves only after a successful (non-dry-run) Play edit commit.
    """
    repo = git_repo("auth-order")
    root = sha(repo)
    (repo / "f").write_text("b\n")
    run(["git", "add", "f"], repo)
    run(["git", "commit", "-m", "feature"], repo)
    head = sha(repo)
    work = SCRATCH / "auth-order-work"
    if work.exists():
        shutil.rmtree(work)
    work.mkdir()
    notes = work / "notes.txt"
    notes.write_text("finalized notes\n")

    calls = []

    def fake_badging(aab_path, aapt2):
        calls.append("badging")
        return "com.example.app", 36, "v1.0"

    def fake_get_notes(base, notes_file):
        calls.append("get_notes")
        return "finalized notes"

    def fake_token(key_path):
        calls.append("token")
        return "ACCESS", "bot@example.com"

    def fake_http(method, url, body=None, ctype="application/json", auth=True, length=None, timeout=120):
        short = url.split("?")[0]
        calls.append("%s %s" % (method, short))
        if method == "POST" and short.endswith("/edits"):
            return {"id": "edit1"}
        if method == "GET" and short.endswith("/tracks"):
            return {"tracks": [{
                "track": "internal",
                "releases": [{"name": "35 (v0.9 @%s)" % root[:12], "versionCodes": ["35"], "status": "completed"}],
            }]}
        if method == "GET" and short.endswith("/bundles"):
            return {"bundles": [{"versionCode": 35}]}
        if method == "GET" and "/tracks/" in short:
            # verify()
            return {"releases": [{"status": "completed", "versionCodes": ["36"]}]}
        if method == "POST" and short.endswith("/bundles"):
            return {"versionCode": 36}
        if method == "PUT":
            return {}
        if method == "POST" and ":commit" in short:
            calls.append("commit")
            return {}
        if method == "DELETE":
            return {}
        raise AssertionError("unexpected HTTP %s %s" % (method, short))

    def fake_verify(pkg, track, vc):
        calls.append("verify:%s" % track)

    old_cwd = os.getcwd()
    old_argv = sys.argv
    saved = (pp.badging, pp.token, pp.http, pp.get_notes, pp.verify)
    os.chdir(repo)
    try:
        pp.badging = fake_badging
        pp.token = fake_token
        pp.http = fake_http
        pp.get_notes = fake_get_notes
        pp.verify = fake_verify

        # Missing play tag, no -B/-N: die before token() or HTTP.
        calls.clear()
        sys.argv = _main_argv(repo, work, dry_run=True)
        rc = die_caught(pp.main)
        check("missing play tag: main exits 1", rc == 1)
        check("missing play tag: no token()", "token" not in calls, detail="calls=%r" % calls)
        check("missing play tag: no Play HTTP",
              not any(c.startswith(("GET ", "POST ", "PUT ", "DELETE ")) for c in calls),
              detail="calls=%r" % calls)
        check("missing play tag: no play tag created", pp.play_tag_commit("play") is None)

        # Dry-run with --notes-file: get_notes then token then HTTP; tag not moved.
        calls.clear()
        sys.argv = _main_argv(repo, work, notes_file=str(notes), dry_run=True)
        rc = die_caught(pp.main)
        # main returns 0, die_caught returns None on success
        check("dry-run with notes-file returns 0", rc is None)
        check("dry-run: get_notes before token",
              "get_notes" in calls and "token" in calls and calls.index("get_notes") < calls.index("token"),
              detail="calls=%r" % calls)
        http_idxs = [i for i, c in enumerate(calls) if c.startswith(("GET ", "POST ", "PUT ", "DELETE "))]
        check("dry-run: token before any Play HTTP",
              http_idxs and calls.index("token") < http_idxs[0],
              detail="calls=%r" % calls)
        check("dry-run does not move the play tag", pp.play_tag_commit("play") is None)
        check("dry-run has no upload commit", "commit" not in calls)

        # Successful upload: play tag moves to HEAD; still notes before token.
        calls.clear()
        sys.argv = _main_argv(repo, work, notes_file=str(notes), dry_run=False)
        rc = die_caught(pp.main)
        check("upload main returns 0", rc is None)
        check("upload: get_notes before token",
              "get_notes" in calls and "token" in calls and calls.index("get_notes") < calls.index("token"),
              detail="calls=%r" % calls)
        check("upload moved play tag to the build commit", pp.play_tag_commit("play") == head)
        check("upload called Play commit then verify",
              "commit" in calls and "verify:internal" in calls and "verify:alpha" in calls
              and calls.index("commit") < calls.index("verify:internal"),
              detail="calls=%r" % calls)

        # Dry-run after the tag exists must not move it to a different commit.
        # (HEAD is already the tag; move would be a no-op. Force the tag back to root first.)
        run(["git", "tag", "-f", "play", root], repo)
        calls.clear()
        sys.argv = _main_argv(repo, work, notes_file=str(notes), dry_run=True)
        rc = die_caught(pp.main)
        check("second dry-run returns 0", rc is None)
        check("dry-run leaves an existing play tag unmoved", pp.play_tag_commit("play") == root)
    finally:
        sys.argv = old_argv
        pp.badging, pp.token, pp.http, pp.get_notes, pp.verify = saved
        os.chdir(old_cwd)



def test_max_version_code_math(pp):
    check("empty Play is 0", pp.max_version_code([], []) == 0)
    tracks = [
        {"track": "internal", "releases": [{"versionCodes": ["10", "12"], "name": "a"}]},
        {"track": "alpha", "releases": [{"versionCodes": ["11"], "name": "b"}]},
    ]
    check("max from tracks", pp.max_version_code(tracks, []) == 12)
    bundles = [{"versionCode": 15}, {"versionCode": "9"}]
    check("bundle higher than tracks wins", pp.max_version_code(tracks, bundles) == 15)
    check("tracks higher than bundles wins", pp.max_version_code(tracks, [{"versionCode": 8}]) == 12)
    check("bundles only", pp.max_version_code([], [{"versionCode": 3}]) == 3)
    check("non-integer track versionCode dies",
          die_caught(pp.max_version_code, [{"track": "alpha", "releases": [{"versionCodes": ["nope"]}]}], []) == 1)
    check("missing bundle versionCode dies",
          die_caught(pp.max_version_code, [], [{}]) == 1)
    check("negative versionCode dies",
          die_caught(pp.max_version_code, [], [{"versionCode": -1}]) == 1)


def test_max_version_code_query_main(pp):
    """--max-version-code uses a short-lived edit and prints only 'max-version-code N' on stdout."""
    work = SCRATCH / "max-vc-work"
    if work.exists():
        shutil.rmtree(work)
    work.mkdir()
    key = work / "sa.json"
    key.write_text('{"client_email":"bot@example.com","private_key":"x","token_uri":"https://example/token"}')
    calls = []

    def fake_token(key_path):
        calls.append("token")
        return "ACCESS", "bot@example.com"

    def fake_http(method, url, body=None, ctype="application/json", auth=True, length=None, timeout=120):
        short = url.split("?")[0]
        calls.append("%s %s" % (method, short))
        if method == "POST" and short.endswith("/edits"):
            return {"id": "editQ"}
        if method == "GET" and short.endswith("/tracks"):
            return {"tracks": [{
                "track": "alpha",
                "releases": [{"name": "20 (v1 @deadbeefdead)", "versionCodes": ["20"], "status": "completed"}],
            }]}
        if method == "GET" and short.endswith("/bundles"):
            return {"bundles": [{"versionCode": 22}]}
        if method == "DELETE":
            return {}
        raise AssertionError("unexpected HTTP %s %s" % (method, short))

    old_argv = sys.argv
    saved = (pp.token, pp.http)
    # capture stdout
    import io, contextlib
    out, err = io.StringIO(), io.StringIO()
    try:
        pp.token = fake_token
        pp.http = fake_http
        sys.argv = [
            "play-publish", "--max-version-code",
            "--key", str(key), "--package", "com.example.app",
        ]
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            rc = die_caught(pp.main)
        check("query main returns 0", rc is None)
        check("query stdout is only max-version-code 22 (bundles win)",
              out.getvalue() == "max-version-code 22\n",
              detail="stdout=%r" % out.getvalue())
        check("query created then deleted an edit, no upload",
              any(c.startswith("POST ") and c.endswith("/edits") for c in calls)
              and any(c.startswith("DELETE ") for c in calls)
              and "commit" not in calls
              and not any("/bundles" in c and c.startswith("POST ") for c in calls),
              detail="calls=%r" % calls)
        check("query used token then HTTP",
              "token" in calls and calls.index("token") < next(i for i, c in enumerate(calls) if c.startswith(("GET ", "POST "))),
              detail="calls=%r" % calls)
        check("query named the service account on stderr",
              "bot@example.com" in err.getvalue())
    finally:
        sys.argv = old_argv
        pp.token, pp.http = saved

    # Missing package and aab: die, no token
    calls.clear()
    out, err = io.StringIO(), io.StringIO()
    sys.argv = ["play-publish", "--max-version-code", "--key", str(key)]
    try:
        pp.token = fake_token
        pp.http = fake_http
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            rc = die_caught(pp.main)
        check("query without package or aab exits 1", rc == 1)
        check("query without package or aab does not call token", "token" not in calls)
        check("query without package or aab says so",
              "needs --package or --aab" in err.getvalue())
    finally:
        sys.argv = old_argv
        pp.token, pp.http = saved


def test_select_play_print_commit():
    """android-build-info select play prints the stamped commit (unit-level via source)."""
    text = (ROOT / "build-examples/android-gradle/android-build-info").read_text()
    check("select_play prints commit field",
          'print("bundle %s %d %s" % (s["aab"], s["version_code"], s["commit"]))' in text)
    dep = (ROOT / "build-examples/android-gradle/deploy").read_text()
    check("deploy passes --build-commit", "--build-commit" in dep and "PLAY_COMMIT" in dep)



def extract_bash_function(src: Path, name: str) -> str:
    """Return the named function body from a bash script, including the header line."""
    lines = src.read_text().splitlines(keepends=True)
    start = None
    header = name + "() {"
    for i, line in enumerate(lines):
        if line.startswith(header) or line.startswith(name + "(){"):
            start = i
            break
    if start is None:
        raise AssertionError("function %s not found in %s" % (name, src))
    depth = 0
    out = []
    for line in lines[start:]:
        out.append(line)
        depth += line.count("{") - line.count("}")
        if depth == 0:
            break
    if depth != 0:
        raise AssertionError("unbalanced braces extracting %s from %s" % (name, src))
    return "".join(out)


def test_build_app_play_query_before_reexec():
    ba = (ROOT / "build-examples/android-gradle/build_app").read_text()
    exec_at = ba.find('exec sudo -n -u "$CODER_USER"')
    check("build_app has the coder_user re-exec", exec_at > 0)
    check(
        "build_app decides whether play is selected before re-exec",
        0 < ba.find("if _ba_play_will_run") < exec_at,
    )
    check(
        "build_app defines query_play_upstream_version_code before re-exec",
        0 < ba.find("query_play_upstream_version_code()") < exec_at,
    )
    check(
        "build_app queries Play before re-exec when the invoker is not coder_user",
        0 < ba.find("query_play_upstream_version_code") < exec_at
        and ba.find("query_play_upstream_version_code\n") < exec_at,
    )
    check(
        "build_app passes BUILD_APP_PLAY_UPSTREAM_VERSION_CODE through the re-exec env",
        "BUILD_APP_PLAY_UPSTREAM_VERSION_CODE=" in ba[exec_at:exec_at + 600],
    )
    check(
        "build_app child validates the passed versionCode as an integer",
        "accept_play_upstream_version_code" in ba
        and "BUILD_APP_PLAY_UPSTREAM_VERSION_CODE is missing or not an integer" in ba,
    )
    check(
        "build_app child must not read the service-account JSON",
        "must not read play_service_account_json" in ba
        and 'if [ -z "${UPSTREAM_VERSION_CODE:-}" ]' in ba,
    )
    # The SA-json readability check sits inside the "upstream not yet known" gate,
    # so coder_user does not open the key after a successful pre-re-exec query.
    sa_check = ba.find("play_service_account_json=$PLAY_SA_JSON is missing or not readable")
    gate = ba.find('if [ -z "${UPSTREAM_VERSION_CODE:-}" ]; then')
    check(
        "SA-json readability check is gated on a missing upstream versionCode",
        gate > 0 and sa_check > gate,
    )
    check(
        "direct run as coder_user tells you to run as primary_user",
        "Run ./build_app as $PRIMARY_USER" in ba
        and "is not readable by $CODER_USER" in ba,
    )
    check(
        "build_app still does not bump from the local file alone",
        "NEW_VERSION_CODE=$((OLD_VERSION_CODE + 1))" not in ba,
    )


def test_play_will_run_selection():
    src = extract_bash_function(ROOT / "build-examples/android-gradle/build_app", "_ba_play_will_run")
    cases = [
        ("false", [], 0, "no flags, multi-user: play is selected"),
        ("true", [], 1, "no flags, single-user: play is not selected"),
        ("false", ["--standard"], 1, "--standard only: play is not selected"),
        ("false", ["--play"], 0, "--play: play is selected"),
        ("false", ["-p"], 0, "-p: play is selected"),
        ("false", ["--bundle"], 0, "--bundle: play is selected"),
        ("false", ["--standard", "--play"], 0, "--standard --play: play is selected"),
        ("false", ["--test"], 1, "--test only: play is not selected"),
        ("false", ["--release-tag", "v1.0.0"], 0, "--release-tag alone does not suppress default play"),
        ("true", ["--play"], 0, "single-user --play: play is selected"),
        ("false", ["--standard", "--test", "--play"], 0, "all three flags: play is selected"),
    ]
    script = src + "\nSINGLE_USER=$1; shift\n_ba_play_will_run \"$@\"\n"
    for single, args, expect, name in cases:
        p = run_bash_script(script, [single] + args)
        check(name, p.returncode == expect, "rc=%s expected %s stderr=%s" % (p.returncode, expect, p.stderr.strip()))


def test_accept_upstream_version_code():
    src = extract_bash_function(
        ROOT / "build-examples/android-gradle/build_app", "accept_play_upstream_version_code"
    )
    script = (
        "PRIMARY_USER=dlang\nCODER_USER=ai-coder\n"
        + src
        + "\naccept_play_upstream_version_code \"$1\"\n"
        + "printf 'GOT %s\\n' \"$UPSTREAM_VERSION_CODE\"\n"
    )
    ok = run_bash_script(script, ["54"])
    check("accept_play_upstream_version_code accepts an integer",
          ok.returncode == 0 and "GOT 54" in ok.stdout, ok.stdout + ok.stderr)
    for bad, label in [("", "missing"), ("12.5", "non-integer"), ("-1", "negative"), ("abc", "text")]:
        p = run_bash_script(script, [bad])
        check(
            "accept_play_upstream_version_code rejects %s" % label,
            p.returncode == 1
            and "missing or not an integer" in p.stderr
            and "must not read play_service_account_json" in p.stderr,
            "rc=%s stderr=%s" % (p.returncode, p.stderr),
        )


def test_moving_tag_name_and_get_builds_tag():
    ba = ROOT / "build-examples/android-gradle/build_app"
    dep = ROOT / "build-examples/android-gradle/deploy"
    ba_fn = extract_bash_function(ba, "moving_tag_name")
    dep_fn = extract_bash_function(dep, "moving_tag_name")
    # Same logic in both scripts (comments may differ; compare the body after the first '{').
    def body(s):
        return s[s.find("{") :]
    check("build_app and deploy moving_tag_name bodies match", body(ba_fn) == body(dep_fn))
    ba_src = (ROOT / "build-examples/android-gradle/build_app").read_text()
    dep_src = (ROOT / "build-examples/android-gradle/deploy").read_text()
    gbt_src = (ROOT / "orch/get-builds-tag.sh").read_text()
    check("build_app no longer interpolates CURRENT_BRANCH/builds", "${CURRENT_BRANCH}/builds" not in ba_src)
    check("deploy no longer interpolates CURRENT_BRANCH into the deployed tag",
          "${CURRENT_BRANCH}/$TAG_BASE" not in dep_src and "${CURRENT_BRANCH}/deployed" not in dep_src)
    check("get-builds-tag.sh refuses a detached checkout",
          'if [ -z "$BRANCH" ] || [ "$BRANCH" = HEAD ]; then' in gbt_src)
    check("play-publish already refuses detached HEAD for the play tag",
          'this checkout is detached' in (ROOT / "build-examples/android-gradle/play-publish").read_text())

    repo = git_repo("moving-tag")
    script = ba_fn + "\nmoving_tag_name \"$1\"\n"
    p = run_bash_script(script, ["builds"], cwd=repo)
    check("moving_tag_name on master is 'builds'",
          p.returncode == 0 and p.stdout.strip() == "builds", p.stdout + p.stderr)
    p = run_bash_script(script, ["deployed"], cwd=repo)
    check("moving_tag_name on master is 'deployed'",
          p.returncode == 0 and p.stdout.strip() == "deployed", p.stdout + p.stderr)
    run(["git", "checkout", "-b", "feature-x"], repo)
    p = run_bash_script(script, ["builds"], cwd=repo)
    check("moving_tag_name on a branch is '<branch>/builds'",
          p.returncode == 0 and p.stdout.strip() == "feature-x/builds", p.stdout + p.stderr)
    p = run_bash_script(script, ["deployed-test"], cwd=repo)
    check("moving_tag_name on a branch is '<branch>/deployed-test'",
          p.returncode == 0 and p.stdout.strip() == "feature-x/deployed-test", p.stdout + p.stderr)
    head = sha(repo)
    run(["git", "checkout", "--detach", "HEAD"], repo)
    p = run_bash_script(script, ["builds"], cwd=repo)
    check(
        "moving_tag_name refuses detached HEAD (would have been HEAD/builds)",
        p.returncode == 1
        and "detached" in p.stderr
        and "HEAD/builds" not in p.stdout
        and p.stdout.strip() == "",
        p.stdout + p.stderr,
    )
    # get-builds-tag.sh: on master, with a builds tag, prints 'builds'. Detached: error,
    # even if a leftover HEAD/builds tag exists.
    run(["git", "checkout", "master"], repo)
    run(["git", "tag", "builds", head], repo)
    run(["git", "tag", "HEAD/builds", head], repo)
    gbt = str(ROOT / "orch/get-builds-tag.sh")
    p = run([gbt], repo, check_rc=False)
    check("get-builds-tag.sh on master prints 'builds'",
          p.returncode == 0 and p.stdout.strip() == "builds", p.stdout + p.stderr)
    run(["git", "checkout", "--detach", "HEAD"], repo)
    p = run([gbt], repo, check_rc=False)
    check(
        "get-builds-tag.sh refuses detached HEAD even if HEAD/builds exists",
        p.returncode == 1
        and "detached" in p.stderr
        and p.stdout.strip() == ""
        and "HEAD/builds" not in p.stdout,
        p.stdout + p.stderr,
    )


# Helpers used by the new tests; defined here so earlier tests keep using run() unchanged.
def run_bash_script(script, args, cwd=None):
    e = os.environ.copy()
    e["PYTHONDONTWRITEBYTECODE"] = "1"
    e["PYTHONPYCACHEPREFIX"] = str(SCRATCH / "pycache")
    return subprocess.run(
        ["bash", "-s", "--"] + list(args),
        input=script,
        cwd=cwd or ROOT,
        capture_output=True,
        text=True,
        env=e,
    )


def main():
    SCRATCH.mkdir(parents=True, exist_ok=True)
    (SCRATCH / "pycache").mkdir(exist_ok=True)
    pp = load_pp()
    test_format_and_parse(pp)
    test_git_resolution(pp)
    test_mocked_dry_run_notes_base(pp)
    test_main_does_not_shadow_token_helper(pp)
    # reload after main() stub test mutates module attrs
    pp = load_pp()
    test_play_tag_helpers(pp)
    test_no_auth_before_notes_and_tag_move(pp)
    # reload again after main() stubs
    pp = load_pp()
    test_max_version_code_math(pp)
    test_max_version_code_query_main(pp)
    test_select_play_print_commit()
    dep = (ROOT / "build-examples/android-gradle/deploy").read_text()
    check("deploy execs play-publish (tag move must live in play-publish)",
          'exec "$_DEPLOY_HERE/play-publish"' in dep)
    pp_src = (ROOT / "build-examples/android-gradle/play-publish").read_text()
    check("play-publish never pushes the play tag",
          "git push" not in pp_src and "move_play_tag(build_commit)" in pp_src)
    ba = (ROOT / "build-examples/android-gradle/build_app").read_text()
    check("build_app queries Play via play-publish --max-version-code",
          "--max-version-code" in ba and 'play-publish' in ba)
    check("build_app uses Play as versionCode truth (upstream + 1)",
          "UPSTREAM_VERSION_CODE" in ba and "NEW_VERSION_CODE=$((UPSTREAM_VERSION_CODE + 1))" in ba)
    check("build_app does not bump from the local file alone",
          "NEW_VERSION_CODE=$((OLD_VERSION_CODE + 1))" not in ba)
    check("build_app queries Play before the password prompts",
          ba.find("Querying Play for the highest versionCode") < ba.find("Upload keystore password"))
    test_build_app_play_query_before_reexec()
    test_play_will_run_selection()
    test_accept_upstream_version_code()
    test_moving_tag_name_and_get_builds_tag()
    print("----")
    print("%d passed, %d failed" % (PASS, FAIL))
    return 1 if FAIL else 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception:
        traceback.print_exc()
        sys.exit(2)
