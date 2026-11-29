# Weight lab (run 5)

How `FlowField` / `WeightCounter` in `../repcounter.py` were measured. The clips are internet videos used
for private testing only: they are not in this repository and must not be added to it. `clips.json`
lists where each came from, the part used and the true count.

    extract.py video traces/NAME.npz --t0 S --t1 S [--mode L|P] [--speed k] [--thin k] [--drop k] [--crop ...]
    synth.py                      made-up sets -> traces/syn_*.npz (needs videos/raw_slruRCVS0RQ.mp4 for the room)
    run.py traces/*.npz           count with the weight counter, and with the old counters alone
    evalsyn.py [--old]            all made-up sets: true, counted, counted after the set ended
    plot.py trace.npz out.png     the followed position and the counted reps
    truth_dark.py ...             independent truth: height of a dark plate against a light wall
    make_fixtures.py traces/...   fixtures/NAME.bin + .txt for the Kotlin port's WeightReferenceTests
                                  (run the tests with GRIPPY_WEIGHTLAB=<that folder>)

Run them from a folder that holds `videos/`, `traces/` and `work/`, with `repcounter.py` on the path
(`run.py` adds `../tools/repcount`; adjust if the lab lives elsewhere). They need numpy, OpenCV and
matplotlib.
