import sys, glob, os, numpy as np, run, time
from multiprocessing import Pool
import repcounter as R
def one(p):
    tr = np.load(p); truth = int(tr["truth"])
    rc, _ = run.replay(tr)
    old = run.replay(tr, flow=False)[0] if "--old" in sys.argv else None
    last = float(tr["finishes"][-1]) if len(tr["finishes"]) else 0.0
    extra = sum(1 for r in rc.reps if r.finish_ms / 1000 > last + 0.8)
    w = rc.weight
    info = f"swing {R.median(w.typ_amp):.2f} cells share {R.median(w.typ_share):.2f} first rep shown at {w.reps[0]['emitted_at']:.1f}s" if w.typ_amp else ""
    o = f"{old.reported_count:4d} {str([c.count for c in old.counters][:4:3]):10s}" if old else ""
    return f"{os.path.basename(p)[4:-4]:22s} {truth:4d} {rc.reported_count:4d} {R.SOURCES[rc.lead]:8s} {o} {extra:3d}   {info}"
if __name__ == "__main__":
    names = [a for a in sys.argv[1:] if not a.startswith("--")] or sorted(glob.glob("traces/syn_*.npz"))
    print(f"{'set':22s} true  new  via      old(picture only)  extras after the set")
    with Pool(4) as pool:
        for line in pool.imap(one, names): print(line, flush=True)
