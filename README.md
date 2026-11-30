# Gossip-Based Randomized Consensus in Dynamic Networks

## Overview

A Java simulator that compares gossip averaging algorithms on a random geometric graph while nodes crash and join and messages are lost.

## What it does

Every node holds a reading. The goal is for every node to learn the network-wide average using only exchanges with neighbors. There are many nodes without a central controller, and the network is unreliable. The simulator runs one thread per node, injects churn and message loss, samples the network at fixed intervals, and writes one CSV per run.

## Algorithms

| Name (`algorithm=`) | Description | Source |
|---|---|---|
| `PAIRWISE` | A node picks a random neighbor and both set their values to the average. Implemented as a request/reply handshake with a timeout. | Boyd et al. |
| `PUSH_SUM` | Each node holds a sum `s` and weight `w`, keeps half and pushes half to a random neighbor. Estimate is `s/w`. | Kempe et al. |
| `PUSH_SUM_TB` | Push-sum with take-back: a share that was not delivered stays with the sender. | Kempe et al., failure model |
| `MOMENTUM` | Pairwise averaging with a momentum term `β`, an asynchronous adaptation that conserves the sum. This is **not** the protocol from the paper where every node updates at every step. | Inspired by Loizou and Richtárik |

## Requirements

- JDK 25
- Maven
- Python 3 with `pandas` and `matplotlib` (for plots)

## Build

```powershell
mvn clean compile
```

## Run one experiment

Arguments are `key=value` pairs. Run from the project root so `results/` is created there.

```powershell
java -cp target/classes edu.sjsu.cs262.gossip.Main n=1000 L=500 R=50 tickMs=50 algorithm=PUSH_SUM_TB field=SMOOTH churn=1.0 loss=0.05 durationSec=120 seed=42
```

| Key | Meaning |
|---|---|
| `n` | number of nodes |
| `L` | side of the square the nodes are placed in (`L`×`L` field)|
| `R` | two nodes are neighbors if they are within this distance |
| `tickMs` | mean time between a node's clock ticks (Poisson clock) |
| `algorithm` | one of the names in the table above |
| `field` | initial readings: `IID`, `SMOOTH` (gradient) or `HALF` (hot half, cold half) |
| `churn` | network-wide churn events per second (each is a crash or a join) |
| `loss` | probability that any single message is dropped |
| `durationSec` | length of the run |
| `seed` | master seed for positions, readings and per-node randomness |
| `sampleMs` | sampling interval of the monitor |

Defaults are in `ExperimentConfig.fromArgs`. Unknown keys are rejected.

## Run the experiment grid

For Windows:

```powershell
.\scripts\run_experiments.ps1
```

For MacOS/Linux:
```bash
chmod +x scripts/run_experiments.sh    # first time only
./scripts/run_experiments.sh
```

- Edit the settings at the top of the script (`seeds`, `fields`, `duration`, `conditions`, `algorithms`).
- Runs execute one at a time because they use real timers.
- A run is skipped if its log in `results\logs` already contains a `conservation:` line. Delete the log to force a rerun.
- `results\logs\summary.txt` lists each run as `ok` or `CHECK`.

## Output

- `results/*.csv`: one row per sample, with the column names in the header (time, messages sent, alive nodes, RMS error, maximum error, error against the survivors' mean, bias, total sum and total weight).
- `results/logs/*.txt`: console output of each run, including the final sample, traffic counters and the conservation check.
- Plots: [name the plotting script(s) you use and what they produce, for example `scripts/plot_results.py`].

## Project structure

```
src/main/java/edu/sjsu/cs262/gossip/
  Main.java                 parse arguments, run one experiment
  config/ExperimentConfig   all settings, validation and argument parsing
  topology/                 GraphBuilder (random geometric graph), GraphChecks (BFS connectivity, degree stats)
  data/TemperatureField     initial readings and the true mean
  node/                     GossipNode base class and the algorithm classes
  net/                      Message types and Network (loss, dead targets, message counting)
  churn/ChurnController     crashes and joins as a Poisson process
  metrics/                  Monitor (sampler thread) and CsvWriter
  sim/                      Experiment (one full run) and SimClock (exponential tick times)
scripts/                    experiment runner and plotting
results/                    CSV output
```

## Design notes

- Each node runs on its own virtual thread with an exponential clock, following the asynchronous model in Boyd et al.
- Nodes only talk through `Network`, which is the single place that applies loss, drops messages to dead nodes and counts traffic.
- Mass is the quantity an algorithm must preserve: the total of the values (pairwise, momentum) or the totals of `s` and `w` (push-sum). `Monitor` reports these totals as a conservation check.
- A crashed node takes its mass with it. Neighbors keep sending to it until they notice, 50 (default) mean ticks later.
- A joining node links to every alive node within `R` and brings a fresh reading, which changes the true average. This is why the monitor reports error against both the original mean and the survivors' mean.

## Limitations

- Results come from single seeds, mostly at n = 1000. Small differences between curves are not statistically established.
- Take-back assumes a sender instantly and reliably learns whether a message was delivered, as in Kempe's failure model. A real acknowledgment can be delayed or lost.
- Kempe's analysis does not cover crashes, only orderly departures, so the crash results are outside what the paper guarantees.
- In `PAIRWISE`, an unanswered request makes the initiator wait 2 mean ticks. 2 ticks may be short to the point where requests may be mistakenly identified as lost. `PariwiseNode.TIMEOUT_TICKS` may be increased. However, this lowers its message rate and slows convergence under loss, so part of its slowdown is a design choice of this implementation.
- `MOMENTUM` is an adaptation, not the paper's algorithm.

## References

1. S. Boyd, A. Ghosh, B. Prabhakar, D. Shah. *Randomized Gossip Algorithms.* IEEE Transactions on Information Theory 52(6), 2006.
2. D. Kempe, A. Dobra, J. Gehrke. *Gossip-Based Computation of Aggregate Information.* FOCS 2003.
3. A. Olshevsky, J. N. Tsitsiklis. *Convergence Speed in Distributed Consensus and Averaging.* SIAM Journal on Control and Optimization 48(1), 2009.
4. N. Loizou, P. Richtárik. *Accelerated Gossip via Stochastic Heavy Ball Method.*
5. O. E. Akgün, A. K. Dayı, S. Gil, A. Nedić. *Projected Push-Pull for Distributed Constrained Optimization over Time-Varying Directed Graphs.* arXiv:2310.06223, 2023.
