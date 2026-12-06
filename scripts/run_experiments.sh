#!/usr/bin/env bash
# run_experiments.sh
# Run from the project folder (the one that contains pom.xml):
#   chmod +x scripts/run_experiments.sh     # first time only
#   ./scripts/run_experiments.sh
# Runs ONE experiment at a time (they use real timers, so parallel runs would distort them).
# Works with the bash 3.2 that ships with macOS.

set -u

# ---- settings you may change ----
seeds=(1..10)              # later: 1 2 3 ... 10 for replications (each seed repeats the whole grid)
fields=(SMOOTH)         # add HALF and/or IID to repeat the grid on other fields
duration=25            # seconds per run (2500 time units at tickMs=10)

# Fixed setup
n=1000; side=500; radius=50; tickMs=10

# ---- the grid ----
# Failure conditions, written as "churn:loss". The strings must match the CSV file names.
conditions=(
    "0.0:0.0"    # no churn, no loss
    "0.0:0.05"   # loss only
    "1.0:0.0"    # churn 1
    "5.0:0.0"    # churn 5
    "1.0:0.05"   # churn 1 + loss
    "5.0:0.05"   # churn 5 + loss
)
algorithms=(PAIRWISE MOMENTUM PUSH_SUM PUSH_SUM_TB)

# ---- run ----
[ -f pom.xml ] || { echo "Run this from the folder that contains pom.xml" >&2; exit 1; }

mkdir -p results/logs
mvn -q compile || { echo "Compile failed" >&2; exit 1; }

total=$(( ${#conditions[@]} * ${#algorithms[@]} * ${#fields[@]} * ${#seeds[@]} ))
i=0

for seed in "${seeds[@]}"; do
  for field in "${fields[@]}"; do
    for cond in "${conditions[@]}"; do
      churn=${cond%%:*}
      loss=${cond##*:}
      for alg in "${algorithms[@]}"; do
        i=$((i + 1))
        alg_lc=$(echo "$alg" | tr '[:upper:]' '[:lower:]')
        field_lc=$(echo "$field" | tr '[:upper:]' '[:lower:]')
        printf -v name "%s_n%s_L%s.0_R%s.000_tick%sms_%s_churn%s_loss%s_seed%s" \
               "$alg_lc" "$n" "$side" "$radius" "$tickMs" "$field_lc" "$churn" "$loss" "$seed"
        log="results/logs/$name.txt"

        # a finished run has a "conservation:" line in its log
        if [ -f "$log" ] && grep -q "conservation:" "$log"; then
            echo "[$i/$total] skip (done): $name"
            continue
        fi

        echo "[$i/$total] $(date +%H:%M:%S)  $name"
        java -cp target/classes edu.sjsu.cs262.gossip.Main \
             "n=$n" "L=$side" "R=$radius" "seed=$seed" "algorithm=$alg" "field=$field" \
             "churn=$churn" "loss=$loss" "tickMs=$tickMs" "durationSec=$duration" \
             2>&1 | tee "$log" > /dev/null

        if grep -q "ok=true" "$log"; then
            status="ok   "
        else
            status="CHECK"
            echo "WARNING: conservation check not ok (or run failed): $name" >&2
        fi
        echo "$status $name" >> results/logs/summary.txt
      done
    done
  done
done

echo "Done. See results/logs/summary.txt (look for CHECK lines)."
