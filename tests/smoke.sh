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
mode='' model='' out=''
if [ "${1:-}" = --version ]; then echo 'codex-cli smoke'; exit 0; fi
while [ "$#" -gt 0 ]; do
  case "$1" in
    --model) model=$2; shift 2 ;;
    --output-last-message) out=$2; shift 2 ;;
    --sandbox) mode=$2; shift 2 ;;
    *) shift ;;
  esac
done
test "$model" = "offline-model"
prompt=$(cat)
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
printf '%s\n' '{"type":"turn.completed"}'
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
test "$(wc -l < pass/results.jsonl | tr -d ' ')" = 2
grep -q '"model":"offline-model"' pass/results.jsonl
cmp "suite's examples/cases/edit/expected/label.txt" pass/cases/edit/actual/label.txt
test -s pass/cases/reply/events.jsonl
EXPECTED_MODE=discovery run discovery --mode discovery
export EXPECTED_MODE=baseline
expect_exit 1 run baseline --mode baseline
unset EXPECTED_MODE
expect_exit 2 run pass
printf 'wrong\n' >"suite's examples/cases/reply/answer.txt"
printf 'wrong\n' >"suite's examples/cases/edit/expected/label.txt"
expect_exit 1 run fail
test "$(grep -c '"status":"fail"' fail/results.jsonl)" = 2
export CRASH=1
expect_exit 2 run crash
test "$(grep -c '"status":"error"' crash/results.jsonl)" = 2
