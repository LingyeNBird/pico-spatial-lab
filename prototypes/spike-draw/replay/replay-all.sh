#!/usr/bin/env bash
# Replay the 5 test shapes into the PICO Emulator with `pico-cli emulator input drag`.
# Usage: replay-all.sh [SOURCE=controller|eye_hand] [CX=0.42] [CY=0.50] [R=0.08] [PAUSE_S=1.5]
# Each shape is written as one stroke (press -> move -> release). Watch the in-app log panel,
# or `adb logcat -s SpikeDraw` for the "✔ 识别=..." lines.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
src=${1:-controller}; cx=${2:-0.42}; cy=${3:-0.50}; r=${4:-0.08}; pause=${5:-1.5}
out=$(mktemp -d)
hand_args=()
[ "$src" = controller ] && hand_args=(--hand right)
for shape in heng shu circle triangle z; do
  "$here/make-path.sh" "$shape" "$cx" "$cy" "$r" > "$out/$shape.json"
  echo "== $shape  ($out/$shape.json)"
  pico-cli emulator input drag "$out/$shape.json" --source "$src" "${hand_args[@]}" \
    --hold-before-ms 150 --hold-after-ms 150 --format json
  sleep "$pause"
done
echo "done. expected in-app results, in order: 横, 竖, 圆, 三角, Z字"
