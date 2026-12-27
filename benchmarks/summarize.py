"""Recompute the six-scene table from recorded, sorted frame durations. No game required."""
import csv
import json
from pathlib import Path
from statistics import mean

HERE = Path(__file__).resolve().parent
SCENES = ("wall", "open", "corner", "screen", "turn", "walk")
OFF = (0, 5)
ON = (1, 2, 3, 4)


def metrics(samples):
    times = sorted(samples)
    n = len(times)
    tail = times[-((n + 99) // 100):]
    return 1e9 / mean(times), 1e9 / mean(tail), times[n * 99 // 100] / 1e6


def main():
    frames = json.loads((HERE / "frames-ns.json").read_bytes())
    assert set(frames) == set(SCENES)
    with (HERE / "rounds.csv").open(encoding="utf-8", newline="") as stream:
        rows = list(csv.DictReader(stream))
    index = {(r["scene"], int(r["round"])): r for r in rows}
    assert len(index) == len(rows) == 36
    assert sum(len(a) for group in frames.values() for a in group) == 11786
    print("Scene   | FPS off -> on  | Gain   | 1% low off -> on | P99 ms off -> on")
    for scene in SCENES:
        group = frames[scene]
        assert len(group) == 6
        for i, values in enumerate(group):
            r = index[scene, i]
            assert r["state"] == ("off" if i in OFF else "on")
            assert len(values) == int(r["frames"]) and min(values) > 0
            assert values == sorted(values)
            for key, v in zip(("fps", "low_1pct", "p99_ms"), metrics(values)):
                assert abs(float(r[key]) - v) < 0.0001, (scene, i, key)
        off, on = [metrics(t for i in rounds for t in group[i]) for rounds in (OFF, ON)]
        gain = 100 * (on[0] / off[0] - 1)
        print(f"{scene:7} | {off[0]:5.1f} -> {on[0]:5.1f} | {gain:+5.1f}% | "
              f"{off[1]:5.1f} -> {on[1]:5.1f}    | {off[2]:5.2f} -> {on[2]:5.2f}")


if __name__ == "__main__":
    main()
