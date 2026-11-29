"""Independent truth for dark-plate-on-light-wall clips: height of the dark blob's centroid inside a box.
truth_dark.py video t0 t1 x0,y0,x1,y1(fractions) thresh out.png"""
import sys, cv2, numpy as np
import matplotlib; matplotlib.use("Agg"); import matplotlib.pyplot as plt
v, t0, t1 = sys.argv[1], float(sys.argv[2]), float(sys.argv[3])
x0, y0, x1, y1 = [float(k) for k in sys.argv[4].split(",")]; th = int(sys.argv[5])
cap = cv2.VideoCapture(v); fps = cap.get(cv2.CAP_PROP_FPS); T = []; Y = []; i = -1
while True:
    ok, f = cap.read()
    if not ok: break
    i += 1; t = i / fps
    if t < t0: continue
    if t > t1: break
    g = cv2.cvtColor(f, cv2.COLOR_BGR2GRAY); h, w = g.shape
    box = g[int(y0 * h):int(y1 * h), int(x0 * w):int(x1 * w)]
    ys, xs = np.nonzero(box < th)
    T.append(t - t0); Y.append(-ys.mean() if len(ys) > 50 else np.nan)
T = np.array(T); Y = np.array(Y)
plt.figure(figsize=(18, 4)); plt.plot(T, Y); plt.grid(True); plt.xticks(np.arange(0, T[-1] + 1, 1)); plt.title(f"{v} dark centroid height (px, up = up)")
plt.tight_layout(); plt.savefig(sys.argv[6], dpi=55)
