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

from matplotlib.patches import Patch
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd

NAME = re.compile(
    r"^(?P<algo>push_sum_tb|push_sum|pairwise|momentum)_n(?P<n>\d+)"
    r"(?:_L[\d._]+?_R[\d._]+?_tick\d+ms)?"
    r"_(?P<field>iid|smooth|half)"
    r"_churn(?P<churn>\d+[._]\d+)_loss(?P<loss>\d+[._]\d+)_seed(?P<seed>\d+)$")

COLORS = {"push_sum": "#1f7a7a", "push_sum_tb": "#3b82c4", "pairwise": "#d9672a", "momentum": "#7a5fb0"}
LABELS = {"push_sum": "Push-sum", "push_sum_tb": "Push-sum + take-back", "pairwise": "Pairwise", "momentum": "Momentum"}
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


def summarize(runs):
    rows = []
    for r in runs:
        df, last = r["df"], r["df"].iloc[-1]
        dur = df["tUnits"].iloc[-1] - df["tUnits"].iloc[0]
        rows.append(dict(
            algo=r["algo"], field=r["field"], churn=r["churn"], loss=r["loss"], seed=r["seed"], cond=r["cond"],
            t_1e1=time_to(df, 1e-1), t_1e2=time_to(df, 1e-2), t_1e3=time_to(df, 1e-3), t_5e2=time_to(df, 5e-2),
            final_rms=last["rmsError"], final_rms_surv=last["rmsErrorSurvivors"],
            final_bias=last["bias"], final_bias_surv=last["biasSurvivors"] if "biasSurvivors" in df else np.nan,
            msgs_per_node_unit=(df["msgs"].iloc[-1] - df["msgs"].iloc[0]) / dur if dur > 0 else np.nan,
            min_alive=df["alive"].min(),
            max_components=df["components"].max() if "components" in df else np.nan,
            duration_units=dur))
    return pd.DataFrame(rows)


# ---------- figure type 1: algorithms overlaid, one figure per condition ----------

PANELS = [
    ("tUnits", "rmsError", True, "Error vs time", "time (units of mean tick)", "RMS error (°C)"),
    ("msgs", "rmsError", True, "Error vs messages", "messages per sensor", "RMS error (°C)"),
    ("tUnits", "bias", False, "Bias vs time", "time (units of mean tick)", "mean estimate − original mean (°C)"),
    ("tUnits", "rmsErrorSurvivors", True, "Error vs the survivors' mean", "time (units of mean tick)", "RMS error (°C)"),
]


def plot_group(group, out_dir):
    first = group[0]
    fig, axes = plt.subplots(2, 2, figsize=(13, 9))
    for ax, (xc, yc, logy, title, xl, yl) in zip(axes.flat, PANELS):
        shown = set()
        for r in sorted(group, key=lambda r: (r["algo"], r["seed"])):
            df = r["df"]
            y = df[yc].where(df[yc] > 0) if logy else df[yc]
            label = LABELS[r["algo"]] if r["algo"] not in shown else None
            shown.add(r["algo"])
            ax.plot(df[xc], y, color=COLORS[r["algo"]], label=label, linewidth=1.5, alpha=0.9)
        if logy:
            ax.set_yscale("log")
        if yc == "bias":
            ax.axhline(0, color="gray", linewidth=0.8)
        ax.set_title(title)
        ax.set_xlabel(xl)
        ax.set_ylabel(yl)
        ax.grid(True, which="both", alpha=0.3)
    axes[0, 0].legend()
    parts = ", ".join(f"{LABELS[a]}: {max(r['df']['components'].max() for r in group if r['algo'] == a):.0f}"
                      for a in sorted({r["algo"] for r in group}) if "components" in group[0]["df"])
    fig.suptitle(f"{first['field'].upper()}, {first['cond']}  (n={first['n']}; max network components: {parts})")
    fig.tight_layout()
    name = f"compare_{first['field']}_churn{first['churn']:g}_loss{first['loss']:g}.png"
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
        ("t_1e2", "Time to 1% error (time units)", "mean", False),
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
    legend_handles = [
        Patch(facecolor=COLORS[a], label=LABELS[a])
        for a in algos
    ]

    fig.legend(
        handles=legend_handles,
        loc="upper center",
        ncol=len(algos),
        bbox_to_anchor=(0.5, 0.96)
    )
    seeds = g.seed.nunique()
    fig.suptitle(f"{field.upper()}  ({seeds} seed{'s' if seeds > 1 else ''}; bars = mean, whiskers = std)")
    fig.tight_layout(rect=[0, 0, 1, 0.91])
    f = out_dir / f"summary_{field.lower()}.png"
    fig.savefig(f, dpi=150)
    plt.close(fig)
    print(f"saved {f}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("csvs", nargs="*", help="CSV files (default: results/*.csv)")
    ap.add_argument("--out", default="results/plots", help="output directory")
    ap.add_argument("--n", type=int, default=1000, help="only runs with this many sensors (0 = all)")
    ap.add_argument("--field", help="only this field: IID, SMOOTH or HALF")
    ap.add_argument("--algo", help="only this algorithm: PUSH_SUM, PUSH_SUM_TB, PAIRWISE or MOMENTUM")
    ap.add_argument("--only", choices=["compare", "summary", "all"], default="all")
    ap.add_argument("--show", action="store_true", help="also open the figure windows")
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
    cols = ["t_1e2", "t_1e2", "final_rms", "final_bias", "final_bias_surv",
            "msgs_per_node_unit", "min_alive", "max_components"]
    table = rows.groupby(["field", "cond", "algo"])[cols].mean()
    table.insert(0, "seeds", rows.groupby(["field", "cond", "algo"]).size())
    with pd.option_context("display.float_format", "{:.4g}".format, "display.width", 200,
                           "display.max_rows", 500, "display.max_columns", 30):
        print(table)
    print(f"saved {out_dir / 'summary.csv'}")

    if args.only in ("compare", "all"):
        groups = {}
        for r in runs:
            groups.setdefault((r["field"], r["churn"], r["loss"]), []).append(r)
        for key in sorted(groups):
            plot_group(groups[key], out_dir)
    if args.only in ("summary", "all"):
        for field in sorted(rows.field.unique()):
            plot_summary(rows, field, out_dir)

    if args.show:
        plt.show()


if __name__ == "__main__":
    main()
