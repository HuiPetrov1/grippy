"""Reference rep counter for a stationary phone camera (forearm / wrist / grip exercises).

ONE self-contained file: feature functions, the streaming counter for one signal, two-hand tracking and
the choice of signal. Pure Python + numpy (only dot products, means and sorts, written as plain calls so a
Kotlin port is line-for-line). No scipy / sklearn. Every frame is used once, in order: fully causal.

    rc = RepCounter(aspect=0.75)        # picture width / height of the upright camera picture
    rc.begin()                          # start of a set (times below are relative to the first push after it)
    out = rc.push(t_seconds, hands, grid)
        hands: list of 0..2 arrays of 42 floats (x0,y0,...,x20,y20 of the 21 MediaPipe hand landmarks,
               0..1 of the picture), in any order
        grid : 768 uint8 = the whole picture shrunk to 32 columns x 24 rows of brightness, row-major
        -> Output(count, signal (-1..1), new_reps [Rep(finish_ms, duration_ms, amplitude_pct)], source)
    summary = rc.end()                  # end of the set: may add a last rep (see Counter.finish)
    The phone looks for hands less often than it shrinks the picture; it then calls
    rc.push_picture(t, grid) on every frame and rc.push_hands(t, hands) on the frames the hand model saw
    (push() is both at once).

How it counts (per signal; there are three signals: the whole picture, hand track A, hand track B; each is
counted twice, once as it is and once "fast": see FAST below):
  1. Each frame becomes a vector (picture: 768 normalised brightness values; hand: 20 landmarks relative
     to the wrist).
  2. Every 0.4 s the direction of greatest change over the last 6 s is found (principal axis by power
     iteration) together with its middle and range (8th..92nd percentile of the projections).
  3. LEARNING (nothing counted yet): the last <= 20 s are re-read along that axis and cut into reps (leave
     one side, reach the other, come back). Once 3 reps in a row look alike (duration and size within 2x),
     the axis is LOCKED and those reps are counted at once (retroactively, within <= 0.4 s of the 3rd).
  4. COUNTING (locked): every frame is projected on the locked axis; a rep is counted the frame the signal
     comes back to its home side, if it was long and big enough compared with the reps so far. The axis
     follows slow changes, but only while the movement is as big as usual (a pause or a hold cannot move it).
  5. The set's count is the HIGHEST count of the six counters; the signal shown and the reps reported
     follow the one that leads (the picture misses movements of a small hand; a hand track misses frames
     where the hand is not recognised, and a still helper hand never locks at all).
Times, durations and the amplitude are reported per rep; the amplitude is % of the set's usual swing.
"""
import math
import numpy as np

# ---------------------------------------------------------------------------------------------------------
# Constants. Each says what it does and how its value was chosen. "Sweep" = one-at-a-time sensitivity run
# (exp_sweep.py, logs/sweep_final_*.log) on base, drop5, ramp and pause; "same" = identical exact counts on
# all four. Values were picked on the tune clips (split "tune" in videos/labels.json); where a sweep result
# also mentions held-out clips it is reported, not used to choose. Most values are inherited from the
# previous lab runs (lab_core.P) and the draft; the sweep shows the results are flat around nearly all of them.
# ---------------------------------------------------------------------------------------------------------
GRID_W, GRID_H = 32, 24
GRID_DIM = GRID_W * GRID_H   # 768. 64x48 was measured in run 2: no gain.
HAND_DIM = 40                # x, y of landmarks 1..20 relative to the wrist (landmark 0)

BUFFER_SEC = 20.0      # history kept for retroactive counting while learning (3 slow reps must fit).
                       # Sweep: 12 s lost reps on 2 tune clips (slow sets), 30 s same.
WINDOW_SEC = 6.0       # history the axis, middle and range are learned from (draft value).
                       # Sweep: 4 s and 8 s each broke 2-4 clips across the variants.
AXIS_EVERY_SEC = 0.4   # how often the axis is re-learned (draft value). Also the longest wait between the
                       # 3rd rep and the moment the first 3 reps are confirmed.
MIN_FRAMES = 12        # fewer buffered frames than this: do not learn yet (draft value).
POWER_ITERATIONS = 6   # power-iteration rounds per learning step, warm-started from the last axis (draft).
LOW_SHARE, HIGH_SHARE = 0.08, 0.92   # percentiles that define the range: ignores 8% outliers per side (draft).
SMOOTH_SEC = 0.12      # time constant of the exponential smoothing of the signal (draft value).
                       # Sweep: 0.06 over-counted the gripper set, 0.2 lost reps on 2 clips.
RESMOOTH_FRAMES = 8    # when the axis changes, the smoothed signal is rebuilt from this many recent frames
                       # (8 frames at 15 fps = 4.4 time constants: settled). Not swept.
SWING = 0.22           # half-width of the middle band, as a share of the range: the signal must pass
                       # +-0.22 ranges from the middle to be on a side (draft value).
                       # Sweep: 0.16 put 1 clip off (pause variant), 0.28 put 2 off (ramp, pause).
MIN_REP_SEC = 0.35     # a rep whose active part (band to band) is shorter is jitter (draft value; not swept).
MAX_REP_SEC = 12.0     # a rep longer than this is two unrelated movements (draft value; not swept).
CONFIRM_REPS = 3       # alike reps in a row needed before a signal counts anything.
                       # Sweep: 2 let a negative count 2 (neg_px_banana, held-out; base and drop5);
                       # 4 lost every set of 2-3 reps (5 clips).
ALIKE_DUR = 2.0        # "alike": active durations within this ratio of each other.
                       # Sweep: 1.5 lost a 2-rep clip, 3.0 over-counted the gripper set on drop5.
ALIKE_AMP = 2.0        # "alike": swing sizes within this ratio. Sweep: 1.5 and 3.0 each 1 clip off.
MAX_GAP_SEC = 10.0     # longest rest between two reps of the learning train; the 3rd rep must also have
                       # ended this recently. Sweep: 6 and 15 same.
HOLD_SHARE = 0.5       # while locked, axis/middle/range follow the window only when its range is at least
                       # this share of the usual rep size; otherwise they are HELD, so a pause or a long hold
                       # cannot shrink the range until noise counts (the draft decays it instead).
                       # Sweep: 0.0 (always follow) broke 6 more clips in the pause variant; 0.7 same.
AXIS_KEEP_COS = 0.7    # while locked, a new axis is followed only if |cos| to the locked one is at least
                       # this (same movement). Sweep: 0.5 and 0.85 same.
RELEARN_AFTER_SEC = 12.0   # no rep for this long, a different movement (|cos| < AXIS_KEEP_COS) with a real
                           # range, and the locked movement absent: unlock and learn again; the count is kept.
                           # Sweep: 6 and 20 same (no clip changes exercise mid-set; untested in practice).
RELEARN_CONFIRM_SEC = 6.0  # ...and all that must hold for a whole window. Sweep: 0 lost the rep after the
                           # pause on 2 clips (the window right after a pause is mostly stillness); 10 same.
MIN_REL_AMP, MAX_REL_AMP = 0.4, 2.5   # while locked, a rep must swing 0.4..2.5x the usual rep.
                                      # Sweep: 0.25/0.55 same; MAX 1.8 put 2 pause clips one short, 4.0 same.
MIN_REL_DUR = 0.4      # while locked, a rep must last at least 0.4x the usual active time.
                       # Sweep: 0.3 counted 2 short re-grips in the gripper set (drop5: 18/15); 0.5 same.
TYPICAL_OF_LAST = 5    # "usual" = median of the last 5 counted reps (not swept).
ACTIVE_TO_WHOLE = 1.55 # reported duration = active (band-to-band) time x 1.55, capped by the time since the
                       # previous rep (draft value; affects only the reported duration).
PARK_FACTOR = 1.0      # end(): parked on the far side for this many usual rep times => that last swing was
                       # a rep whose return was cut off. Sweep: 0.7 same; 1.5 or off lost 1 rep (ramp).
PICTURE_MIN_RANGE = 0.05   # picture signal: window range needed to be a movement at all, in normalised picture
                           # units (1 = the whole picture's contrast). Sweep: 0.03 and 0.08 same.
HAND_MIN_RANGE = 0.15  # hand signal: window range needed, in hand lengths of RMS landmark travel (the draft's
                       # 0.06 in its own units started on jitter). Sweep: 0.06 and 0.25 same here, because
                       # the session takes the highest count; 0.15 kept still helper hands from locking in run 2.
DUPLICATE_HAND = 1.0   # two detected hands whose wrists are closer than this many (larger) hand lengths are
                       # one hand detected twice (measured 0.1..0.7 hand lengths apart on 6 clips; real
                       # second hands >= 2.2 apart); only the larger is kept. Without it a duplicate opens a
                       # second track and one hand's frames are split between two counters (ramp lost a rep).
                       # Sweep: 0 / 0.5 / 2.0 each 1 clip off on ramp.
GRID_SD_FLOOR = 4.0    # grid normalisation: contrast below 4 grey levels is treated as 4, so a dark picture's
                       # noise is not blown up to full scale (draft value; not swept).
LEAD_MARGIN = 1        # another signal takes the lead when it has this many more reps than the leader.
                       # Sweep: 2 left 2 clips one short on ramp; 1 = plain maximum.
EPS = 1e-12

# FAST counters (run 4, 2026-11-24). Small, quick reps (wrist extensions with a strap, ~1 per second, a few
# degrees) ride on slower, bigger movement (arm, body, the hanging weight): the slow counters then follow the
# slow movement (a synthetic sway 1.7x the size of 40 reps: 0 counted) or reject reps whose away part lasts
# under MIN_REP_SEC. A second counter per signal therefore sees the features minus their straight-line trend
# over the last HIGH_PASS_SEC, and counts only short reps. Removing the trend also turns each turn of a slow rep
# into a short bump, so a fast counter may lead only when it clearly sees something else: at least
# FAST_MIN_LEAD reps, FAST_RATIO times the best slow count, at an even rhythm. Picked on a 46 s burnout set of
# ~83 tiny 2-per-second partials (the fist moves ~1 pixel at 360p; 13 counted before, 64 after), a
# 1.4 s-per-rep reverse-curl set (9 of 10, by the slow picture counter) and synthetic sways; every result of
# the 21 clips x 6 variants above is unchanged. See REPORT.md "Run 4".
HIGH_PASS_SEC = 1.0    # trend window. Burnout 64 (1.0) / 47 (1.5); sway 0.6: 40 of 40 (1.0) / 26 (1.5) / 3 (2.0).
                       # Subtracting the plain mean instead of the trend left half of a slow sway: 0 of 40.
FAST_MIN_REP_SEC = 0.15   # the away part of a 2-per-second rep lasts ~0.3 s: 0.35 rejected half of them.
FAST_MAX_REP_SEC = 1.0    # longer away parts are left to the slow counters.
FAST_SMOOTH_SEC = 0.06    # 0.12 damps a 2 Hz swing by half (burnout 18 vs 36 in the first trials).
FAST_SWING = 0.10         # burnout 54 (0.15) / 64 (0.10) / 69 (0.07).
FAST_MIN_LEAD = 8         # reps a fast counter needs before it may lead (and the rhythm is judged over).
FAST_RATIO = 3.0          # ... and this many times the best slow count. Split slow reps reach 1.6-2.3x.
FAST_MAX_CV = 0.3         # ... and its last FAST_MIN_LEAD reps evenly spaced: gap spread <= 0.3 of the mean
                          # gap. The burnout and the sways: 0.07-0.14; a gripper set's squeeze/release: 0.37+.


def steady(reps):
    """The last FAST_MIN_LEAD reps came at an even rhythm."""
    if len(reps) < FAST_MIN_LEAD:
        return False
    t = [r["t"] for r in reps[-FAST_MIN_LEAD:]]
    gaps = [t[i + 1] - t[i] for i in range(len(t) - 1)]
    m = sum(gaps) / len(gaps)
    if m <= 0:
        return False
    sd = math.sqrt(sum((g - m) * (g - m) for g in gaps) / len(gaps))
    return sd <= FAST_MAX_CV * m


class Kind:
    """The limits one counter works with."""

    def __init__(self, min_rep, max_rep, smooth_sec, swing):
        self.min_rep = min_rep
        self.max_rep = max_rep
        self.smooth_sec = smooth_sec
        self.swing = swing


SLOW = Kind(MIN_REP_SEC, MAX_REP_SEC, SMOOTH_SEC, SWING)
FAST = Kind(FAST_MIN_REP_SEC, FAST_MAX_REP_SEC, FAST_SMOOTH_SEC, FAST_SWING)


class HighPass:
    """A feature vector minus the straight line that best fits the vectors pushed over the last HIGH_PASS_SEC
    (this one included), taken at its time: slow movement, even a steady drift, is removed."""

    def __init__(self):
        self.T = []
        self.X = []
        self.sum = None

    def __call__(self, t, x):
        self.T.append(t)
        self.X.append(x)
        self.sum = x.copy() if self.sum is None else self.sum + x
        while len(self.T) > 1 and t - self.T[0] > HIGH_PASS_SEC:
            self.sum = self.sum - self.X[0]
            self.T.pop(0)
            self.X.pop(0)
        n = len(self.T)
        tm = sum(self.T) / n
        xm = self.sum / n
        stt = 0.0
        stx = np.zeros(len(x))
        for tt, xx in zip(self.T, self.X):
            d = tt - tm
            stt += d * d
            stx = stx + (xx - xm) * d
        if stt <= 0:
            return x - xm
        return x - (xm + stx * ((t - tm) / stt))


def median(values):
    """Plain median (mean of the two middle values for an even count)."""
    s = sorted(values)
    n = len(s)
    if n == 0:
        return 0.0
    if n % 2 == 1:
        return float(s[n // 2])
    return 0.5 * (float(s[n // 2 - 1]) + float(s[n // 2]))


# ---------------------------------------------------------------------------------------------------------
# Features
# ---------------------------------------------------------------------------------------------------------
def grid_features(grid):
    """768 brightness bytes -> 768 floats with mean 0 and unit total length when the picture's contrast is
    normal: (v - mean) / (max(sd, 4) * sqrt(768)). Exposure / brightness changes cancel out."""
    g = np.asarray(grid, dtype=np.float64).reshape(-1)
    m = float(np.sum(g)) / GRID_DIM
    d = g - m
    sd = max(math.sqrt(float(np.dot(d, d)) / GRID_DIM), GRID_SD_FLOOR)
    return d / (sd * math.sqrt(GRID_DIM))


def hand_features(points, aspect):
    """42 landmark numbers -> 40: landmarks 1..20 minus the wrist, x multiplied by aspect so x and y are
    both in picture heights, divided by sqrt(20) so a projection range reads as RMS landmark travel.
    Not divided by hand size (the range test divides by hand length instead): a still hand stays still."""
    p = np.asarray(points, dtype=np.float64).reshape(-1)
    out = np.zeros(HAND_DIM)
    wx = p[0] * aspect
    wy = p[1]
    k = 1.0 / math.sqrt(20.0)
    for i in range(1, 21):
        out[(i - 1) * 2] = (p[i * 2] * aspect - wx) * k
        out[(i - 1) * 2 + 1] = (p[i * 2 + 1] - wy) * k
    return out


def hand_length(points, aspect):
    """Wrist (0) to the middle finger's knuckle (9), in picture heights: how big the hand looks."""
    return math.hypot((points[18] - points[0]) * aspect, points[19] - points[1])


# ---------------------------------------------------------------------------------------------------------
# Hysteresis on one number
# ---------------------------------------------------------------------------------------------------------
class Sides:
    """Which side of the middle band the signal u (centred, in ranges) is on. step() returns
    (new_side, extreme reached on the side just left) when it changes side, else None."""

    def __init__(self, swing=SWING):
        self.swing = swing
        self.side = 0
        self.ext = 0.0

    def step(self, u):
        now = 1 if u > self.swing else (-1 if u < -self.swing else 0)
        if self.side == 0:
            if now != 0:
                self.side = now
                self.ext = u
            return None
        if self.side > 0:
            self.ext = max(self.ext, u)
        else:
            self.ext = min(self.ext, u)
        if now == 0 or now == self.side:
            return None
        ev = (now, self.ext)
        self.side = now
        self.ext = u
        return ev


# ---------------------------------------------------------------------------------------------------------
# Counter for one signal
# ---------------------------------------------------------------------------------------------------------
class Counter:
    """Counts reps in one stream of feature vectors. push() may be skipped on frames where the signal
    is not available (hand not seen); time gaps are fine."""

    def __init__(self, dim, min_range, kind=SLOW):
        self.kind = kind
        self.dim = dim
        self.min_range = min_range
        self.T = []          # buffered times (<= BUFFER_SEC)
        self.X = []          # buffered feature vectors
        self.U = []          # buffered unit sizes (hand length; 1 for the picture)
        self.last_learn_at = -math.inf
        self.free_axis = None        # last learned axis (locked or not)
        # preview (not locked): the last learned movement, for the on-screen signal only
        self.pv_mean = None; self.pv_axis = None; self.pv_mid = 0.0; self.pv_range = 0.0; self.pv_smooth = None
        self.moving_ratio = 0.0      # last window range / (min_range * unit)
        # locked state
        self.locked = False
        self.axis = None; self.mean = None; self.mid = 0.0; self.range = 0.0; self.home = 0
        self.smooth = None
        self.last_t = None
        self.sides = Sides(self.kind.swing)
        self.was_home = False
        self.left_home_at = None
        self.prev_home_ext = None
        self.away_at = None
        self.typ_amp = []            # absolute swing sizes of counted reps
        self.typ_dur = []            # active durations of counted reps
        self.reps = []               # dicts: t, dur, active, amp (relative to usual), emitted_at
        self.last_rep_at = -math.inf
        self.other_since = None      # since when another movement has been seen instead of the locked one

    @property
    def count(self):
        return len(self.reps)

    def signal(self):
        """-1..1 position along the movement: -1 = home (where reps start and end), +1 = the far side.
        Before a lock (no home known yet) the sign is arbitrary. 0 when nothing moves."""
        if self.locked and self.smooth is not None and self.range > 0:
            v = -self.home * (self.smooth - self.mid) / (self.range / 2.0)
        elif self.pv_smooth is not None and self.pv_range > 0:
            v = (self.pv_smooth - self.pv_mid) / (self.pv_range / 2.0)
        else:
            return 0.0
        return max(-1.0, min(1.0, v))

    # ---- per frame ----
    def push(self, t, x, unit):
        out = []
        dt = max(t - self.last_t, 0.0) if self.last_t is not None else 0.0
        k = 1.0 - math.exp(-dt / self.kind.smooth_sec)
        self.T.append(t); self.X.append(x); self.U.append(unit)
        while len(self.T) > 2 and t - self.T[0] > BUFFER_SEC:
            self.T.pop(0); self.X.pop(0); self.U.pop(0)
        if self.locked:
            raw = float(np.dot(x - self.mean, self.axis))
            self.smooth = raw if self.smooth is None else self.smooth + (raw - self.smooth) * k
            r = self._advance(t, (self.smooth - self.mid) / self.range)
            if r is not None:
                out.append(r)
        elif self.pv_axis is not None:
            raw = float(np.dot(x - self.pv_mean, self.pv_axis))
            self.pv_smooth = raw if self.pv_smooth is None else self.pv_smooth + (raw - self.pv_smooth) * k
        self.last_t = t
        if t - self.last_learn_at >= AXIS_EVERY_SEC and len(self.T) >= MIN_FRAMES:
            self.last_learn_at = t
            out += self._learn(t)
        for r in out:
            r["emitted_at"] = t
        return out

    # ---- learning ----
    def _power_axis(self, D, warm):
        """Direction of greatest variance of the rows of D (already centred). Warm start from the last axis;
        otherwise (or if the data has nothing along it) from the frame furthest from the mean."""
        v = warm
        reseeded = warm is None
        if v is None:
            v = self._seed(D)
            if v is None:
                return None
        rnd = 0
        while rnd < POWER_ITERATIONS:
            proj = D @ v
            nxt = D.T @ proj
            norm = math.sqrt(float(np.dot(nxt, nxt)))
            if norm < EPS:
                if reseeded:
                    return None
                v = self._seed(D)
                if v is None:
                    return None
                reseeded = True
                rnd = 0
                continue
            v = nxt / norm
            rnd += 1
        return v

    @staticmethod
    def _seed(D):
        best = -1
        bd = 0.0
        for i in range(len(D)):
            d = float(np.dot(D[i], D[i]))
            if d > bd:
                bd = d
                best = i
        if best < 0 or bd < 1e-18:
            return None
        return D[best] / math.sqrt(bd)

    def _series(self, mean, axis, mid, rng, t_from):
        """The buffered frames after t_from, projected, smoothed (fresh), centred and scaled: (t, u)."""
        out = []
        sm = None
        lt = None
        for t, x in zip(self.T, self.X):
            if t <= t_from:
                continue
            raw = float(np.dot(x - mean, axis))
            if sm is None:
                sm = raw
            else:
                sm += (raw - sm) * (1.0 - math.exp(-(t - lt) / self.kind.smooth_sec))
            lt = t
            out.append((t, (sm - mid) / rng))
        return out, sm

    def _cycles(self, series, home):
        """Reps in a series: leave the home side, reach the other side, come back. If the series starts in
        the middle band and first goes to the far side, the first arrival home is a rep too."""
        sides = Sides(self.kind.swing)
        reps = []
        left = None
        prev_ext = None
        was_home = False
        neutral_start = None
        for t, u in series:
            if neutral_start is None:
                neutral_start = abs(u) <= self.kind.swing
            at_home = u * home > self.kind.swing
            if was_home and not at_home:
                left = t
            was_home = at_home
            had_side = sides.side
            ev = sides.step(u)
            if had_side == 0 and sides.side == -home and neutral_start:
                left = t
                prev_ext = None
            if ev is None:
                continue
            now, ext = ev
            if now != home:
                prev_ext = ext
            elif left is not None:
                amp = abs(ext - prev_ext) if prev_ext is not None else 2.0 * abs(ext)
                reps.append(dict(t=t, start=left, active=t - left, amp=amp))
                left = None
        return reps

    @staticmethod
    def _alike_run(reps):
        """Longest run of mutually alike reps ending with the last one."""
        if not reps:
            return []
        run = [reps[-1]]
        for r in reversed(reps[:-1]):
            ok = run[0]["start"] - r["t"] <= MAX_GAP_SEC
            for q in run:
                if max(r["active"], q["active"]) / max(min(r["active"], q["active"]), 1e-3) > ALIKE_DUR:
                    ok = False
                if max(r["amp"], q["amp"]) / max(min(r["amp"], q["amp"]), 1e-6) > ALIKE_AMP:
                    ok = False
            if not ok:
                break
            run.insert(0, r)
        return run

    def _learn(self, t):
        k0 = 0
        while self.T[k0] < t - WINDOW_SEC:
            k0 += 1
        W = np.array(self.X[k0:])
        n = len(W)
        if n < MIN_FRAMES:
            return []
        mean = W.mean(axis=0)
        D = W - mean
        v = self._power_axis(D, self.free_axis)
        if v is None:
            return []
        if self.free_axis is not None and float(np.dot(self.free_axis, v)) < 0:
            v = -v
        self.free_axis = v
        proj = sorted(float(p) for p in D @ v)
        lo = proj[min(n - 1, int(n * LOW_SHARE))]
        hi = proj[min(n - 1, int(n * HIGH_SHARE))]
        rng = hi - lo
        mid = (hi + lo) / 2.0
        unit = median(self.U[k0:])
        need = self.min_range * unit
        self.moving_ratio = rng / need if need > 0 else 0.0
        if not self.locked:
            return self._try_lock(t, mean, v, mid, rng, need)
        # locked: follow the same movement, only while it is really moving
        typ = median(self.typ_amp[-TYPICAL_OF_LAST:])
        dot = float(np.dot(v, self.axis))
        if abs(dot) >= AXIS_KEEP_COS and rng >= HOLD_SHARE * typ:
            if dot < 0:
                v = -v
                mid = -mid
            self.axis = v; self.mean = mean; self.mid = mid; self.range = rng
            self.smooth = self._resmooth(mean, v)
        elif t - self.last_rep_at > RELEARN_AFTER_SEC and rng >= need and abs(dot) < AXIS_KEEP_COS:
            # Something else moves and no rep for a while. Unlock only if the locked movement itself is
            # absent from the window: right after a pause the window mixes stillness and the resumed reps,
            # which tilts the learned axis although the old movement is back.
            old = sorted(float(p) for p in D @ self.axis)
            old_rng = old[min(n - 1, int(n * HIGH_SHARE))] - old[min(n - 1, int(n * LOW_SHARE))]
            if old_rng < HOLD_SHARE * typ:
                if self.other_since is None:
                    self.other_since = t
                if t - self.other_since >= RELEARN_CONFIRM_SEC:
                    self.locked = False      # a different movement took over: learn it again, keep the count
                    self.pv_axis = None
                    self.other_since = None
                return []
        self.other_since = None
        return []

    def _resmooth(self, mean, axis):
        """Smoothed projection of the last RESMOOTH_FRAMES frames on a new axis, so the signal does not
        jump when the axis is re-learned."""
        sm = None
        lt = None
        for tt, x in zip(self.T[-RESMOOTH_FRAMES:], self.X[-RESMOOTH_FRAMES:]):
            raw = float(np.dot(x - mean, axis))
            sm = raw if sm is None else sm + (raw - sm) * (1.0 - math.exp(-(tt - lt) / self.kind.smooth_sec))
            lt = tt
        return sm

    def _try_lock(self, t, mean, v, mid, rng, need):
        if rng < need or rng <= 0:
            self.pv_axis = None
            return []
        # preview of the latest movement, for the on-screen signal only
        self.pv_mean = mean; self.pv_axis = v; self.pv_mid = mid; self.pv_range = rng
        self.pv_smooth = self._resmooth(mean, v)
        series, sm = self._series(mean, v, mid, rng, self.last_rep_at)
        best = None
        for home in (1, -1):
            reps = [r for r in self._cycles(series, home) if self.kind.min_rep <= r["active"] <= self.kind.max_rep]
            run = self._alike_run(reps)
            if len(run) >= CONFIRM_REPS and t - run[-1]["t"] <= MAX_GAP_SEC:
                if best is None or run[0]["start"] < best[1][0]["start"]:
                    best = (home, run)
        if best is None:
            return []
        home, run = best
        self.locked = True
        self.home = home; self.axis = v; self.mean = mean; self.mid = mid; self.range = rng
        for r in run:
            self.typ_amp.append(r["amp"] * rng)
            self.typ_dur.append(r["active"])
        out = [self._emit(r["t"], r["active"], r["amp"] * rng) for r in run]
        # bring the live state machine to where the replay is now
        self.sides = Sides(self.kind.swing); self.smooth = sm; self.left_home_at = None; self.was_home = False
        self.prev_home_ext = None; self.away_at = None
        for tt, u in series:
            if tt > run[-1]["t"]:
                r = self._advance(tt, u)
                if r is not None:
                    out.append(r)
        if self.sides.side == 0:
            self.sides.side = home
        return out

    # ---- counting ----
    def _emit(self, t, active, amp_abs):
        typ = median(self.typ_amp[-TYPICAL_OF_LAST:]) if self.typ_amp else amp_abs
        dur = min(t - self.last_rep_at, active * ACTIVE_TO_WHOLE)
        r = dict(t=t, dur=dur, active=active, amp=amp_abs / typ if typ > 0 else 0.0)
        self.reps.append(r)
        self.last_rep_at = t
        return r

    def _advance(self, t, u):
        home = self.home
        at_home = u * home > self.kind.swing
        if self.was_home and not at_home:
            self.left_home_at = t
        self.was_home = at_home
        ev = self.sides.step(u)
        if ev is None:
            return None
        now, ext = ev
        if now != home:
            self.prev_home_ext = ext
            self.away_at = t
            return None
        self.away_at = None
        if self.left_home_at is None or self.prev_home_ext is None:
            return None
        active = t - self.left_home_at
        amp_abs = abs(ext - self.prev_home_ext) * self.range
        typ_a = median(self.typ_amp[-TYPICAL_OF_LAST:])
        typ_d = median(self.typ_dur[-TYPICAL_OF_LAST:])
        if active < max(self.kind.min_rep, MIN_REL_DUR * typ_d) or active > self.kind.max_rep:
            return None
        if not (MIN_REL_AMP * typ_a <= amp_abs <= MAX_REL_AMP * typ_a):
            return None
        self.typ_amp.append(amp_abs)
        self.typ_dur.append(active)
        return self._emit(t, active, amp_abs)

    def finish(self, t):
        """End of the set: if the signal went to the far side and stayed there for a whole usual rep, the
        set ended there and home was guessed on the wrong side: that last swing is a rep."""
        if not self.locked or self.away_at is None or not self.typ_dur:
            return None
        typ_d = median(self.typ_dur[-TYPICAL_OF_LAST:])
        if t - self.away_at < PARK_FACTOR * typ_d:
            return None
        r = dict(t=self.away_at, dur=typ_d * ACTIVE_TO_WHOLE, active=typ_d, amp=1.0, emitted_at=t)
        self.reps.append(r)
        self.last_rep_at = self.away_at
        self.away_at = None
        return r


# ---------------------------------------------------------------------------------------------------------
# The weight: vertical movement measured from the picture (run 5, 2026-11-29)
# ---------------------------------------------------------------------------------------------------------
# On the user's real sets no hand was ever found (a strap over the knuckles, the phone a few steps away), so
# everything hung on the whole-picture counter: it follows ANY change of brightness, has no idea where the
# movement is or which way it goes, and needs the movement to be a real share of the whole picture's contrast
# (a small hanging weight was not: a supination set counted 0). What the exercises have in common is a weight
# hanging from a strap that goes UP AND DOWN. So: measure how far the picture's contents move vertically, tile
# by tile (FlowField), find the tiles that move together (the weight, the strap, the hand), and count each rise
# and return of that one number (WeightCounter). Sideways movement (the weight swinging like a pendulum) is
# not measured at all, and movement anywhere else in the picture does not reach the number.
FLOW_W, FLOW_H = 64, 48      # the picture for this: 64 x 48 brightness values in the camera buffer's orientation
FLOW_DIM = FLOW_W * FLOW_H   # (each the average of its 10 x 10 pixels at 640 x 480)
TILE = 8                     # a tile is 8 x 8 cells; tiles overlap by half
TILE_STEP = 4
TILES_X = (FLOW_W - TILE) // TILE_STEP + 1   # 15
TILES_Y = (FLOW_H - TILE) // TILE_STEP + 1   # 11
TILES = TILES_X * TILES_Y                    # 165
FLOW_BLUR = 1          # how many times the picture is blurred (1 2 1) before movement is measured
FLOW_SD_FLOOR = 4.0    # like GRID_SD_FLOOR: a dark picture's noise is not blown up to full scale
FLOW_LAMBDA = 0.02     # added to a tile's squared gradients, per cell: a tile without edges reports ~no movement
FLOW_BIG = 0.7         # cells per frame above which the half-size picture's (coarser, longer-reaching) answer is used
FLOW_MAX_GAP_SEC = 0.25   # frames further apart than this are not compared (the camera stalled): no movement

W_BUFFER_SEC = 20.0    # as BUFFER_SEC
W_WINDOW_SEC = 6.0     # as WINDOW_SEC
W_MIN_RANGE = 0.12     # cells the weight must travel (after removing the window's drift) to be a movement at all
W_TOGETHER = 0.7       # the followed tiles must move the same way: |sum of their weights| / sum of |weights|.
                       # A weight being lifted: 0.74-1.0 on every clip and made-up set. A weight only swinging
                       # sideways reads as its two ends going opposite ways (0.0-0.45), as does a turning plate.
W_ZIG = 0.3            # a turn counts once the signal has come back this share of the usual swing
W_RETURN = 0.5         # ...and a rep counts once it has come back this share of its own rise
W_START = 0.25         # a rep starts when the signal has left its low point by this share of W_ZIG's step
W_MIN_REP_SEC = 0.25   # a rise and return quicker than this is a shake, not a rep
W_MAX_REP_SEC = 15.0
W_MIN_REL_AMP, W_MAX_REL_AMP = 0.4, 2.5   # as MIN_REL_AMP / MAX_REL_AMP
W_MIN_REL_DUR, W_MAX_REL_DUR = 0.4, 3.0   # a rep lasts 0.4..3 x the usual one (a grinding last rep is slower)
W_MIN_REL_SHARE = 0.5  # share of all vertical movement in the picture that is the followed movement, during a
                       # rep: at least half the usual share. Waving the arm about after the weight is down moves
                       # the picture a lot and the followed tiles little.
W_GAP_FACTOR = 3.0     # a rep that comes later than this many usual rep-to-rep times (and W_GAP_MIN_SEC) after
W_GAP_MIN_SEC = 2.5    # the one before is held back until another follows in time: a lone movement after the set
                       # (the weight put down, the hand taken away) is not a rep.
W_LEAVE = 2.5          # the followed position goes this many usual swings below where the last rep started, or
                       # this many above where it peaked: the weight was put down or carried off. Counting
                       # stops until the same movement (place, size, pace) is seen again, for W_RETURN_REPS
                       # reps (1.5 also fired on reps riding a slow bob twice their size).
W_RETURN_REPS = 5      # after the weight left, this many alike reps are needed, not CONFIRM_REPS: an arm waved
                       # about where the weight hung looks the same to the tiles, but rarely 5 times alike.
W_SCALES = (1.0, 0.5, 0.25)   # while learning, the usual swing is not known: the window's travel is tried first,
                       # then half and a quarter of it (reps riding a slow bob of the arm are a fraction of
                       # the travel). The first that gives CONFIRM_REPS alike reps is used.
W_SAME_PLACE = 0.5     # "the same place": the tiles' shares of the old and the new movement overlap this much
                       # (cosine of the absolute weights).
W_RELEARN_FACTOR = 5.0   # no rep for this many usual rep-to-rep times (and W_RELEARN_MIN_SEC) while something
W_RELEARN_MIN_SEC = 5.0  # moves: learn again where the movement is (the count is kept).


def flow_normalise(grid):
    """FLOW_DIM brightness bytes -> FLOW_H x FLOW_W floats, mean 0, in units of the picture's contrast."""
    g = np.asarray(grid, dtype=np.float64).reshape(FLOW_H, FLOW_W)
    d = g - float(np.sum(g)) / FLOW_DIM
    sd = max(math.sqrt(float(np.sum(d * d)) / FLOW_DIM), FLOW_SD_FLOOR)
    d = d / sd
    for _ in range(FLOW_BLUR):
        d = _blur(d)
    return d


def _blur(a):
    """Each value becomes (1 2 1) / 4 of itself and its neighbours, across and then down (the edge value
    stands in for a missing neighbour). A strap or the edge of a plate is thinner than a cell: unblurred, a
    sideways swing of it reads as up-and-down movement at its ends."""
    p = np.pad(a, ((0, 0), (1, 1)), mode="edge")
    a = 0.25 * p[:, :-2] + 0.5 * p[:, 1:-1] + 0.25 * p[:, 2:]
    p = np.pad(a, ((1, 1), (0, 0)), mode="edge")
    return 0.25 * p[:-2, :] + 0.5 * p[1:-1, :] + 0.25 * p[2:, :]


def _tile_sums(a, tile, step):
    """Sum of a over every tile x tile window at the given step -> (rows, cols). (Written with running
    totals for speed; it is the plain sum of each window.)"""
    rows = (a.shape[0] - tile) // step + 1
    cols = (a.shape[1] - tile) // step + 1
    c = np.zeros((a.shape[0] + 1, a.shape[1] + 1))
    c[1:, 1:] = np.cumsum(np.cumsum(a, axis=0), axis=1)
    r0 = np.arange(rows)[:, None] * step
    c0 = np.arange(cols)[None, :] * step
    return c[r0 + tile, c0 + tile] - c[r0, c0 + tile] - c[r0 + tile, c0] + c[r0, c0]


def _lucas_kanade(prev, cur, tile, step):
    """How far each tile's contents moved from prev to cur, in cells: (right, down). Least squares on
    brightness constancy (Lucas-Kanade): gradients of the two pictures' average, their difference in time."""
    a = 0.5 * (prev + cur)
    ix = np.zeros_like(a)
    iy = np.zeros_like(a)
    ix[:, 1:-1] = (a[:, 2:] - a[:, :-2]) / 2.0
    iy[1:-1, :] = (a[2:, :] - a[:-2, :]) / 2.0
    it = cur - prev
    lam = FLOW_LAMBDA * tile * tile
    sxx = _tile_sums(ix * ix, tile, step) + lam
    syy = _tile_sums(iy * iy, tile, step) + lam
    sxy = _tile_sums(ix * iy, tile, step)
    sxt = _tile_sums(ix * it, tile, step)
    syt = _tile_sums(iy * it, tile, step)
    det = sxx * syy - sxy * sxy
    return -(syy * sxt - sxy * syt) / det, -(sxx * syt - sxy * sxt) / det


def _half(a):
    """The picture at half size: each value the mean of 2 x 2."""
    return 0.25 * (a[0::2, 0::2] + a[1::2, 0::2] + a[0::2, 1::2] + a[1::2, 1::2])


class FlowField:
    """Per frame: how fast each tile's contents move along the picture's vertical, in cells per second
    (TILES numbers, row-major over the buffer's tiles). vertical_is_x: the camera buffer's x axis is the upright
    picture's vertical (a phone standing upright: the buffer is the picture turned a quarter)."""

    def __init__(self, vertical_is_x):
        self.vertical_is_x = vertical_is_x
        self.prev = None
        self.prev_t = None

    def push(self, t, grid):
        """-> TILES floats, or None for the first frame (nothing to compare with)."""
        cur = flow_normalise(grid)
        prev, prev_t = self.prev, self.prev_t
        self.prev = cur
        self.prev_t = t
        if prev is None:
            return None
        dt = t - prev_t
        if dt <= 0 or dt > FLOW_MAX_GAP_SEC:
            return np.zeros(TILES)
        uf, vf = _lucas_kanade(prev, cur, TILE, TILE_STEP)
        uc, vc = _lucas_kanade(_half(prev), _half(cur), TILE // 2, TILE_STEP // 2)
        # per tile: the fine answer, unless the coarse one says it moved more than FLOW_BIG cells
        big = np.maximum(np.abs(uc), np.abs(vc)) * 2.0 > FLOW_BIG
        d = np.where(big, uc * 2.0, uf) if self.vertical_is_x else np.where(big, vc * 2.0, vf)
        return (d / dt).reshape(-1)


class Zig:
    """Rises and returns of one number: a rep is a rise of at least W_ZIG x the usual swing above the lowest
    point since the last rep, followed by coming back at least that much and W_RETURN of the rise (of the
    usual swing, if the rise was bigger: the whole thing may have moved up with it). The level itself does
    not matter, so a slow drift or sway of the whole thing does not either."""

    def __init__(self):
        self.rising = False
        self.low = None; self.low_t = 0.0; self.low_ea = 0.0; self.low_et = 0.0
        self.high = 0.0

    def step(self, t, y, usual, ea, et):
        """usual: the usual swing. ea, et: running totals of the followed movement's energy and of all
        movement's energy.
        -> None, or the rep that just ended: dict(t, start, amp, dur, share)."""
        if self.low is None or (not self.rising and y < self.low):
            self.low = y; self.low_t = t; self.low_ea = ea; self.low_et = et
            return None
        delta = W_ZIG * usual
        if not self.rising:
            if y <= self.low + W_START * delta:
                # still down there (resting, or just turning): the rep has not started yet
                self.low_t = t; self.low_ea = ea; self.low_et = et
            elif y >= self.low + delta:
                self.rising = True
                self.high = y
            return None
        if y > self.high:
            self.high = y
            return None
        rise = self.high - self.low
        if self.high - y < max(delta, W_RETURN * min(rise, usual)):
            return None
        ev = dict(t=t, start=self.low_t, amp=rise, dur=t - self.low_t, low=self.low,
                  share=(ea - self.low_ea) / max(et - self.low_et, EPS))
        self.rising = False
        self.low = y; self.low_t = t; self.low_ea = ea; self.low_et = et
        return ev


class WeightCounter:
    """Counts reps in the tiles' vertical speeds (FlowField). Like Counter: learns which tiles move together
    (the direction of greatest movement among the tile speeds of the last W_WINDOW_SEC), holds back until
    CONFIRM_REPS alike reps, then counts each rise and return live."""

    def __init__(self):
        self.T = []; self.V = []
        self.last_t = None
        self.last_learn_at = -math.inf
        self.free_axis = None
        self.locked = False
        self.ever_locked = False
        self.axis = None; self.scale = 1.0; self.home = 1
        self.y = 0.0                 # the followed position, cells, rising = away from home
        self.ea = 0.0; self.et = 0.0
        self.zig = Zig()
        self.typ_amp = []; self.typ_dur = []; self.typ_share = []; self.typ_gap = []
        self.base = 0.0              # where the last counted rep started
        self.was_axis = None         # the movement that was being counted before counting stopped
        self.left = False            # ...and it stopped because the weight left
        self.reps = []
        self.last_rep_at = -math.inf
        self.pending = None
        self.window_range = 0.0      # last learned window's travel, cells
        self.pv_axis = None; self.pv_scale = 1.0; self.pv_y = 0.0; self.pv_low = 0.0; self.pv_range = 0.0

    @property
    def count(self):
        return len(self.reps)

    def signal(self):
        """-1 (home) .. 1 (the far side) of the followed movement, for display."""
        if self.locked and self.typ_amp and self.zig.low is not None:
            typ = median(self.typ_amp[-TYPICAL_OF_LAST:])
            if typ > 0:
                return max(-1.0, min(1.0, 2.0 * (self.y - self.zig.low) / typ - 1.0))
        if self.pv_axis is not None and self.pv_range > 0:
            return max(-1.0, min(1.0, 2.0 * (self.pv_y - self.pv_low) / self.pv_range - 1.0))
        return 0.0

    def weights(self):
        """How much each tile belongs to the followed movement, 0..1 (for showing where it looks)."""
        a = self.axis if self.locked else self.pv_axis
        if a is None:
            return None
        m = float(np.max(np.abs(a)))
        return np.abs(a) / m if m > 0 else None

    # ---- per frame ----
    def push(self, t, v):
        out = []
        dt = max(t - self.last_t, 0.0) if self.last_t is not None else 0.0
        self.last_t = t
        self.T.append(t); self.V.append(v)
        while len(self.T) > 2 and t - self.T[0] > W_BUFFER_SEC:
            self.T.pop(0); self.V.pop(0)
        if self.locked:
            q = float(np.dot(self.axis, v))
            self.y += self.home * q / self.scale * dt
            self.ea += q * q * dt
            self.et += float(np.dot(v, v)) * dt
            typ = median(self.typ_amp[-TYPICAL_OF_LAST:])
            if self.y < self.base - W_LEAVE * typ or self.y > self.base + (1.0 + W_LEAVE) * typ:
                self._unlock()           # the weight left: put down, or carried off
                self.left = True
            else:
                out += self._advance(t)
        elif self.pv_axis is not None:
            self.pv_y += float(np.dot(self.pv_axis, v)) / self.pv_scale * dt
        if t - self.last_learn_at >= AXIS_EVERY_SEC and len(self.T) >= MIN_FRAMES:
            self.last_learn_at = t
            out += self._learn(t)
        for r in out:
            r["emitted_at"] = t
        return out

    # ---- learning ----
    def _power_axis(self, W, warm):
        """Direction of greatest movement among the rows of W (speeds: not centred). Warm start from the
        last axis; otherwise from the frame with the most movement."""
        v = warm
        reseeded = warm is None
        if v is None:
            v = Counter._seed(W)
            if v is None:
                return None
        rnd = 0
        while rnd < POWER_ITERATIONS:
            nxt = W.T @ (W @ v)
            norm = math.sqrt(float(np.dot(nxt, nxt)))
            if norm < EPS:
                if reseeded:
                    return None
                v = Counter._seed(W)
                if v is None:
                    return None
                reseeded = True
                rnd = 0
                continue
            v = nxt / norm
            rnd += 1
        return v

    def _series(self, axis, scale, t_from):
        """The buffered frames after t_from as (t, position, energy on the axis so far, all energy so far)."""
        out = []
        y = 0.0; ea = 0.0; et = 0.0
        lt = None
        for t, v in zip(self.T, self.V):
            if t <= t_from:
                lt = t
                continue
            dt = t - lt if lt is not None else 0.0
            lt = t
            q = float(np.dot(axis, v))
            y += q / scale * dt
            ea += q * q * dt
            et += float(np.dot(v, v)) * dt
            out.append((t, y, ea, et))
        return out

    @staticmethod
    def _travel(series, t_from):
        """How far the position travels after t_from once its straight-line drift is taken out
        (LOW_SHARE..HIGH_SHARE percentiles)."""
        pts = [(t, y) for t, y, _, _ in series if t >= t_from]
        n = len(pts)
        if n < 3:
            return 0.0
        tm = sum(p[0] for p in pts) / n
        ym = sum(p[1] for p in pts) / n
        stt = sum((p[0] - tm) * (p[0] - tm) for p in pts)
        sty = sum((p[0] - tm) * (p[1] - ym) for p in pts)
        slope = sty / stt if stt > 0 else 0.0
        res = sorted(p[1] - ym - slope * (p[0] - tm) for p in pts)
        return res[min(n - 1, int(n * HIGH_SHARE))] - res[min(n - 1, int(n * LOW_SHARE))]

    @staticmethod
    def _alike_run(reps):
        if not reps:
            return []
        run = [reps[-1]]
        for r in reversed(reps[:-1]):
            ok = run[0]["start"] - r["t"] <= MAX_GAP_SEC
            for q in run:
                if max(r["dur"], q["dur"]) / max(min(r["dur"], q["dur"]), 1e-3) > ALIKE_DUR:
                    ok = False
                if max(r["amp"], q["amp"]) / max(min(r["amp"], q["amp"]), 1e-6) > ALIKE_AMP:
                    ok = False
            if not ok:
                break
            run.insert(0, r)
        return run

    def _learn(self, t):
        k0 = 0
        while self.T[k0] < t - W_WINDOW_SEC:
            k0 += 1
        W = np.array(self.V[k0:])
        if len(W) < MIN_FRAMES:
            return []
        v = self._power_axis(W, self.free_axis)
        if v is None:
            return []
        if self.free_axis is not None and float(np.dot(self.free_axis, v)) < 0:
            v = -v
        self.free_axis = v
        scale = float(np.sum(np.abs(v)))
        if scale <= 0:
            return []
        together = abs(float(np.sum(v))) / scale >= W_TOGETHER
        if not self.locked:
            if not together:
                self.pv_axis = None
                return []
            return self._try_lock(t, v, scale)
        typ = median(self.typ_amp[-TYPICAL_OF_LAST:])
        dot = float(np.dot(v, self.axis))
        travel = self._travel(self._series(v, scale, t - W_WINDOW_SEC), t - W_WINDOW_SEC)
        self.window_range = travel
        if abs(dot) >= AXIS_KEEP_COS and travel >= HOLD_SHARE * typ and together:
            # the same movement, still going: follow it (the position carries on: it is summed speed)
            self.axis = v if dot > 0 else -v
            self.scale = scale
            return []
        gap = median(self.typ_gap[-TYPICAL_OF_LAST:]) if self.typ_gap else median(self.typ_dur[-TYPICAL_OF_LAST:])
        if t - self.last_rep_at > max(W_RELEARN_MIN_SEC, W_RELEARN_FACTOR * gap) and travel >= W_MIN_RANGE:
            self._unlock()               # something moves and it is not being counted: learn again
        return []

    def _unlock(self):
        """Stop counting (the count is kept) until the movement is found again."""
        self.was_axis = self.axis
        self.locked = False
        self.pv_axis = None
        self.pending = None

    def _try_lock(self, t, v, scale):
        series = self._series(v, scale, self.last_rep_at)
        travel = self._travel(series, t - W_WINDOW_SEC)
        self.window_range = travel
        if travel < W_MIN_RANGE or not series:
            self.pv_axis = None
            return []
        # preview of the latest movement, for the on-screen signal only
        self.pv_axis = v; self.pv_scale = scale; self.pv_range = travel
        self.pv_y = series[-1][1]
        self.pv_low = min(y for tt, y, _, _ in series if tt >= t - W_WINDOW_SEC)
        was = median(self.typ_dur[-TYPICAL_OF_LAST:]) if self.typ_dur else None
        if self.was_axis is not None:
            # after a break only the movement that was being counted: the same place...
            a = np.abs(v); b = np.abs(self.was_axis)
            if float(np.dot(a, b)) / max(math.sqrt(float(np.dot(a, a)) * float(np.dot(b, b))), EPS) < W_SAME_PLACE:
                return []
        need = W_RETURN_REPS if self.left else CONFIRM_REPS
        best = None
        for share in W_SCALES:
            usual = share * travel
            for home in (1, -1):
                zig = Zig()
                reps = []
                for tt, y, ea, et in series:
                    ev = zig.step(tt, home * y, usual, ea, et)
                    if ev is not None and W_MIN_REP_SEC <= ev["dur"] <= W_MAX_REP_SEC:
                        reps.append(ev)
                run = self._alike_run(reps)
                if len(run) < need or t - run[-1]["t"] > MAX_GAP_SEC:
                    continue
                if median([r["amp"] for r in run]) < W_MIN_RANGE:
                    continue             # (a smaller scale found wiggles, not reps)
                if was is not None:
                    # ...the same pace and the same size
                    d = median([r["dur"] for r in run])
                    if max(d, was) / max(min(d, was), 1e-3) > W_MAX_REL_DUR:
                        continue
                    a = median([r["amp"] for r in run])
                    wa = median(self.typ_amp[-TYPICAL_OF_LAST:])
                    if max(a, wa) / max(min(a, wa), 1e-6) > W_MAX_REL_AMP:
                        continue
                if best is None or run[0]["start"] < best[1][0]["start"]:
                    best = (home, run, zig)
            if best is not None:
                break
        if best is None:
            return []
        home, run, zig = best
        self.locked = True
        self.ever_locked = True
        self.axis = v; self.scale = scale; self.home = home
        self.zig = zig
        self.y = home * series[-1][1]; self.ea = series[-1][2]; self.et = series[-1][3]
        self.base = run[-1]["low"]
        self.pending = None
        self.left = False
        out = []
        for r in run:
            self.typ_amp.append(r["amp"]); self.typ_dur.append(r["dur"]); self.typ_share.append(r["share"])
            if self.reps:
                self.typ_gap.append(r["t"] - self.last_rep_at)
            out.append(self._emit(r))
        return out

    # ---- counting ----
    def _emit(self, r):
        typ = median(self.typ_amp[-TYPICAL_OF_LAST:]) if self.typ_amp else r["amp"]
        rep = dict(t=r["t"], dur=min(r["t"] - self.last_rep_at, r["dur"]), active=r["dur"],
                   amp=r["amp"] / typ if typ > 0 else 0.0)
        self.reps.append(rep)
        self.last_rep_at = r["t"]
        return rep

    def _advance(self, t):
        typ_a = median(self.typ_amp[-TYPICAL_OF_LAST:])
        ev = self.zig.step(t, self.y, typ_a, self.ea, self.et)
        if ev is None:
            return []
        typ_d = median(self.typ_dur[-TYPICAL_OF_LAST:])
        typ_s = median(self.typ_share[-TYPICAL_OF_LAST:])
        if ev["dur"] < max(W_MIN_REP_SEC, W_MIN_REL_DUR * typ_d) or ev["dur"] > min(W_MAX_REP_SEC, W_MAX_REL_DUR * typ_d):
            return []
        if not (W_MIN_REL_AMP * typ_a <= ev["amp"] <= W_MAX_REL_AMP * typ_a):
            return []
        if ev["share"] < W_MIN_REL_SHARE * typ_s:
            return []
        gap = median(self.typ_gap[-TYPICAL_OF_LAST:]) if self.typ_gap else typ_d
        wait = max(W_GAP_MIN_SEC, W_GAP_FACTOR * gap)
        if self.pending is not None:
            first = self.pending
            self.pending = None
            if ev["t"] - first["t"] <= wait:
                return [self._count(first), self._count(ev)]
        if ev["t"] - self.last_rep_at > wait:
            self.pending = ev            # a lone movement after a break: wait for the next one
            return []
        return [self._count(ev)]

    def _count(self, ev):
        self.base = ev["low"]
        self.typ_amp.append(ev["amp"]); self.typ_dur.append(ev["dur"]); self.typ_share.append(ev["share"])
        self.typ_gap.append(ev["t"] - self.last_rep_at)
        return self._emit(ev)


# ---------------------------------------------------------------------------------------------------------
# Two hand tracks
# ---------------------------------------------------------------------------------------------------------
class HandTracks:
    """Keeps up to two hands apart by wrist continuity (|dx|*aspect + |dy| to the last wrist of each track).
    A second track is opened only when two clearly separate hands are seen in the same frame. Tracks are never forgotten:
    a hand that comes back is given to the nearest track."""

    def __init__(self, aspect):
        self.aspect = aspect
        self.last = [None, None]

    def _d(self, k, p):
        return abs(p[0] - self.last[k][0]) * self.aspect + abs(p[1] - self.last[k][1])

    def assign(self, hands):
        """-> [(track index, points)]"""
        det = [np.asarray(h, dtype=np.float64).reshape(-1) for h in hands[:2]]
        if not det:
            return []
        if len(det) == 2:
            la = hand_length(det[0], self.aspect)
            lb = hand_length(det[1], self.aspect)
            gap = abs(det[0][0] - det[1][0]) * self.aspect + abs(det[0][1] - det[1][1])
            if gap < DUPLICATE_HAND * max(la, lb):
                det = [det[0]] if la >= lb else [det[1]]
        if len(det) == 2:
            a, b = det
            if self.last[0] is None and self.last[1] is None:
                asg = [(0, a), (1, b)]
            elif self.last[1] is None:
                asg = [(0, a), (1, b)] if self._d(0, a) <= self._d(0, b) else [(0, b), (1, a)]
            elif self.last[0] is None:
                asg = [(1, a), (0, b)] if self._d(1, a) <= self._d(1, b) else [(1, b), (0, a)]
            else:
                same = self._d(0, a) + self._d(1, b)
                swap = self._d(0, b) + self._d(1, a)
                asg = [(0, a), (1, b)] if same <= swap else [(0, b), (1, a)]
        else:
            p = det[0]
            if self.last[1] is None:
                kk = 0
            elif self.last[0] is None:
                kk = 1
            else:
                kk = 0 if self._d(0, p) <= self._d(1, p) else 1
            asg = [(kk, p)]
        for kk, p in asg:
            self.last[kk] = (p[0], p[1])
        return asg


# ---------------------------------------------------------------------------------------------------------
# The session: three signals, the leading one is reported
# ---------------------------------------------------------------------------------------------------------
class Rep:
    def __init__(self, finish_ms, duration_ms, amplitude_pct):
        self.finish_ms = finish_ms
        self.duration_ms = duration_ms
        self.amplitude_pct = amplitude_pct

    def as_list(self):
        return [self.finish_ms, self.duration_ms, self.amplitude_pct]

    def __repr__(self):
        return f"Rep({self.finish_ms} ms, {self.duration_ms} ms, {self.amplitude_pct}%)"


class Output:
    """count: reps so far; signal: -1 (home) .. +1 (far side) of the followed signal, for display;
    new_reps: reps reported with this frame (the first 3 arrive together); source: which signal leads."""
    def __init__(self, count, signal, new_reps, source):
        self.count = count
        self.signal = signal
        self.new_reps = new_reps
        self.source = source


SOURCES = ("picture", "hand A", "hand B", "picture fast", "hand A fast", "hand B fast", "weight")
WEIGHT = 6   # index of the weight counter among the sources


class RepCounter:
    def __init__(self, aspect=0.75, vertical_is_x=True):
        self.aspect = aspect
        self.vertical_is_x = vertical_is_x   # see FlowField
        self.begin()

    def begin(self):
        """Start a set. Everything learned before is forgotten."""
        self.counters = [Counter(GRID_DIM, PICTURE_MIN_RANGE),
                         Counter(HAND_DIM, HAND_MIN_RANGE),
                         Counter(HAND_DIM, HAND_MIN_RANGE),
                         Counter(GRID_DIM, PICTURE_MIN_RANGE, FAST),
                         Counter(HAND_DIM, HAND_MIN_RANGE, FAST),
                         Counter(HAND_DIM, HAND_MIN_RANGE, FAST)]
        self.high_pass = [HighPass(), HighPass(), HighPass()]
        self.flow = FlowField(self.vertical_is_x)
        self.weight = WeightCounter()
        self.tracks = HandTracks(self.aspect)
        self.t0 = None
        self.t_last = 0.0
        self.lead = 0                 # index of the counter followed for signal and reps
        self.reps = []                # reported reps (Rep), never rewritten
        self.reported_count = 0

    def _to_rep(self, r):
        return Rep(int(round(r["t"] * 1000)), int(round(r["dur"] * 1000)), int(round(r["amp"] * 100)))

    def _leader(self):
        return self.weight if self.lead == WEIGHT else self.counters[self.lead]

    def _report(self):
        """Once the weight counter has found its movement in this set, the count is its count and nothing
        else's (what was reported before is replaced by its reps). Until then, as before run 5:
        count = highest count of the counters allowed to lead (a fast one only with FAST_MIN_LEAD reps,
        FAST_RATIO x the best slow count and an even rhythm). The leader changes only when another counter has
        MORE reps (ties keep the current one). Reps beyond what was already reported come from the leader."""
        if self.weight.ever_locked:
            if self.lead != WEIGHT:
                self.lead = WEIGHT
                self.reps = []
                self.reported_count = 0
            new = []
            while self.reported_count < self.weight.count:
                r = self._to_rep(self.weight.reps[self.reported_count])
                self.reps.append(r)
                new.append(r)
                self.reported_count += 1
            return new
        best = self.lead
        slow_best = max(c.count for c in self.counters[:3])
        for i, c in enumerate(self.counters):
            if c.kind is FAST and not (c.count >= FAST_MIN_LEAD and c.count >= FAST_RATIO * slow_best and steady(c.reps)):
                continue
            if c.count >= self.counters[best].count + (LEAD_MARGIN if best == self.lead else 1):
                best = i
        self.lead = best
        leader = self.counters[best]
        new = []
        while self.reported_count < leader.count:
            rep = self._to_rep(leader.reps[self.reported_count])
            self.reps.append(rep)
            new.append(rep)
            self.reported_count += 1
        return new

    def _signal(self):
        lead = self._leader()
        if lead.locked or lead.count > 0:
            return lead.signal()
        # nothing counted yet: the weight's movement if it sees one, else whichever signal moves most clearly
        # above its threshold (display only)
        if self.weight.pv_axis is not None:
            return self.weight.signal()
        best = None
        for c in self.counters:
            if c.pv_axis is not None and (best is None or c.moving_ratio > best.moving_ratio):
                best = c
        return best.signal() if best is not None else 0.0

    def _time(self, t):
        if self.t0 is None:
            self.t0 = t
        ts = t - self.t0
        self.t_last = max(self.t_last, ts)
        return ts

    def push_picture(self, t, grid):
        """One frame's picture (768 bytes) without looking for hands."""
        ts = self._time(t)
        x = grid_features(grid)
        self.counters[0].push(ts, x, 1.0)
        self.counters[3].push(ts, self.high_pass[0](ts, x), 1.0)
        new = self._report()
        return Output(self.reported_count, self._signal(), new, SOURCES[self.lead])

    def push_hands(self, t, hands):
        """The hands the model found in the frame taken at t (0..2, possibly none)."""
        ts = self._time(t)
        for k, pts in self.tracks.assign(hands):
            x = hand_features(pts, self.aspect)
            unit = hand_length(pts, self.aspect)
            self.counters[1 + k].push(ts, x, unit)
            self.counters[4 + k].push(ts, self.high_pass[1 + k](ts, x), unit)
        new = self._report()
        return Output(self.reported_count, self._signal(), new, SOURCES[self.lead])

    def push_flow(self, t, grid):
        """One frame's 64 x 48 picture (FLOW_DIM bytes) for the weight counter."""
        ts = self._time(t)
        v = self.flow.push(ts, grid)
        if v is not None:
            self.weight.push(ts, v)
        new = self._report()
        return Output(self.reported_count, self._signal(), new, SOURCES[self.lead])

    def push(self, t, hands, grid):
        """One frame: the picture and the hands found in it."""
        a = self.push_picture(t, grid)
        b = self.push_hands(t, hands)
        return Output(b.count, b.signal, a.new_reps + b.new_reps, b.source)

    def end(self):
        """End of the set. Returns an Output whose new_reps holds a last rep if one was cut off (see
        Counter.finish). self.reps becomes the leader's own reps (while counting, the reps reported before a
        change of leader came from the one before). Call begin() before the next set."""
        for c in self.counters:
            c.finish(self.t_last)
        new = self._report()
        self.reps = [self._to_rep(r) for r in self._leader().reps]
        return Output(self.reported_count, 0.0, new, SOURCES[self.lead])
