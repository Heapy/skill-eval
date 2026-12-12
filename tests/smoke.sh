#!/bin/sh
# Deterministic CLI integration test. The fake Codex exercises the process contract.
set -eu
binary=$(cd "$(dirname "$1")" && pwd)/$(basename "$1")
repo=$(cd "$(dirname "$0")/.." && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cd "$tmp"
mkdir bin
cp -R "$repo/examples" "suite's examples"
cat > bin/codex <<'FAKE'
#!/bin/sh
set -eu
mode='' model='' out='' schema=''
if [ "${1:-}" = --version ]; then echo 'codex-cli smoke'; exit 0; fi
if [ "${1:-}" = sandbox ]; then
  test "$2" = -P && test "$3" = :workspace && test "$4" = --
  shift 4
  test "${BROKEN_SANDBOX:-0}" = 0 || exit 1
  exec "$@"
fi
while [ "$#" -gt 0 ]; do
  case "$1" in
    --model) model=$2; shift 2 ;;
    --output-last-message) out=$2; shift 2 ;;
    --output-schema) schema=$2; shift 2 ;;
    --sandbox) mode=$2; shift 2 ;;
    *) shift ;;
  esac
done
prompt=$(cat)
if [ -n "$schema" ]; then
  test "$model" = "${JUDGE_MODEL:-offline-model}"
  test "$mode" = read-only
  test -s "$schema"
  test ! -e .agents
  test ! -e workspace/script-marker
  test -f workspace/label.txt
  printf '%s' "$prompt" | grep -q 'Secret rubric'
  printf '%s' "$prompt" | grep -q '"answer":"done'
  printf '%s' "$prompt" | grep -q 'Read the ticket number'
  printf '%s\n' "$VERDICT" >"$out"
  printf '%s\n' '{"type":"turn.completed","usage":{"input_tokens":100000,"cached_input_tokens":50000,"output_tokens":5000}}'
  exit 0
fi
test "$model" = "offline-model"
test ! -e judge.txt && test ! -e verify.sh
if printf '%s' "$prompt" | grep -q 'Secret rubric'; then exit 8; fi
if [ "${EXPECTED_MODE:-explicit}" = baseline ]; then
  test ! -e .agents
  printf 'no skill\n' >"$out"
  exit 0
fi
test -f .agents/skills/ticket-label/SKILL.md
case "$prompt" in
  *".agents/skills/"*) test "${EXPECTED_MODE:-explicit}" = explicit ;;
  *) test "$EXPECTED_MODE" = discovery ;;
esac
test ! -e answer.txt && test ! -e expected
test ! -e previous-case && touch previous-case
test "${CRASH:-0}" = 0 || exit 7
prefix=$(cat .agents/skills/ticket-label/routing.txt)
if [ -e number.txt ]; then
  test "$mode" = workspace-write
  printf '%s/%05d\n' "$prefix" "$(cat number.txt)" >label.txt
  printf 'done\n' >"$out"
else
  test "$mode" = read-only
  printf '%s/00083\n' "$prefix" >"$out"
fi
printf '%s\n' '{"type":"turn.completed","usage":{"input_tokens":1000000,"cached_input_tokens":200000,"cache_write_input_tokens":100000,"output_tokens":10000,"reasoning_output_tokens":4000}}'
FAKE
chmod +x bin/codex
export PATH="$tmp/bin:$PATH"
run() {
  dest=$1
  shift
  "$binary" --suite "suite's examples/cases" --skill "suite's examples/ticket-label" --model offline-model --out "$dest" "$@"
}
expect_exit() {
  expected=$1
  shift
  code=0
  "$@" || code=$?
  test "$code" = "$expected"
}
run pass
grep -q '"totalTokens":2020000' pass/cost.json
grep -q '"unpricedTurns":2,"estimatedUsd":null' pass/cost.json
test "$(wc -l < pass/results.jsonl | tr -d ' ')" = 2
grep -q '"model":"offline-model"' pass/results.jsonl
cmp "suite's examples/cases/edit/expected/label.txt" pass/cases/edit/actual/label.txt
test -s pass/cases/reply/events.jsonl
EXPECTED_MODE=discovery run discovery --mode discovery
export EXPECTED_MODE=baseline
expect_exit 1 run baseline --mode baseline
unset EXPECTED_MODE
expect_exit 2 run pass
case_dir="suite's examples/cases/edit"
printf 'Secret rubric\n' >"$case_dir/judge.txt"
export VERDICT='{"pass":true,"reason":"label correct"}'
export JUDGE_MODEL=independent-judge
printf 'done\n' >"$case_dir/answer.txt"
cat >"$case_dir/verify.sh" <<'SCRIPT'
test -z "${VERDICT:-}"
test "$(cat "$SKILL_EVAL_ANSWER")" = done
test "$(cat label.txt)" = NORTH-17/00391
touch script-marker
echo verified
SCRIPT
cat > prices.json <<'PRICES'
{
  "offline-model": {"input": 1, "cached": 0.1, "write": 1.25, "output": 5},
  "independent-judge": {"input": 2, "cached": 0.2, "write": 2.5, "output": 10}
}
PRICES
run combined --judge-model "$JUDGE_MODEL" --prices prices.json --jobs 2
grep -q '"totalTokens":2125000' combined/cost.json
grep -q '"estimatedUsd":1.95,' combined/cost.json
grep -q '"reasoningOutputTokens":8000' combined/cost.json
grep -q '"cachedInputTokens":450000' combined/cost.json
grep -q '"cacheWriteInputTokens":200000' combined/cost.json
grep -q verified combined/cases/edit/verify.stdout
grep -q independent-judge combined/run.json
grep -q '"agent":{"status":"pass"' combined/results.jsonl
unset JUDGE_MODEL
mv "$case_dir/expected" saved-files
mv "$case_dir/answer.txt" saved-answer
mv "$case_dir/verify.sh" saved-script
export VERDICT='{"pass":false,"reason":"wrong algorithm"}'
expect_exit 1 run rejected
grep -q 'wrong algorithm' rejected/results.jsonl
export VERDICT='{"pass":"true","reason":"string instead of boolean"}'
expect_exit 2 run malformed
test -s malformed/cases/edit/judge/answer.txt
printf 'exit 1\n' >"$case_dir/verify.sh"
expect_exit 1 run skipped
grep -q '"agent":{"status":"skipped"' skipped/results.jsonl
test ! -e skipped/cases/edit/judge
mv "$case_dir/judge.txt" saved-rubric
printf 'exit 2\n' >"$case_dir/verify.sh"
expect_exit 2 run verifier-error
mv saved-script "$case_dir/verify.sh"
run script-only
export BROKEN_SANDBOX=1
expect_exit 2 run sandbox-error
unset BROKEN_SANDBOX
mv "$case_dir/verify.sh" saved-script
mv saved-files "$case_dir/expected"
printf 'wrong\n' >"suite's examples/cases/reply/answer.txt"
printf 'wrong\n' >"suite's examples/cases/edit/expected/label.txt"
expect_exit 1 run fail
test "$(grep -c '"status":"fail"' fail/results.jsonl)" = 2
export CRASH=1
expect_exit 2 run crash
test "$(grep -c '"status":"error"' crash/results.jsonl)" = 2
grep -q '"complete":false' crash/cost.json
grep -q '"estimatedUsd":null' crash/cost.json
