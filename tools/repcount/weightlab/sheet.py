"""Contact sheet: sheet.py video out.png [t0 t1 step cols width]"""
import sys, cv2, numpy as np
v = sys.argv[1]; out = sys.argv[2]
t0 = float(sys.argv[3]) if len(sys.argv) > 3 else 0.0
t1 = float(sys.argv[4]) if len(sys.argv) > 4 else 1e9
step = float(sys.argv[5]) if len(sys.argv) > 5 else 2.0
cols = int(sys.argv[6]) if len(sys.argv) > 6 else 6
width = int(sys.argv[7]) if len(sys.argv) > 7 else 320
cap = cv2.VideoCapture(v)
fps = cap.get(cv2.CAP_PROP_FPS); n = cap.get(cv2.CAP_PROP_FRAME_COUNT); dur = n / fps
t1 = min(t1, dur)
tiles = []
t = t0
while t < t1:
    cap.set(cv2.CAP_PROP_POS_MSEC, t * 1000)
    ok, f = cap.read()
    if not ok: break
    h, w = f.shape[:2]
    f = cv2.resize(f, (width, int(h * width / w)), interpolation=cv2.INTER_AREA)
    cv2.putText(f, f"{t:.1f}", (4, 22), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (0, 0, 0), 4)
    cv2.putText(f, f"{t:.1f}", (4, 22), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (0, 255, 255), 2)
    tiles.append(f); t += step
rows = []
for i in range(0, len(tiles), cols):
    r = tiles[i:i + cols]
    while len(r) < cols: r.append(np.zeros_like(tiles[0]))
    rows.append(np.hstack(r))
cv2.imwrite(out, np.vstack(rows))
print(out, f"{w}x{h} fps {fps:.2f} dur {dur:.1f}s tiles {len(tiles)}")
