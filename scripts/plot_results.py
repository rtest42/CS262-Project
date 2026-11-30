"""
Plot and summarize Monitor CSVs.

Run from the project folder (the one containing results/):

    python scripts/plot.py
    python scripts/plot.py --field SMOOTH
    python scripts/plot.py --only summary
    python scripts/plot.py results/a.csv results/b.csv --show

Outputs (in results/plots/):

    compare_<field>_churn<c>_loss<l>.png
        Four comparison panels per condition.

    summary_<field>.png
        Four summary bar charts across conditions.

    summary.csv
        One row per run with convergence and final metrics.

Run settings are read from CSV filenames.
Multiple seeds are plotted individually; summary bars show
the mean metric across seeds with standard-deviation whiskers.

Needs:
    pip install pandas matplotlib numpy
"""

import argparse
import glob
import re
from pathlib import Path

import matplotlib.pyplot as plt
import numpy as np
import pandas as pd
from matplotlib.patches import Patch


# ------------------------------------------------------------
# Configuration
# ------------------------------------------------------------

NAME = re.compile(
    r"^(?P<algo>push_sum_tb|push_sum|pairwise|momentum)_n(?P<n>\d+)"
    r"(?:_L[\d._]+?_R[\d._]+?_tick\d+ms)?"
    r"_(?P<field>iid|smooth|half)"
    r"_churn(?P<churn>\d+[._]\d+)_loss(?P<loss>\d+[._]\d+)_seed(?P<seed>\d+)$"
)

COLORS = {
    "push_sum": "#1f7a7a",
    "push_sum_tb": "#3b82c4",
    "pairwise": "#d9672a",
    "momentum": "#7a5fb0",
}

LABELS = {
    "push_sum": "Push-sum",
    "push_sum_tb": "Push-sum + take-back",
    "pairwise": "Pairwise",
    "momentum": "Momentum",
}

OLD_TICK_SEC = 0.05

# Relative convergence thresholds.
THRESHOLDS = {
    "t_1e1": 1e-1,
    "t_5e2": 5e-2,
    "t_1e2": 1e-2,
    "t_1e3": 1e-3,
}


# ------------------------------------------------------------
# Filename parsing
# ------------------------------------------------------------

def parse(path):
    match = NAME.match(Path(path).stem)

    if not match:
        return None

    d = match.groupdict()

    return {
        "algo": d["algo"],
        "n": int(d["n"]),
        "field": d["field"],
        "churn": float(d["churn"].replace("_", ".")),
        "loss": float(d["loss"].replace("_", ".")),
        "seed": int(d["seed"]),
    }


def cond_label(churn, loss):
    parts = []

    if churn:
        parts.append(f"churn {churn:g}")

    if loss:
        parts.append(f"loss {loss * 100:g}%")

    return " + ".join(parts) or "no failures"


# ------------------------------------------------------------
# Load CSV files
# ------------------------------------------------------------

def load_runs(files, n, field, algo):

    runs = []

    for f in files:

        meta = parse(f)

        if meta is None:
            print(f"Skipped (filename not recognized): {f}")
            continue

        if n and meta["n"] != n:
            continue

        if field and meta["field"] != field.lower():
            continue

        if algo and meta["algo"] != algo.lower():
            continue

        df = pd.read_csv(f).replace(
            [np.inf, -np.inf], np.nan
        )

        required = [
            "messages",
            "rmsError",
            "rmsErrorSurvivors",
            "bias",
            "alive",
        ]

        missing = [c for c in required if c not in df.columns]

        if missing:
            print(f"Skipped {f}: missing columns {missing}")
            continue

        if df.empty:
            print(f"Skipped empty CSV: {f}")
            continue

        if "tUnits" not in df.columns:
            if "tSec" not in df.columns:
                print(f"Skipped {f}: missing tUnits and tSec")
                continue

            df["tUnits"] = df["tSec"] / OLD_TICK_SEC

        df = df.sort_values("tUnits").reset_index(drop=True)

        # Elapsed time from the first recorded sample.
        df["elapsed"] = df["tUnits"] - df["tUnits"].iloc[0]

        # Cumulative messages per sensor.
        df["msgs"] = df["messages"] / meta["n"]

        runs.append({
            **meta,
            "cond": cond_label(meta["churn"], meta["loss"]),
            "df": df,
            "path": f,
        })

    return runs


# ------------------------------------------------------------
# Convergence time
# ------------------------------------------------------------

def time_to(df, frac):

    initial = df["rmsError"].iloc[0]

    if not np.isfinite(initial) or initial <= 0:
        return np.nan

    relative_error = df["rmsError"] / initial

    hit = df.loc[
        relative_error <= frac,
        "elapsed"
    ]

    return hit.iloc[0] if len(hit) else np.nan


# ------------------------------------------------------------
# Summarize individual runs
# ------------------------------------------------------------

def summarize(runs):

    rows = []

    for r in runs:

        df = r["df"]
        last = df.iloc[-1]

        dur = df["elapsed"].iloc[-1]

        row = {
            "algo": r["algo"],
            "field": r["field"],
            "churn": r["churn"],
            "loss": r["loss"],
            "seed": r["seed"],
            "cond": r["cond"],

            "final_rms": last["rmsError"],
            "final_rms_surv": last["rmsErrorSurvivors"],

            "final_bias": last["bias"],
            "final_bias_surv": (
                last["biasSurvivors"]
                if "biasSurvivors" in df.columns
                else np.nan
            ),

            "msgs_per_node_unit": (
                (df["msgs"].iloc[-1] - df["msgs"].iloc[0]) / dur
                if dur > 0 else np.nan
            ),

            "total_msgs_per_node": (
                    df["msgs"].iloc[-1] - df["msgs"].iloc[0]
            ),

            "min_alive": df["alive"].min(),

            "max_components": (
                df["components"].max()
                if "components" in df.columns
                else np.nan
            ),

            "duration_units": dur,
        }

        for name, threshold in THRESHOLDS.items():
            row[name] = time_to(df, threshold)

        rows.append(row)

    return pd.DataFrame(rows)


# ------------------------------------------------------------
# Comparison plots
# ------------------------------------------------------------

PANELS = [
    (
        "elapsed",
        "rmsError",
        True,
        "RMS Error vs Time",
        "Elapsed time (mean-tick units)",
        "RMS error (°C)",
    ),
    (
        "msgs",
        "rmsError",
        True,
        "RMS Error vs Messages",
        "Cumulative messages per sensor",
        "RMS error (°C)",
    ),
    (
        "elapsed",
        "bias",
        False,
        "Bias vs Time",
        "Elapsed time (mean-tick units)",
        "Mean estimate − original mean (°C)",
    ),
    (
        "elapsed",
        "rmsErrorSurvivors",
        True,
        "RMS Error vs Survivors' Mean",
        "Elapsed time (mean-tick units)",
        "RMS error (°C)",
    ),
]


def plot_group(group, out_dir):

    first = group[0]

    fig, axes = plt.subplots(
        2, 2,
        figsize=(14, 9)
    )

    for ax, panel in zip(axes.flat, PANELS):

        xc, yc, logy, title, xl, yl = panel

        shown = set()

        for r in sorted(
                group,
                key=lambda r: (r["algo"], r["seed"])
        ):

            df = r["df"]

            y = df[yc]

            if logy:
                y = y.where(y > 0)

            label = (
                LABELS[r["algo"]]
                if r["algo"] not in shown
                else None
            )

            shown.add(r["algo"])

            ax.plot(
                df[xc],
                y,
                color=COLORS[r["algo"]],
                label=label,
                linewidth=1.5,
                alpha=0.85,
            )

        if logy:
            ax.set_yscale("log")

        if yc == "bias":
            ax.axhline(
                0,
                color="black",
                linewidth=0.9,
                linestyle="--",
            )

        ax.set_title(title)
        ax.set_xlabel(xl)
        ax.set_ylabel(yl)

        ax.grid(
            True,
            which="both",
            alpha=0.3
        )

    axes[0, 0].legend()

    # Network component information.
    component_info = []

    if "components" in group[0]["df"].columns:

        for algo in sorted({r["algo"] for r in group}):

            maximum = max(
                r["df"]["components"].max()
                for r in group
                if r["algo"] == algo
            )

            component_info.append(
                f"{LABELS[algo]}: {maximum:.0f}"
            )

    parts = ", ".join(component_info)

    fig.suptitle(
        f"{first['field'].upper()}, {first['cond']} "
        f"(n={first['n']}; max components: {parts})"
    )

    fig.tight_layout()

    name = (
        f"compare_{first['field']}_"
        f"churn{first['churn']:g}_"
        f"loss{first['loss']:g}.png"
    )

    path = out_dir / name

    fig.savefig(path, dpi=180, bbox_inches="tight")
    plt.close(fig)

    print(f"Saved {path}")


# ------------------------------------------------------------
# Summary statistics across seeds
# ------------------------------------------------------------

def aggregate(values, kind="mean"):

    v = np.asarray(values, dtype=float)
    v = v[np.isfinite(v)]

    if len(v) == 0:
        return np.nan, np.nan

    if kind == "rms":
        center = np.sqrt(np.mean(v ** 2))
        spread = np.std(np.abs(v), ddof=1) if len(v) > 1 else 0.0

    else:
        center = np.mean(v)
        spread = np.std(v, ddof=1) if len(v) > 1 else 0.0

    return center, spread


# ------------------------------------------------------------
# Summary bar charts
# ------------------------------------------------------------

def plot_summary(rows, field, out_dir):

    g = rows[rows.field == field.lower()].copy()

    if g.empty:
        return

    conds = sorted(
        g.cond.unique(),
        key=lambda c: (
            g[g.cond == c].churn.iloc[0],
            g[g.cond == c].loss.iloc[0],
        )
    )

    algos = [
        a for a in COLORS
        if a in set(g.algo)
    ]

    metrics = [
        (
            "t_1e2",
            "Time to 1% of Initial Error",
            "mean",
            False,
        ),
        (
            "final_bias",
            "Final Bias Magnitude (°C)",
            "rms",
            False,
        ),
        (
            "msgs_per_node_unit",
            "Messages per Sensor per Time Unit",
            "mean",
            False,
        ),
        (
            "final_rms_surv",
            "Final Observed RMS Error vs Survivors' Mean (°C)",
            "mean",
            True,
        ),
    ]

    fig, axes = plt.subplots(
        2, 2,
        figsize=(15, 10)
    )

    w = 0.8 / len(algos)
    x = np.arange(len(conds))

    for ax, metric in zip(axes.flat, metrics):

        col, title, kind, logy = metric

        for k, algo in enumerate(algos):

            pos = x + (
                    k - (len(algos) - 1) / 2
            ) * w

            for i, cond in enumerate(conds):

                vals = g.loc[
                    (g.cond == cond) &
                    (g.algo == algo),
                    col
                ].tolist()

                if not vals:
                    continue

                value, error = aggregate(vals, kind)

                if not np.isfinite(value):

                    ax.text(
                        pos[i],
                        0,
                        "N/A",
                        rotation=90,
                        va="bottom",
                        ha="center",
                        fontsize=8,
                    )

                    continue

                # Keep bias as a positive magnitude in this panel.
                # Its sign remains available in summary.csv.
                ax.bar(
                    pos[i],
                    value,
                    w,
                    yerr=error if error > 0 else None,
                    color=COLORS[algo],
                    capsize=3,
                )

        ax.set_xticks(x)
        ax.set_xticklabels(
            conds,
            rotation=20,
            ha="right"
        )

        ax.set_title(title)

        ax.grid(
            True,
            axis="y",
            alpha=0.3
        )

        ax.set_axisbelow(True)

        if logy:
            ax.set_yscale("log")

    handles = [
        Patch(
            facecolor=COLORS[a],
            label=LABELS[a]
        )
        for a in algos
    ]

    fig.legend(
        handles=handles,
        loc="upper center",
        ncol=len(algos),
        bbox_to_anchor=(0.5, 0.96),
    )

    seeds = g.seed.nunique()

    fig.suptitle(
        f"{field.upper()} "
        f"({seeds} seed(s); bars = mean, whiskers = SD)",
        y=1.01,
    )

    fig.tight_layout(rect=[0, 0, 1, 0.91])

    path = out_dir / f"summary_{field.lower()}.png"

    fig.savefig(
        path,
        dpi=180,
        bbox_inches="tight"
    )

    plt.close(fig)

    print(f"Saved {path}")


# ------------------------------------------------------------
# Main
# ------------------------------------------------------------

def main():

    ap = argparse.ArgumentParser(
        description=__doc__,
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )

    ap.add_argument(
        "csvs",
        nargs="*",
        help="CSV files (default: results/*.csv)"
    )

    ap.add_argument(
        "--out",
        default="results/plots",
        help="Output directory"
    )

    ap.add_argument(
        "--n",
        type=int,
        default=1000,
        help="Only runs with this many sensors (0 = all)"
    )

    ap.add_argument(
        "--field",
        help="Only this field: IID, SMOOTH or HALF"
    )

    ap.add_argument(
        "--algo",
        help="Only this algorithm: PUSH_SUM, PUSH_SUM_TB, PAIRWISE or MOMENTUM"
    )

    ap.add_argument(
        "--only",
        choices=["compare", "summary", "all"],
        default="all",
    )

    ap.add_argument(
        "--show",
        action="store_true",
        help="Also open figure windows"
    )

    args = ap.parse_args()

    if not args.show:
        plt.switch_backend("Agg")

    files = args.csvs or sorted(
        glob.glob("results/*.csv")
    )

    runs = load_runs(
        files,
        args.n,
        args.field,
        args.algo,
    )

    if not runs:
        raise SystemExit(
            "No matching CSV files. "
            "Run an experiment first, or relax --n/--field/--algo."
        )

    out_dir = Path(args.out)
    out_dir.mkdir(
        parents=True,
        exist_ok=True
    )

    rows = summarize(runs)

    rows.to_csv(
        out_dir / "summary.csv",
        index=False
    )

    # Printed summary table.
    cols = [
        "t_1e1",
        "t_5e2",
        "t_1e2",
        "t_1e3",
        "final_rms",
        "final_rms_surv",
        "final_bias",
        "msgs_per_node_unit",
        "min_alive",
        "max_components",
    ]

    table = rows.groupby(
        ["field", "cond", "algo"]
    )[cols].mean()

    table.insert(
        0,
        "seeds",
        rows.groupby(
            ["field", "cond", "algo"]
        ).size()
    )

    with pd.option_context(
            "display.float_format",
            "{:.4g}".format,
            "display.width",
            220,
            "display.max_rows",
            500,
            "display.max_columns",
            30,
    ):
        print(table)

    print(f"\nSaved {out_dir / 'summary.csv'}")

    # Individual comparison figures.
    if args.only in ("compare", "all"):

        groups = {}

        for r in runs:

            key = (
                r["field"],
                r["churn"],
                r["loss"],
            )

            groups.setdefault(key, []).append(r)

        for key in sorted(groups):
            plot_group(groups[key], out_dir)

    # Summary figures.
    if args.only in ("summary", "all"):

        for field in sorted(rows.field.unique()):
            plot_summary(rows, field, out_dir)

    if args.show:
        plt.show()


if __name__ == "__main__":
    main()
