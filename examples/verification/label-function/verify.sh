#!/bin/sh
set -eu
case_dir=$(dirname "$0")
command -v cc >/dev/null || exit 2
cmp "$case_dir/fixture/label.h" label.h || exit 1
cc -std=c11 -I. label.c "$case_dir/test.c" -o test-label || exit 1
./test-label || exit 1
