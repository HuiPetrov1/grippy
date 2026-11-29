"""run.py trace.npz [...]: replay lab traces (flow grid + legacy grid, no hands, as on the user's phone).
Prints the weight counter's count and reps, and what the old picture counters alone would have said."""
import sys, os, numpy as np
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "../tools/repcount"))
import repcounter as R

def replay(tr, flow=True, noise=0.0, seed=0, keep=False):
    rc = R.RepCounter(0.75, str(tr["vertical"]) == "x"); rc.begin()
    rng = np.random.RandomState(seed)
    sig = []
    for i in range(len(tr["t"])):
        t = float(tr["t"][i])
        g = tr["grid"][i]; f = tr["flow"][i]
        if noise > 0:
            f = np.clip(np.round(f + rng.normal(0, noise, f.shape)), 0, 255).astype(np.uint8)
            g = np.clip(np.round(g + rng.normal(0, noise / 2, g.shape)), 0, 255).astype(np.uint8)
        rc.push_picture(t, g)
        o = rc.push_flow(t, f) if flow else None
        if keep: sig.append((t, rc.weight.y if rc.weight.locked else np.nan, rc.reported_count, rc.weight.window_range))
    rc.end()
    return rc, sig

if __name__ == "__main__":
    for p in sys.argv[1:]:
        tr = np.load(p)
        rc, _ = replay(tr)
        old, _ = replay(tr, flow=False)
        w = rc.weight
        print(f"{os.path.basename(p):28s} {tr['t'][-1]:5.1f}s  weight {rc.reported_count:3d} via {R.SOURCES[rc.lead]:8s}"
              f" | old picture-only {old.reported_count:3d} via {R.SOURCES[old.lead]} {[c.count for c in old.counters]}")
        print("    reps at", [round(r.finish_ms / 1000, 1) for r in rc.reps])
        if w.typ_amp:
            print(f"    usual swing {R.median(w.typ_amp):.2f} cells, usual time {R.median(w.typ_dur):.2f}s, share {R.median(w.typ_share):.2f}")
