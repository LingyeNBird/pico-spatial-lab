#!/usr/bin/env bash
# Generate a pico-cli drag path (normalized viewport coords, origin top-left, y down).
# Usage: make-path.sh <heng|shu|circle|triangle|z> [CX=0.42] [CY=0.50] [R=0.08] [DURATION_MS=900] [STEPS=36]
# Env ASPECT (default 1): viewport width/height; x radius is divided by it so shapes stay round on screen.
# Output: JSON array [{"x":..,"y":..,"atMs":..}, ...] on stdout.
set -euo pipefail
shape=${1:?shape: heng|shu|circle|triangle|z}
cx=${2:-0.42}; cy=${3:-0.50}; r=${4:-0.08}; dur=${5:-900}; steps=${6:-36}
case "$shape" in
  heng)     poly="-1 0 1 0" ;;
  shu)      poly="0 1 0 -1" ;;
  triangle) poly="0 1 -0.87 -0.5 0.87 -0.5 0 1" ;;
  z)        poly="-1 1 1 1 -1 -1 1 -1" ;;
  circle)   poly="circle" ;;
  *) echo "unknown shape: $shape" >&2; exit 1 ;;
esac
awk -v aspect="${ASPECT:-1}" -v poly="$poly" -v cx="$cx" -v cy="$cy" -v r="$r" -v dur="$dur" -v steps="$steps" 'BEGIN {
  pi = atan2(0, -1); n = 0
  if (poly == "circle") {
    # start at the top, counter-clockwise (as seen by the user, y up)
    for (i = 0; i <= steps; i++) { a = pi/2 + i/steps*2*pi; px[n] = cos(a); py[n] = sin(a); n++ }
  } else {
    m = split(poly, v, " "); k = m/2
    # total length, then sample "steps" points evenly along the polyline
    total = 0
    for (i = 1; i < k; i++) { dx = v[2*i+1]-v[2*i-1]; dy = v[2*i+2]-v[2*i]; seg[i] = sqrt(dx*dx+dy*dy); total += seg[i] }
    for (s = 0; s <= steps; s++) {
      d = s/steps*total; i = 1
      while (i < k-1 && d > seg[i]) { d -= seg[i]; i++ }
      t = (seg[i] > 0) ? d/seg[i] : 0; if (t > 1) t = 1
      px[n] = v[2*i-1] + (v[2*i+1]-v[2*i-1])*t
      py[n] = v[2*i]   + (v[2*i+2]-v[2*i])*t
      n++
    }
  }
  printf "["
  for (i = 0; i < n; i++) {
    # viewport y grows downwards -> flip
    printf "%s{\"x\":%.4f,\"y\":%.4f,\"atMs\":%d}", (i ? "," : ""), cx + px[i]*r/aspect, cy - py[i]*r, int(i/(n-1)*dur)
  }
  printf "]\n"
}'
