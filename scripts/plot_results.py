"""Plot and summarize Monitor CSVs. Makes several figures, not one.

Run from the project folder (the one containing results/):

    python scripts/plot_results.py                       # every n=1000 CSV in results/
    python scripts/plot_results.py --field SMOOTH        # only one starting-temperature field
    python scripts/plot_results.py --only summary        # only the bar charts + summary table
    python scripts/plot_results.py results/a.csv results/b.csv --show

Outputs (in results/plots/):
    compare_<field>_churn<c>_loss<l>.png   one figure per condition: algorithms overlaid (error, bias, ...)
    summary_<field>.png                    bars across conditions: speed, bias, messages, error floor
    summary.csv                            one row per run (time to 10%/1%/0.1% error, final bias, ...)

Run settings (algorithm, field, churn, loss, seed) are read from the CSV file names.
If you run several seeds, lines are drawn per seed, and bars show the mean with a standard-deviation bar.

Needs: pip install pandas matplotlib
"""
import argparse
import glob
import re
from pathlib import Path
from functools import lru_cache
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd

NAME = re.compile(
    r"^(?P<algo>push_sum_tb|pairwise_tb|momentum_tb|push_sum|pairwise|momentum|hybrid)_n(?P<n>\d+)"
    r"(?:_L[\d._]+?_R[\d._]+?_tick\d+ms)?"
    r"_(?P<field>iid|smooth|half)"
    r"_churn(?P<churn>\d+[._]\d+)_loss(?P<loss>\d+[._]\d+)_seed(?P<seed>\d+)$")

COLORS = {"push_sum": "#1f7a7a", "push_sum_tb": "#3b82c4", "pairwise": "#d9672a", "pairwise_tb": "#e8a06b",
          "momentum": "#7a5fb0", "momentum_tb": "#a58fd0", "hybrid": "#4c9f50"}
LABELS = {"push_sum": "Push-sum", "push_sum_tb": "Push-sum + take-back", "pairwise": "Pairwise", "pairwise_tb": "Pairwise + recovery",
          "momentum": "Momentum", "momentum_tb": "Momentum + recovery", "hybrid": "Hybrid"}
OLD_TICK_SEC = 0.05   # used only if an old CSV has no tUnits column


def parse(path):
    m = NAME.match(Path(path).stem)
    if not m:
        return None
    d = m.groupdict()
    return dict(algo=d["algo"], n=int(d["n"]), field=d["field"],
                churn=float(d["churn"].replace("_", ".")), loss=float(d["loss"].replace("_", ".")),
                seed=int(d["seed"]))


def cond_label(churn, loss):
    parts = []
    if churn:
        parts.append(f"churn {churn:g}")
    if loss:
        parts.append(f"loss {loss * 100:g}%")
    return " + ".join(parts) or "no failures"


def load_runs(files, n, field, algo):
    runs, skipped = [], []
    for f in files:
        meta = parse(f)
        if meta is None:
            skipped.append(f)
            continue
        if (n and meta["n"] != n) or (field and meta["field"] != field.lower()) \
                or (algo and meta["algo"] != algo.lower()):
            continue
        df = pd.read_csv(f).replace([np.inf, -np.inf], np.nan)
        if "tUnits" not in df:
            df["tUnits"] = df["tSec"] / OLD_TICK_SEC
        df["msgs"] = df["messages"] / meta["n"]          # messages per sensor
        runs.append({**meta, "cond": cond_label(meta["churn"], meta["loss"]), "df": df, "path": f})
    for f in skipped:
        print(f"skipped (name not recognized): {f}")
    return runs


def time_to(df, frac):
    rel = df["rmsError"] / df["rmsError"].iloc[0]
    hit = df.loc[rel <= frac, "tUnits"]
    return hit.iloc[0] if len(hit) else np.nan

def msgs_at(df, frac):
    """Messages per sensor (starting count) sent up to the first time the error is at or below frac of its start."""
    rel = df["rmsError"] / df["rmsError"].iloc[0]
    hit = df.loc[rel <= frac, "msgs"]
    return hit.iloc[0] if len(hit) else np.nan


def summarize(runs):
    rows = []
    for r in runs:
        df, last = r["df"], r["df"].iloc[-1]
        gamma, r2 = fit_rate(df)
        dur = df["tUnits"].iloc[-1] - df["tUnits"].iloc[0]
        rows.append(dict(
            algo=r["algo"], field=r["field"], churn=r["churn"], loss=r["loss"], seed=r["seed"], cond=r["cond"],
            t_1e1=time_to(df, 1e-1), t_1e2=time_to(df, 1e-2), t_1e3=time_to(df, 1e-3),
            m_1e2=msgs_at(df, 1e-2), m_1e3=msgs_at(df, 1e-3),
            final_rms=last["rmsError"], final_rms_surv=last["rmsErrorSurvivors"],
            final_bias=last["bias"], final_bias_surv=last["biasSurvivors"] if "biasSurvivors" in df else np.nan,
            msgs_per_node_unit=(df["msgs"].iloc[-1] - df["msgs"].iloc[0]) / dur if dur > 0 else np.nan,
            min_alive=df["alive"].min(),
            max_components=df["components"].max() if "components" in df else np.nan,
            duration_units=dur, decay_rate=gamma, decay_r2=r2,))
    return pd.DataFrame(rows)


# ---------- figure type 1: algorithms overlaid, one figure per condition ----------

PANELS = [
    ("tUnits", "rmsError", True, "Error vs time", "time (units of mean tick)", "RMS error (°C)"),
    ("msgs", "rmsError", True, "Error vs messages", "messages per sensor", "RMS error (°C)"),
    ("tUnits", "bias", False, "Bias vs time", "time (units of mean tick)", "mean estimate − original mean (°C)"),
    ("tUnits", "rmsErrorSurvivors", True, "Error vs the survivors' mean", "time (units of mean tick)", "RMS error (°C)"),
]

@lru_cache(maxsize=None)
def spectral_rates(n, R, seed):
    """Predicted decay rates (per time unit) for the starting graph, or None if the graph file is missing."""
    f = Path("results/graphs") / f"n{n}_R{float(R)}_seed{seed}.csv"
    if not f.exists():
        print(f"no graph file for the theory lines: {f}")
        return None
    e = pd.read_csv(f).to_numpy()
    m = int(e.max()) + 1
    A = np.zeros((m, m))
    A[e[:, 0], e[:, 1]] = 1
    A[e[:, 1], e[:, 0]] = 1
    deg = A.sum(axis=1)
    P = A / deg[:, None]
    S = P + P.T
    W = np.eye(m) - np.diag(S.sum(axis=1)) / (2 * m) + S / (2 * m)       # Boyd's W
    lam2_W = np.sort(np.linalg.eigvalsh(W))[-2]
    lam2_P = np.sort(np.linalg.eigvalsh(A / np.sqrt(np.outer(deg, deg))))[-2]   # same eigenvalues as P
    return {"pairwise": -m * np.log(lam2_W), "push_sum": (1 - lam2_P) / 2}


THEORY = {"pairwise": (2.0, "Pairwise theory"), "push_sum": (1.0, "Push-sum theory")}   # (messages per node per time unit, label)


def draw_theory(ax, group, xc, R):
    """Dashed lines e0 * exp(-gamma * x / k), averaged over seeds like the data."""
    x = np.linspace(0, 2400, 400)
    for algo, (rate, label) in THEORY.items():
        curves = []
        for s in sorted({r["seed"] for r in group}):
            sp = spectral_rates(group[0]["n"], R, s)
            runs_s = [r for r in group if r["seed"] == s]
            if sp is None or not runs_s:
                continue
            e0 = runs_s[0]["df"]["rmsError"].iloc[0]
            k = 1.0 if xc == "tUnits" else rate          # convert time to messages
            curves.append(e0 * np.exp(-sp[algo] * x / k))
        if curves:
            ax.plot(x, np.mean(curves, axis=0), "-.", color=COLORS[algo], linewidth=1.5, label=label)


def plot_group(group, out_dir, R=None):
    first = group[0]
    fig, axes = plt.subplots(2, 2, figsize=(13, 9))

    for ax, (xc, yc, logy, title, xl, yl) in zip(axes.flat, PANELS):

        # Group runs by algorithm
        algos = sorted({r["algo"] for r in group})

        for algo in algos:
            algo_runs = [r for r in group if r["algo"] == algo]
            # Use the first run's x-axis as the reference.
            # Interpolate all other seeds onto this common grid.
            reference_x = algo_runs[0]["df"][xc].to_numpy()

            seed_values = []

            for r in algo_runs:
                df = r["df"]
                x = df[xc].to_numpy()
                y = df[yc].to_numpy()

                # Interpolate onto the reference time/message grid
                valid = np.isfinite(x) & np.isfinite(y)
                if valid.sum() < 2:
                    continue

                interpolated = np.interp(
                    reference_x,
                    x[valid],
                    y[valid],
                    left=np.nan,
                    right=np.nan
                )

                # Don't extrapolate beyond the run's actual range
                interpolated[reference_x > x[valid].max()] = np.nan
                interpolated[reference_x < x[valid].min()] = np.nan

                seed_values.append(interpolated)

            if not seed_values:
                continue

            values = np.array(seed_values)

            # Calculate mean and standard deviation across seeds
            mean = np.nanmean(values, axis=0)
            std = np.nanstd(values, axis=0)

            # Plot mean
            if logy:
                mean_plot = np.where(mean > 0, mean, np.nan)
                lower = np.where(mean - std > 0, mean - std, np.nan)
                upper = mean + std
            else:
                mean_plot = mean
                lower = mean - std
                upper = mean + std

            label = LABELS[algo]

            gamma = np.nan
            if (xc, yc) == ("tUnits", "rmsError"):
                gamma, _ = fit_rate_xy(reference_x, mean)
                if np.isfinite(gamma):
                    label = f"{LABELS[algo]} (γ={gamma:.4f})"

            ax.plot(reference_x, mean_plot, color=COLORS[algo], label=label, linewidth=2)

            if np.isfinite(gamma):
                first_valid = reference_x[np.isfinite(mean)][0]
                e0 = mean[np.isfinite(mean)][0]
                ax.plot(reference_x, e0 * np.exp(-gamma * (reference_x - first_valid)),
                        "--", color=COLORS[algo], alpha=0.6, linewidth=1)

            # Plot standard deviation as a shaded region
            ax.fill_between(
                reference_x,
                lower,
                upper,
                color=COLORS[algo],
                alpha=0.2
            )


        if R is not None and (xc, yc) in (("tUnits", "rmsError"), ("msgs", "rmsError")):
            draw_theory(ax, group, xc, R)

        if logy:
            ax.set_yscale("log")

        if yc == "bias":
            ax.axhline(0, color="gray", linewidth=0.8)

        ax.set_title(title)
        ax.set_xlabel(xl)
        ax.set_ylabel(yl)
        ax.set_xlim(0, 2400)
        ax.grid(True, which="both", alpha=0.3)

    handles, labels = axes[0, 0].get_legend_handles_labels()
    unique = dict(zip(labels, handles))
    axes[0, 0].legend(unique.values(), unique.keys())

    parts = ", ".join(
        f"{LABELS[a]}: {max(r['df']['components'].max() for r in group if r['algo'] == a):.0f}"
        for a in sorted({r["algo"] for r in group})
        if "components" in group[0]["df"]
    )

    fig.suptitle(
        f"{first['field'].upper()}, {first['cond']} "
        # f"(n={first['n']}; max network components: {parts})"
    )

    fig.tight_layout()

    name = (
        f"compare_{first['field']}_churn{first['churn']:g}_"
        f"loss{first['loss']:g}.png"
    )

    fig.savefig(out_dir / name, dpi=150)
    plt.close(fig)
    print(f"saved {out_dir / name}")


# ---------- figure type 2: bars across conditions ----------

def agg(values, kind):
    v = np.array(values, dtype=float)
    if np.all(np.isnan(v)):
        return np.nan, 0.0
    center = np.sqrt(np.nanmean(v ** 2)) if kind == "rms" else np.nanmean(v)
    return center, (np.nanstd(v) if len(v) > 1 else 0.0)


def plot_summary(rows, field, out_dir):
    g = rows[rows.field == field.lower()]
    conds = sorted(g.cond.unique(), key=lambda c: (g[g.cond == c].churn.iloc[0], g[g.cond == c].loss.iloc[0]))
    algos = [a for a in COLORS if a in set(g.algo)]
    metrics = [
        # ("t_1e3", "Time to 0.1% error (time units)", "mean", False),
        ("decay_rate", "Decay rate γ (per time unit; higher = faster)", "mean", False),
        ("final_bias", "Final bias, typical size (°C)", "rms", False),
        ("msgs_per_node_unit", "Messages per sensor per time unit", "mean", False),
        ("final_rms_surv", "Final error vs survivors' mean (°C)", "mean", True),
    ]
    fig, axes = plt.subplots(2, 2, figsize=(14, 9))
    w = 0.8 / len(algos)
    x = np.arange(len(conds))
    for ax, (col, title, kind, logy) in zip(axes.flat, metrics):
        for k, a in enumerate(algos):
            pos = x + (k - (len(algos) - 1) / 2) * w
            for i, c in enumerate(conds):
                vals = g[(g.cond == c) & (g.algo == a)][col].tolist()
                if not vals:
                    continue
                v, e = agg(vals, kind)
                if np.isnan(v):
                    ax.text(pos[i], 0, "never", rotation=90, va="bottom", ha="center", fontsize=8)
                else:
                    ax.bar(pos[i], abs(v), w, yerr=e or None, color=COLORS[a], capsize=3,
                           label=LABELS[a] if i == 0 else None)
        ax.set_xticks(x)
        ax.set_xticklabels(conds, rotation=20, ha="right")
        ax.set_title(title)
        ax.grid(True, axis="y", alpha=0.3)
        if logy:
            ax.set_yscale("log")
    axes[0, 0].legend()
    seeds = g.seed.nunique()
    fig.suptitle(f"{field.upper()}  ({seeds} seed{'s' if seeds > 1 else ''}; bars = mean, whiskers = std)")
    fig.tight_layout()
    f = out_dir / f"summary_{field.lower()}.png"
    fig.savefig(f, dpi=150)
    plt.close(fig)
    print(f"saved {f}")


# ---------- figure type 3: time versus messages ----------

TARGETS = [
    (1e-1, "10%"),
    (1e-2, "1%"),
    (1e-3, "0.1%"),
]


def tradeoff_point(df, frac):
    """
    Return (time, messages per node) when RMS error
    first reaches the requested fraction of initial error.

    Returns None if the target is never reached.
    """
    error = df["rmsError"].to_numpy()
    time = df["tUnits"].to_numpy()
    messages = df["msgs"].to_numpy()

    if len(df) < 2 or not np.isfinite(error[0]) or error[0] <= 0:
        return None

    target = frac * error[0]

    hits = np.where(error <= target)[0]

    if len(hits) == 0:
        return None

    j = hits[0]

    if j == 0:
        return time[0], messages[0]

    # Interpolate the time at which the target is reached.
    e0, e1 = error[j - 1], error[j]
    t0, t1 = time[j - 1], time[j]

    if e0 == e1:
        crossing_time = t1
    else:
        fraction = (e0 - target) / (e0 - e1)
        crossing_time = t0 + fraction * (t1 - t0)

    # Interpolate cumulative messages at the same time.
    crossing_messages = np.interp(
        crossing_time,
        time,
        messages
    )

    return crossing_time, crossing_messages


def plot_tradeoff(group, out_dir, hybrid_share=None):

    fig, ax = plt.subplots(figsize=(9, 7))

    algos = sorted({r["algo"] for r in group})

    # Plot measured experimental points.
    for algo in algos:

        algo_runs = [r for r in group if r["algo"] == algo]

        points = []

        for frac, target_label in TARGETS:

            measurements = []

            for r in algo_runs:
                point = tradeoff_point(r["df"], frac)

                if point is not None:
                    measurements.append(point)

            if not measurements:
                continue

            measurements = np.array(measurements)

            mean_time = np.mean(measurements[:, 0])
            mean_messages = np.mean(measurements[:, 1])

            points.append((mean_time, mean_messages))

            # Standard deviation across seeds.
            if len(measurements) > 1:
                xerr = np.std(measurements[:, 0])
                yerr = np.std(measurements[:, 1])
            else:
                xerr = None
                yerr = None

            ax.errorbar(
                mean_time,
                mean_messages,
                xerr=xerr,
                yerr=yerr,
                marker="o",
                markersize=8,
                color=COLORS[algo],
                capsize=3,
                linestyle="none",
                label=f"{LABELS[algo]} ({target_label})"
            )

        # Connect the algorithm's target points.
        if points:
            points.sort(key=lambda p: p[0])

            ax.plot(
                [p[0] for p in points],
                [p[1] for p in points],
                color=COLORS[algo],
                linewidth=1.5,
                alpha=0.7
            )

    # Determine plot range for theoretical reference lines.
    xmax = ax.get_xlim()[1]
    ymax = ax.get_ylim()[1]

    xmax = max(xmax, 1)
    ymax = max(ymax, 1)

    xline = np.linspace(0, xmax, 200)

    # Ideal Push-Sum: one message per node per time unit.
    ax.plot(
        xline,
        xline,
        "--",
        color="gray",
        alpha=0.8,
        label="Ideal Push-Sum: M = T"
    )

    # Ideal Pairwise: two messages per node per time unit.
    ax.plot(
        xline,
        2 * xline,
        ":",
        color="black",
        alpha=0.8,
        label="Ideal Pairwise: M = 2T"
    )

    # Optional theoretical hybrid reference line.
    if hybrid_share is not None:
        ax.plot(
            xline,
            (1 + hybrid_share) * xline,
            "-.",
            color=COLORS["hybrid"],
            alpha=0.8,
            label=f"Ideal Hybrid: M = {1 + hybrid_share:.2f}T"
        )

    ax.set_xlim(left=0)
    ax.set_ylim(bottom=0)

    ax.set_xlabel("Time to reach target (mean tick units)")
    ax.set_ylabel("Messages per node to reach target")
    ax.set_title(
        f"{group[0]['field'].upper()}, {group[0]['cond']}"
    )

    ax.grid(True, alpha=0.3)
    ax.legend(fontsize=8, loc="best")

    fig.tight_layout()

    first = group[0]

    name = (
        f"tradeoff_{first['field']}_"
        f"churn{first['churn']:g}_"
        f"loss{first['loss']:g}.png"
    )

    fig.savefig(out_dir / name, dpi=150)
    plt.close(fig)

    print(f"saved {out_dir / name}")

def fit_rate_xy(t, e, hi=0.5, lo=0.1):
    """Fit e(t) ~ e0 * exp(-gamma * t) while the relative error is between hi and lo.
    Returns (gamma per time unit, R^2), or (nan, nan) if the curve never decays down to `lo`."""
    t = np.asarray(t, dtype=float)
    e = np.asarray(e, dtype=float)
    ok = np.isfinite(t) & np.isfinite(e) & (e > 0)
    t, e = t[ok], e[ok]
    if len(e) < 5:
        return np.nan, np.nan
    rel = e / e[0]
    below = np.where(rel <= lo)[0]
    if len(below) == 0:                 # never decays to `lo`: a floor, not a decay
        return np.nan, np.nan
    mask = (np.arange(len(rel)) < below[0]) & (rel <= hi)
    if mask.sum() < 5:
        return np.nan, np.nan
    y = np.log(rel[mask])
    slope, intercept = np.polyfit(t[mask], y, 1)
    ss_res = np.sum((y - (slope * t[mask] + intercept)) ** 2)
    ss_tot = np.sum((y - y.mean()) ** 2)
    return -slope, (1 - ss_res / ss_tot) if ss_tot > 0 else np.nan


def fit_rate(df):
    return fit_rate_xy(df["tUnits"].to_numpy(), df["rmsError"].to_numpy())


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("csvs", nargs="*", help="CSV files (default: results/*.csv)")
    ap.add_argument("--out", default="results/plots", help="output directory")
    ap.add_argument("--n", type=int, default=1000, help="only runs with this many sensors (0 = all)")
    ap.add_argument("--field", help="only this field: IID, SMOOTH or HALF")
    ap.add_argument("--algo", help="only this algorithm: PUSH_SUM, PUSH_SUM_TB, PAIRWISE, PAIRWISE_TB, MOMENTUM, MOMENTUM_TB or HYBRID")
    ap.add_argument(
        "--only",
        choices=["compare", "summary", "tradeoff", "all"],
        default="all"
    )
    ap.add_argument("--show", action="store_true", help="also open the figure windows")
    ap.add_argument(
        "--hybrid-share",
        type=float,
        default=None,
        help="Optional fraction of hybrid ticks using pairwise (0 to 1)"
    )
    ap.add_argument("--theory", action="store_true", help="draw predicted decay lines (needs results/graphs/*.csv)")
    ap.add_argument("--R", type=float, default=50.0, help="radius used in the graph file names (for --theory)")
    args = ap.parse_args()
    if not args.show:
        plt.switch_backend("Agg")

    files = args.csvs or sorted(glob.glob("results/*.csv"))
    runs = load_runs(files, args.n, args.field, args.algo)
    if not runs:
        raise SystemExit("No matching CSV files. Run an experiment first, or relax --n/--field/--algo.")
    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)

    rows = summarize(runs)
    rows.to_csv(out_dir / "summary.csv", index=False)
    cols = ["t_1e2", "m_1e2", "t_1e3", "m_1e3", "decay_rate", "decay_r2", "final_rms", "final_bias", "final_bias_surv",
            "msgs_per_node_unit", "min_alive", "max_components"]
    table = rows.groupby(["field", "cond", "algo"])[cols].mean()
    table.insert(0, "seeds", rows.groupby(["field", "cond", "algo"]).size())
    # how many seeds actually reached each target (the means above only average those)
    table.insert(1, "n_1e2", rows.groupby(["field", "cond", "algo"])["t_1e2"].count())
    table.insert(2, "n_1e3", rows.groupby(["field", "cond", "algo"])["t_1e3"].count())
    with pd.option_context("display.float_format", "{:.4g}".format, "display.width", 200,
                           "display.max_rows", 500, "display.max_columns", 30):
        print(table)
    print(f"saved {out_dir / 'summary.csv'}")

    if args.only in ("compare", "all"):
        groups = {}
        for r in runs:
            groups.setdefault((r["field"], r["churn"], r["loss"]), []).append(r)
        for key in sorted(groups):
            plot_group(groups[key], out_dir, R=args.R if args.theory else None)
    if args.only in ("summary", "all"):
        for field in sorted(rows.field.unique()):
            plot_summary(rows, field, out_dir)
    if args.only in ("tradeoff", "all"):
        if args.hybrid_share is not None and not 0 <= args.hybrid_share <= 1:
            raise SystemExit("--hybrid-share must be between 0 and 1")

        groups = {}
        for r in runs:
            groups.setdefault(
                (r["field"], r["churn"], r["loss"]), []
            ).append(r)

        for key in sorted(groups):
            plot_tradeoff(
                groups[key],
                out_dir,
                hybrid_share=args.hybrid_share
            )

    if args.show:
        plt.show()


if __name__ == "__main__":
    main()
