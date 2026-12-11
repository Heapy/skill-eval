# skill-eval

Run the same small tasks against a skill with a model of your choice. Each case gets a fresh Codex CLI session and a temporary workspace. The runner is a Kotlin/Native executable. Runtime requirements are an authenticated `codex` on PATH and standard POSIX tools.

## Run the example

Download the archive for your machine from [releases](https://github.com/Heapy/skill-eval/releases). Each contains one executable named `skill-eval`. From this checkout on Apple Silicon:

```sh
gh release download --repo Heapy/skill-eval --pattern 'skill-eval-macos-arm64.tar.gz'
tar -xzf skill-eval-macos-arm64.tar.gz
./skill-eval --skill examples/ticket-label --suite examples/cases \
  --model gpt-5.6-luna --out run-1
```

Choose any model available to your Codex CLI account and provider. The runner passes the value directly to `codex exec --model`. The output directory must be new and its parent must exist. Runs are sequential.

## Compare skill variants

| Mode | Skill in the case workspace | Prompt Codex receives |
|---|---|---|
| `explicit` (default) | Full skill under `.agents/skills/` | Task with an instruction to use the skill |
| `discovery` | Same skill in the same location | Original task |
| `baseline` | Candidate skill omitted | Original task |

Keep the suite, model and Codex configuration fixed and use a separate output directory for each run. To compare natural discovery against baseline, use `--mode discovery` and `--mode baseline`. Use a clean Codex profile for controlled comparisons. User-installed skills and provider configuration are inherited. A passing discovery case records task success. Inspect its Codex events for evidence of a skill read.

## Write a case

A suite contains one directory per case. The directory name is its ID.

```text
cases/
  reply/
    prompt.txt
    answer.txt
  edit/
    prompt.txt
    fixture/number.txt
    expected/label.txt
```

- `prompt.txt` contains the user task. Files under optional `fixture/` become the initial workspace. Skill scripts and fixture executables retain their executable bits. Use regular files and directories.
- `answer.txt` checks the final response for exact text equality, ignoring trailing line endings.
- Each file in `expected/` checks the corresponding workspace file byte for byte. Extra workspace files are allowed. A case may use both forms of assertion.
- Only the fixture and selected skill are copied into the workspace. Codex runs with `read-only` for answer-only cases or `workspace-write` for file cases. For blind evaluations, isolate access to external files and grading keys at the host or container boundary.

## Inspect a run

`results.jsonl` contains one row per completed case, with its requested model, mode, status and failure reasons. Exit codes are `0` for an all-pass run, `1` for assertion failures and `2` for runner, input or Codex errors. Errors take precedence.

`run.json` records SHA-256 fingerprints of paths and file contents in the supplied skill and suite. `codex-version.txt` records the installed CLI version. Each directory under `cases/` retains the exact prompt, Codex JSONL event stream (including usage when supplied), stderr, final answer when available, and the actual files used for comparison. Treat artifacts as model transcripts.

## Build from source

The project uses the checked-in Kotlin Toolchain 0.15.0 wrapper. Building uses a JDK and the native tools for the target. On Apple Silicon:

```sh
./kotlin build -m macos -p macosArm64 -v release
tests/smoke.sh build/tasks/_macos_linkMacosArm64Release/macos.kexe
```

On Linux x64, use `./kotlin build -m linux -p linuxX64 -v release` and `build/tasks/_linux_linkLinuxX64Release/linux.kexe`. A supported compiler host can also cross-compile with `-m linux -p linuxArm64`. The smoke test substitutes a local Codex executable and checks model forwarding, case isolation, all three modes, both graders, and process failures without credentials or model calls.
