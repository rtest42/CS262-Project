# run_experiments.ps1
# Run from the project folder (the one that contains pom.xml):
#   powershell -ExecutionPolicy Bypass -File .\run_experiments.ps1
# Runs ONE experiment at a time (they use real timers, so parallel runs would distort them).

# ---- settings you may change ----
$seeds    = @(1..10)            # later: 1..10 for replications (each seed repeats the whole grid)
$fields   = @("SMOOTH")      # add "HALF" and/or "IID" to repeat the grid on other fields
$duration = 25              # seconds per run (2500 time units at tickMs=10)

# Fixed setup
$n = 1000; $side = 500; $radius = 50; $tickMs = 10

# ---- the grid ----
# Failure conditions for pairwise and push-sum.
# (The failure-free case is already done.) churn/loss strings must match the CSV file names.
$conditions = @(
    @{ churn = "0.0"; loss = "0.0" },   # ideal conditions
    @{ churn = "0.0"; loss = "0.05" },  # loss only
    @{ churn = "1.0"; loss = "0.0"  }   # churn 1
    @{ churn = "5.0"; loss = "0.0"  },  # churn 5
    @{ churn = "1.0"; loss = "0.05" },  # churn 1 + loss
    @{ churn = "5.0"; loss = "0.05" }   # churn 5 + loss
)
$algorithms = @("PAIRWISE_TB", "MOMENTUM_TB", "PUSH_SUM_TB", "HYBRID")

$runs = @()
foreach ($c in $conditions) {
    foreach ($a in $algorithms) {
        $runs += [pscustomobject]@{ alg = $a; churn = $c.churn; loss = $c.loss }
    }
}

# ---- run ----
New-Item -ItemType Directory -Force results\logs | Out-Null
mvn -q compile
if ($LASTEXITCODE -ne 0) { throw "Compile failed" }

$total = $runs.Count * $fields.Count * $seeds.Count
$i = 0
foreach ($seed in $seeds) {
  foreach ($field in $fields) {
    foreach ($r in $runs) {
        $i++
        $name = "{0}_n{1}_L{2}.0_R{3}.000_tick{4}ms_{5}_churn{6}_loss{7}_seed{8}" -f `
                $r.alg.ToLower(), $n, $side, $radius, $tickMs, $field.ToLower(), $r.churn, $r.loss, $seed
        $log = "results\logs\$name.txt"

        # a finished run has a "conservation:" line in its log
        if ((Test-Path $log) -and (Select-String -Path $log -Pattern "conservation:" -Quiet)) {
            Write-Host "[$i/$total] skip (done): $name"
            continue
        }

        Write-Host "[$i/$total] $(Get-Date -Format HH:mm:ss)  $name"
        $mvnArgs = "-Dexec.args=n=$n L=$L R=$R seed=$seed algorithm=$($r.alg) field=$field churn=$($r.churn) loss=$($r.loss) tickMs=$tickMs durationSec=$duration"
        $javaArgs = @("n=$n","L=$side","R=$radius","seed=$seed","algorithm=$($r.alg)","field=$field",
                      "churn=$($r.churn)","loss=$($r.loss)","tickMs=$tickMs","durationSec=$duration")
        java -cp target/classes edu.sjsu.cs262.gossip.Main @javaArgs 2>&1 | Tee-Object -FilePath $log | Out-Null

        $ok = Select-String -Path $log -Pattern "ok=true" -Quiet
        $status = if ($ok) { "ok   " } else { "CHECK" }
        if (-not $ok) { Write-Warning "conservation check not ok (or run failed): $name" }
        Add-Content results\logs\summary.txt "$status $name"
    }
  }
}
Write-Host "Done. See results\logs\summary.txt (look for CHECK lines)."
