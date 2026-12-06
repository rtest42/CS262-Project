"""Predict the pairwise-gossip decay rate from an exported graph (Boyd et al., 2006).

Usage:
    python scripts/spectral_gap.py results/graphs/<graph>.csv

Needs: pip install numpy pandas

Model: each node ticks once per time unit, picks a uniformly random neighbor, and the pair averages.
W = I - D/(2n) + (P + P^T)/(2n), with P[i][j] = 1/deg(i) for neighbors and D_i = sum_j (P_ij + P_ji).
The expected squared error shrinks by lambda_2(W) per clock tick, and there are n ticks per time unit,
Two rates are printed. Boyd's guarantee for the expected squared error gives gamma = -(n/2) * ln(lambda_2(W)),
which holds for any starting vector and is conservative. On a large graph with a smooth starting field, the
random pair choices average out and the error vector follows its expected path (Boyd, eq. 9), which shrinks
by lambda_2(W) per tick, so the typical rate is gamma = -n * ln(lambda_2(W)), twice as fast.
This is a prediction for the starting graph with no churn and no loss. Constants in the real runs differ
(handshake, busy nodes), so use it for scale and for comparing graphs, not as an exact match.
"""
import sys

import numpy as np
import pandas as pd


def main():
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    edges = pd.read_csv(sys.argv[1]).to_numpy()
    n = int(edges.max()) + 1                       # a connected graph has no isolated nodes

    A = np.zeros((n, n))
    A[edges[:, 0], edges[:, 1]] = 1
    A[edges[:, 1], edges[:, 0]] = 1
    deg = A.sum(axis=1)
    if np.any(deg == 0):
        raise SystemExit("graph has an isolated node, so it is not connected")

    P = A / deg[:, None]                           # natural random walk: uniform neighbor choice
    S = P + P.T
    W = np.eye(n) - np.diag(S.sum(axis=1)) / (2 * n) + S / (2 * n)

    lam = np.sort(np.linalg.eigvalsh(W))[::-1]     # W is symmetric
    lam2 = lam[1]
    gamma_bound = -(n / 2) * np.log(lam2)          # Boyd's worst-case guarantee (second moment)
    gamma = -n * np.log(lam2)                      # typical rate for a smooth start on a large graph

    print(f"nodes: {n}   mean degree: {deg.mean():.1f}")
    print(f"lambda_1 (should be 1): {lam[0]:.6f}")
    print(f"lambda_2(W): {lam2:.8f}")
    print(f"guaranteed decay rate (Boyd bound): {gamma_bound:.5f} per time unit")
    print(f"typical decay rate: {gamma:.5f} per time unit")
    for frac, label in [(0.1, "10%"), (0.01, "1%"), (0.001, "0.1%")]:
        print(f"predicted time to {label} of the starting error (typical rate): {np.log(1 / frac) / gamma:.0f} time units")


if __name__ == "__main__":
    main()
