"""Video -> what the phone would hand the counter: per frame a 64x48 "flow grid" and the legacy 32x24 grid,
both brightness bytes in the camera BUFFER's orientation (640x480).
  extract.py video out.npz [--t0 s --t1 s] [--mode L|P] [--speed k] [--crop x0,y0,x1,y1 (fractions)]
mode L: phone lying landscape (buffer = upright picture, vertical = buffer y).
mode P: phone upright (buffer = upright picture turned 90 degrees, vertical = buffer x), centre 3:4 crop.
speed k: every k-th frame, time / k (reps k times faster at the same frame rate)."""
import sys, cv2, numpy as np

def blocks(buf, gw, gh):
    h, w = buf.shape
    return np.floor(buf.reshape(gh, h // gh, gw, w // gw).mean(axis=(1, 3))).astype(np.uint8)

def to_buffer(gray, mode, crop=None):
    h, w = gray.shape
    if crop:
        x0, y0, x1, y1 = crop
        gray = gray[int(y0 * h):int(y1 * h), int(x0 * w):int(x1 * w)]
        h, w = gray.shape
    if mode == "L":
        tw = min(w, int(round(h * 4 / 3))); th = min(h, int(round(tw * 3 / 4)))
        x0 = (w - tw) // 2; y0 = (h - th) // 2
        return cv2.resize(gray[y0:y0 + th, x0:x0 + tw], (640, 480), interpolation=cv2.INTER_AREA)
    tw = min(w, int(round(h * 3 / 4))); th = min(h, int(round(tw * 4 / 3)))
    x0 = (w - tw) // 2; y0 = (h - th) // 2
    up = cv2.resize(gray[y0:y0 + th, x0:x0 + tw], (480, 640), interpolation=cv2.INTER_AREA)
    return cv2.rotate(up, cv2.ROTATE_90_COUNTERCLOCKWISE)      # buffer of a back camera at rotationDegrees 90

def main(a):
    video, out = a[0], a[1]
    opt = dict(zip(a[2::2], a[3::2]))
    t0 = float(opt.get("--t0", 0)); t1 = float(opt.get("--t1", 1e9)); mode = opt.get("--mode", "L")
    speed = int(opt.get("--speed", 1)); thin = int(opt.get("--thin", 1)); drop = int(opt.get("--drop", 0))
    crop = [float(v) for v in opt["--crop"].split(",")] if "--crop" in opt else None
    cap = cv2.VideoCapture(video); fps = cap.get(cv2.CAP_PROP_FPS)
    T = []; F = []; G = []; i = -1
    while True:
        ok, f = cap.read()
        if not ok: break
        i += 1; t = i / fps
        if t < t0: continue
        if t > t1: break
        if (i % speed) != 0: continue
        if (i // speed) % thin != 0: continue          # --thin k: every k-th frame, time unchanged (a slower camera)
        if drop and (i // speed) % drop == drop - 1: continue   # --drop k: every k-th frame lost
        buf = to_buffer(cv2.cvtColor(f, cv2.COLOR_BGR2GRAY), mode, crop).astype(np.float64)
        T.append((t - t0) / speed); F.append(blocks(buf, 64, 48).reshape(-1)); G.append(blocks(buf, 32, 24).reshape(-1))
    np.savez_compressed(out, t=np.array(T), flow=np.array(F), grid=np.array(G), vertical=("y" if mode == "L" else "x"), fps=fps / 1.0)
    print(out, len(T), "frames", f"{T[-1]:.1f}s", "vertical", "y" if mode == "L" else "x")

if __name__ == "__main__":
    main(sys.argv[1:])
