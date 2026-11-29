"""Lab: per-tile vertical flow from 64x48 flow grids (numpy, vectorised). Prototype of what goes to repcounter.py."""
import numpy as np

FW, FH = 64, 48
TILE, STRIDE = 8, 4
SD_FLOOR = 4.0
LAMBDA = 0.02          # per cell, in normalised units
BIG = 0.7              # fine cells per frame above which the coarse level is believed

def normalise(g):
    g = g.astype(np.float64)
    d = g - g.mean()
    sd = max(np.sqrt((d * d).mean()), SD_FLOOR)
    return d / sd

def box(a, tile, stride):
    """Sum of a over tile x tile windows at the given stride -> (rows, cols)."""
    c = np.cumsum(np.cumsum(np.pad(a, ((1, 0), (1, 0))), axis=0), axis=1)
    h, w = a.shape
    ys = np.arange(0, h - tile + 1, stride); xs = np.arange(0, w - tile + 1, stride)
    return c[ys[:, None] + tile, xs[None, :] + tile] - c[ys[:, None], xs[None, :] + tile] - c[ys[:, None] + tile, xs[None, :]] + c[ys[:, None], xs[None, :]]

def lk(p, c, tile, stride, lam):
    a = 0.5 * (p + c)
    ix = np.zeros_like(a); iy = np.zeros_like(a)
    ix[:, 1:-1] = (a[:, 2:] - a[:, :-2]) / 2
    iy[1:-1, :] = (a[2:, :] - a[:-2, :]) / 2
    it = c - p
    sxx = box(ix * ix, tile, stride) + lam * tile * tile
    syy = box(iy * iy, tile, stride) + lam * tile * tile
    sxy = box(ix * iy, tile, stride)
    sxt = box(ix * it, tile, stride); syt = box(iy * it, tile, stride)
    det = sxx * syy - sxy * sxy
    u = -(syy * sxt - sxy * syt) / det
    v = -(sxx * syt - sxy * sxt) / det
    return u, v

def half(a):
    h, w = a.shape
    return a.reshape(h // 2, 2, w // 2, 2).mean(axis=(1, 3))

def tile_flow(prev, cur, lam=LAMBDA):
    """prev, cur: normalised 48x64 grids. -> (u, v) per tile in fine cells per frame, shape (11, 15)."""
    uf, vf = lk(prev, cur, TILE, STRIDE, lam)
    uc, vc = lk(half(prev), half(cur), TILE // 2, STRIDE // 2, lam)
    big = np.maximum(np.abs(uc), np.abs(vc)) * 2 > BIG
    return np.where(big, uc * 2, uf), np.where(big, vc * 2, vf)

def flows(trace):
    """-> t[N], V[N, tiles] vertical flow in fine cells per SECOND (first row zeros), U likewise horizontal."""
    t = trace["t"]; g = trace["flow"].reshape(-1, FH, FW)
    vert = str(trace["vertical"])
    n = [normalise(x) for x in g]
    V = [None] * len(t); U = [None] * len(t)
    for i in range(1, len(t)):
        u, v = tile_flow(n[i - 1], n[i])
        dt = max(t[i] - t[i - 1], 1e-3)
        a, b = (v, u) if vert == "y" else (u, v)
        V[i] = (a / dt).reshape(-1); U[i] = (b / dt).reshape(-1)
    V[0] = np.zeros_like(V[1]); U[0] = np.zeros_like(U[1])
    return t, np.array(V), np.array(U)
