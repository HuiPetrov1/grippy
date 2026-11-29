"""Fixtures for the Kotlin port (WeightReferenceTests): fixtures/<name>.bin + .txt from lab traces.
bin (big-endian): uint8 vertical_is_x, int32 frames, then per frame float64 t, 3072 flow bytes, 768 grid bytes.
txt: "count source" / reps "t,dur,amp;..." / per-signal counts / signal per frame."""
import sys, os, struct, numpy as np, run, repcounter as R
os.makedirs("fixtures", exist_ok=True)
for p in sys.argv[1:]:
    tr = np.load(p); name = os.path.basename(p)[:-4]
    vx = str(tr["vertical"]) == "x"
    rc = R.RepCounter(0.75, vx); rc.begin(); sig = []
    with open(f"fixtures/{name}.bin", "wb") as f:
        f.write(struct.pack(">Bi", 1 if vx else 0, len(tr["t"])))
        for i in range(len(tr["t"])):
            t = float(tr["t"][i])
            f.write(struct.pack(">d", t)); f.write(tr["flow"][i].tobytes()); f.write(tr["grid"][i].tobytes())
            rc.push_picture(t, tr["grid"][i]); o = rc.push_flow(t, tr["flow"][i]); sig.append(o.signal)
    rc.end()
    with open(f"fixtures/{name}.txt", "w") as f:
        f.write(f"{rc.reported_count} {R.SOURCES[rc.lead]}\n")
        f.write(";".join(",".join(str(x) for x in r.as_list()) for r in rc.reps) + "\n")
        f.write(" ".join(str(c.count) for c in rc.counters) + f" {rc.weight.count}\n")
        f.write(" ".join(f"{s:.6f}" for s in sig) + "\n")
    print(name, rc.reported_count, R.SOURCES[rc.lead])
