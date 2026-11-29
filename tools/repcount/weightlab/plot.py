"""plot.py trace.npz out.png: the followed position as the counter saw it, with counted reps."""
import sys, os, numpy as np
import matplotlib; matplotlib.use("Agg"); import matplotlib.pyplot as plt
import run, flowlab as F
tr = np.load(sys.argv[1]); rc, sig = run.replay(tr, keep=True)
t, V, U = F.flows(tr)
a = rc.weight.axis if rc.weight.axis is not None else rc.weight.free_axis
fig, ax = plt.subplots(2, 1, figsize=(18, 7), gridspec_kw=dict(height_ratios=[3, 2]))
if a is not None:
    p = np.cumsum((V @ a) / np.abs(a).sum() * np.diff(t, prepend=t[0])) * rc.weight.home
    ax[0].plot(t, p, lw=1)
for r in rc.reps: ax[0].axvline(r.finish_ms / 1000, color="g", alpha=.5)
ax[0].set_title(f"{sys.argv[1]}: {rc.reported_count} reps"); ax[0].grid(True); ax[0].set_xticks(np.arange(0, t[-1] + 1, max(1, int(t[-1] / 40))))
if a is not None: ax[1].imshow(np.abs(a).reshape(11, 15), cmap="hot")
plt.tight_layout(); plt.savefig(sys.argv[2], dpi=55)
