"""Synthetic sets: a real frame as the room, a small weight on a strap going up and down, and trouble.
synth.py -> traces/syn_<name>.npz with `truth`. The phone stands upright (buffer = picture turned a quarter)."""
import sys, cv2, numpy as np
from extract import blocks

def room(seed):
    cap = cv2.VideoCapture("videos/raw_slruRCVS0RQ.mp4"); cap.set(cv2.CAP_PROP_POS_MSEC, 60000 + seed * 700)
    ok, f = cap.read(); g = cv2.cvtColor(f, cv2.COLOR_BGR2GRAY)
    return cv2.resize(g, (480, 640), interpolation=cv2.INTER_AREA).astype(np.float32)

def sprite_weight(plate_w, plate_h, strap_len, dark=40):
    """A flat-lying plate seen from the side (a dark bar) with a strap going up from its middle."""
    h = strap_len + plate_h + 4; w = plate_w + 4
    img = np.zeros((h, w), np.float32); alpha = np.zeros((h, w), np.float32)
    alpha[2:strap_len + 2, w // 2 - 2:w // 2 + 2] = 1; img[2:strap_len + 2, w // 2 - 2:w // 2 + 2] = 70
    alpha[strap_len + 2:strap_len + 2 + plate_h, 2:w - 2] = 1; img[strap_len + 2:strap_len + 2 + plate_h, 2:w - 2] = dark
    return img, alpha

def paste(canvas, img, alpha, cx, top):
    h, w = img.shape
    M = np.float32([[1, 0, cx - w / 2], [0, 1, top]])
    a = cv2.warpAffine(alpha, M, (canvas.shape[1], canvas.shape[0]), flags=cv2.INTER_LINEAR)
    s = cv2.warpAffine(img, M, (canvas.shape[1], canvas.shape[0]), flags=cv2.INTER_LINEAR)
    return canvas * (1 - a) + s * a

def make(name, reps, amp_px, period, seed=0, fps=30.0, plate=(70, 14), strap=120, lead=2.0, tail=2.0,
         pendulum_px=0.0, body_sway_px=0.0, bob=(0.0, 8.0), pause_after=None, pause_sec=0.0, drop=False, wave=None,
         noise=2.0, flicker=0.0, jitter=0.0, shape="sin", start=(250, 260)):
    """amp_px: peak-to-peak travel in pixels of the 480x640 upright picture. wave: (seconds, px, hz, dx) of an
    arm waving up and down after the set, dx pixels to the side of the weight."""
    rng = np.random.RandomState(seed)
    bg = room(seed)
    wimg, walpha = sprite_weight(plate[0], plate[1], strap)
    arm = (np.full((150, 46), 185, np.float32), np.ones((150, 46), np.float32))
    periods = period * (1 + jitter * rng.uniform(-1, 1, reps))
    amps = amp_px * (1 + jitter * rng.uniform(-1, 1, reps))
    T = []; F = []; G = []; finishes = []
    t = 0.0; phase_t = lead; k = 0; paused_until = None; y_off = 0.0; state = "lead"; end_t = None
    total = lead + periods.sum() + pause_sec + tail + (3.0 if drop else 0) + (wave[0] if wave else 0)
    n = int(total * fps)
    rep_start = lead; pause_done = False
    for i in range(n):
        t = i / fps
        # weight height (pixels up from rest)
        up = 0.0
        if state == "lead" and t >= lead: state = "reps"; rep_start = t
        if state == "reps":
            if k >= reps: state = "after"; end_t = t
            else:
                u = (t - rep_start) / periods[k]
                if u >= 1.0:
                    finishes.append(t); k += 1; rep_start = t
                    if pause_after is not None and k == pause_after and not pause_done:
                        state = "pause"; paused_until = t + pause_sec; pause_done = True
                    u = 0.0
                if state == "reps" and k < reps:
                    up = amps[k] * (0.5 - 0.5 * np.cos(2 * np.pi * u)) if shape == "sin" else amps[k] * min(1.0, min(u, 1 - u) * 4)
        if state == "pause" and t >= paused_until: state = "reps"; rep_start = t
        sway = body_sway_px * np.sin(2 * np.pi * t / 7.0)
        bobv = bob[0] * np.sin(2 * np.pi * t / bob[1])
        pend = pendulum_px * np.sin(2 * np.pi * t / 1.3)
        frame = bg.copy()
        if body_sway_px:    # a "body" strip on the left that sways sideways and a little up and down
            strip = bg[:, :200]
            M = np.float32([[1, 0, sway], [0, 1, 0.3 * sway]])
            frame[:, :200] = cv2.warpAffine(strip, M, (200, 640), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT)
        down = 0.0
        if drop and state == "after":
            down = min(1.0, (t - end_t) / 1.0) * 90.0        # the weight is put down: 90 px lower in a second
        if not (drop and state == "after" and t - end_t > 1.0 and wave):
            pass
        frame = paste(frame, wimg, walpha, start[0] + pend, start[1] - up - bobv + down)
        if wave and state == "after" and t - end_t > 2.0 and t - end_t < 2.0 + wave[0]:
            wy = 200 + wave[1] / 2 * np.sin(2 * np.pi * wave[2] * (t - end_t))
            frame = paste(frame, arm[0], arm[1], start[0] + wave[3], wy)
        gain = 1 + flicker * np.sin(2 * np.pi * t / 3.1)
        frame = np.clip(frame * gain + rng.normal(0, noise, frame.shape), 0, 255)
        buf = cv2.rotate(frame, cv2.ROTATE_90_COUNTERCLOCKWISE).astype(np.float64)
        T.append(t); F.append(blocks(buf, 64, 48).reshape(-1)); G.append(blocks(buf, 32, 24).reshape(-1))
    np.savez_compressed(f"traces/syn_{name}.npz", t=np.array(T), flow=np.array(F), grid=np.array(G), vertical="x",
                        truth=reps, finishes=np.array(finishes))
    return frame

SETS = dict(
    easy=dict(reps=30, amp_px=30, period=1.0),
    small=dict(reps=40, amp_px=8, period=1.0),
    tiny=dict(reps=40, amp_px=4, period=1.2),
    tiny_dim=dict(reps=40, amp_px=4, period=1.2, noise=5.0),
    fast=dict(reps=50, amp_px=12, period=0.5),
    slow=dict(reps=8, amp_px=40, period=4.0),
    jitter=dict(reps=30, amp_px=12, period=1.1, jitter=0.25),
    pendulum=dict(reps=30, amp_px=12, period=1.0, pendulum_px=18, body_sway_px=6),
    sway=dict(reps=30, amp_px=10, period=1.0, body_sway_px=12, flicker=0.04),
    bob=dict(reps=40, amp_px=10, period=1.0, bob=(10.0, 8.0)),
    bigbob=dict(reps=40, amp_px=10, period=1.0, bob=(25.0, 9.0)),
    pause=dict(reps=30, amp_px=12, period=1.0, pause_after=15, pause_sec=8.0),
    drop_wave=dict(reps=25, amp_px=10, period=1.0, drop=True, wave=(6.0, 90, 1.2, 0)),
    drop_wave_side=dict(reps=25, amp_px=10, period=1.0, drop=True, wave=(6.0, 120, 0.9, 90)),
    drop_shake=dict(reps=25, amp_px=10, period=1.0, drop=True, wave=(5.0, 40, 4.0, 20)),
    nothing=dict(reps=0, amp_px=0, period=1.0, lead=20.0),
    wave_only=dict(reps=0, amp_px=0, period=1.0, lead=1.0, drop=True, wave=(12.0, 100, 0.8, 40)),
    twitch=dict(reps=30, amp_px=6, period=0.8, shape="tri", noise=3.0),
)
if __name__ == "__main__":
    names = sys.argv[1:] or list(SETS)
    for nme in names:
        fr = make(nme, seed=abs(hash(nme)) % 50 if False else list(SETS).index(nme), **SETS[nme])
        if nme in ("drop_wave", "small"): cv2.imwrite(f"work/syn_{nme}.png", fr)
        print("made", nme)
