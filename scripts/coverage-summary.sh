#!/usr/bin/env bash
# Prints a Markdown table of JaCoCo coverage, one row per Maven module, from the CSV reports a coverage build leaves behind
# (./mvnw -Pcoverage verify). CI appends the output to the job summary. Usage:
#   scripts/coverage-summary.sh                # prints the table
#   scripts/coverage-summary.sh >> "$GITHUB_STEP_SUMMARY"
set -euo pipefail
cd "$(dirname "$0")/.."

echo "### Test coverage (JaCoCo)"
echo
echo "| Module | Lines | Branches |"
echo "|---|---|---|"

found=0
for csv in */target/site/jacoco/jacoco.csv; do
  [ -f "$csv" ] || continue
  found=1
  module="${csv%%/*}"
  # Columns: 6,7 = branch missed,covered; 8,9 = line missed,covered. The first row is the header.
  awk -F, -v module="$module" '
    NR > 1 { bm += $6; bc += $7; lm += $8; lc += $9 }
    END {
      lt = lm + lc; bt = bm + bc
      printf "| %s | %.1f%% (%d of %d) | %s |\n", module,
        (lt ? 100 * lc / lt : 0), lc, lt,
        (bt ? sprintf("%.1f%% (%d of %d)", 100 * bc / bt, bc, bt) : "n/a")
    }' "$csv"
done

if [ "$found" -eq 0 ]; then
  echo "| (no reports found: run the build with -Pcoverage) | | |"
fi
echo
echo "Coverage counts lines that tests ran, not lines whose behaviour was checked. The floor that fails the build is 80% of lines per module."
