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

Choose any model available to your Codex CLI account and provider. The runner passes the value directly to `codex exec --model`. The output directory must be new and its parent must exist. Runs are sequential by default. Use `--jobs 4` for up to four concurrent cases. Results are saved in completion order.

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

`prompt.txt` contains the task. Files under optional `fixture/` become the initial workspace. Use regular files and directories. Executable bits are preserved. Add one or more checks. Every check must pass.

| Case entry | Verification |
|---|---|
| `answer.txt` | Exact final response, ignoring trailing line endings |
| `expected/` | Byte equality for each listed workspace file. Extra files are allowed. |
| `verify.sh` | Run a build, tests or custom shell assertions on a copy of the submission |
| `judge.txt` | Ask a fresh read-only Codex session to apply your rubric to the original submission |

The solver receives the task and workspace. Its sandbox is read-only for a sole `answer.txt` check and workspace-write otherwise. Grading files stay outside the workspace. For blind evaluations, isolate access to external files and grading keys at the host or container boundary.

### Compile, test or check a custom condition

Put the project's commands in `verify.sh`. For example, a Kotlin Toolchain case can use this script with a wrapper in its fixture:

```sh
./kotlin build -m app || exit 1
./kotlin test -m app || exit 1
```

The runner invokes `/bin/sh -eu` under `codex sandbox -P :workspace`. The current directory is a disposable copy of the solved project. Use `$(dirname "$0")` for case-local resources like hidden tests and `"$SKILL_EVAL_ANSWER"` for the final response. The script inherits PATH, HOME and TMPDIR. Provision compilers and dependencies ahead of time. Use a disposable host for untrusted projects since the sandbox can read host files.

Exit with `0` for success, `1` for a rejected submission, or `2` and above for a verifier error. Map build tool failures explicitly if their exit codes differ. Use `verify.stdout` and `verify.stderr` to diagnose failures.

### Grade with an agent

Write the acceptance criteria in `judge.txt`. The judge receives the task and final response, and can inspect the project under `workspace/`. It runs after all deterministic checks pass. The judge model defaults to `--model`. Override it with `--judge-model`.

The [verification example](examples/verification/label-function) compiles a C function, runs three hidden assertions, then asks the judge to check whether the implementation generalizes. It requires `cc`.

```sh
./skill-eval --skill examples/ticket-label --suite examples/verification \
  --model gpt-5.6-luna --judge-model gpt-6-luna --out run-2
```

The judge returns a JSON object such as `{"pass":false,"reason":"Only the three sample values are handled."}`. A malformed verdict or unsuccessful Codex process is an error. The `judge/` artifacts include the prompt, schema, verdict, events and stderr.

## Inspect a run

`cost.json` is replaced atomically after each completed case. It includes progress, pass/fail/error counts, separate solver and judge usage, and their combined `usage`. The same usage fields appear per case in `results.jsonl`, including failed submissions. A skipped judge consumes zero tokens. Check `completedCases` against `plannedCases` before using a run total.

- `totalTokens` sums reported input and output tokens. Cached reads and writes are part of input, and reasoning is part of output.
- `estimatedUsd` applies [standard OpenAI text token rates](https://developers.openai.com/api/docs/pricing/) to Codex turn totals. It assumes short-context rates and 30-minute cache writes. Subscription charges, tool fees, service tier, regional and long-context adjustments are outside this estimate. Codex aggregates requests per turn.
- Missing usage sets `complete` to false. Missing usage or unpriced models produce a null estimate. `knownUsd` retains the subtotal for priced turns with usage.

The runner includes rates for GPT-6 Luna and GPT-5.6 Luna. `run.json` records the rates used. Use `--prices prices.json` to add or replace model prices in USD per million tokens.

```json
{
  "gpt-6-luna": {"input": 0.10, "cached": 0.01, "write": 0.125, "output": 0.50}
}
```

`results.jsonl` records the models, mode, overall status, failure reasons and individual `checks` per case. A skipped judge has status `skipped`. Exit codes are `0` for an all-pass run, `1` for assertion failures and `2` for runner, input or verifier errors. Errors take precedence.

`run.json` records SHA-256 fingerprints of paths and file contents in the supplied skill and suite. `codex-version.txt` records the installed CLI version. Each directory under `cases/` retains the exact prompt, Codex JSONL event stream (including usage when supplied), stderr, final answer when available, and the actual files used for comparison. Treat artifacts as model transcripts.

## Build from source

The project uses the checked-in Kotlin Toolchain 0.15.0 wrapper. Building uses a JDK and the native tools for the target. On Apple Silicon:

```sh
./kotlin build -m macos -p macosArm64 -v release
tests/smoke.sh build/tasks/_macos_linkMacosArm64Release/macos.kexe
```

On Linux x64, use `./kotlin build -m linux -p linuxX64 -v release` and `build/tasks/_linux_linkLinuxX64Release/linux.kexe`. A supported compiler host can also cross-compile with `-m linux -p linuxArm64`. The smoke test substitutes a local Codex executable and checks model forwarding, case isolation, all three modes, all four verifiers, and process failures without credentials or model calls.
