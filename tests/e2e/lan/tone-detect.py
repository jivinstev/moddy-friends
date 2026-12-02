#!/usr/bin/env python3
"""Is a steady tone in a recording?   python3 tone-detect.py FILE.wav [--freq 440] [--json]

Reads 16-bit PCM WAV (mono or the first channel). Prints the RMS level (dBFS), the strongest frequency, the power within
+-5 Hz of --freq against the median power of the 100-4000 Hz band (dB above the floor), and the fraction of 0.5 s
windows in which the tone stands 20 dB over that floor. DETECTED when the peak is within 5 Hz of --freq and the tone is
20 dB over the floor. Needs numpy.
"""
import argparse, json, sys, wave
import numpy as np


def analyse(path, freq):
    with wave.open(path, "rb") as w:
        n, ch, rate = w.getnframes(), w.getnchannels(), w.getframerate()
        x = np.frombuffer(w.readframes(n), dtype="<i2").astype(np.float64)
    x = x.reshape(-1, ch)[:, 0] / 32768.0 if ch > 1 else x / 32768.0
    out = {"file": path, "seconds": round(len(x) / rate, 2), "rate": rate}
    if len(x) < rate // 2:
        return dict(out, detected=False, why="too short")
    rms = float(np.sqrt(np.mean(x ** 2)))
    out["rms_dbfs"] = round(20 * np.log10(rms + 1e-12), 1)

    def spectrum(seg):
        p = np.abs(np.fft.rfft(seg * np.hanning(len(seg)))) ** 2
        f = np.fft.rfftfreq(len(seg), 1 / rate)
        return f, p

    f, p = spectrum(x)
    band = (f > 100) & (f < 4000)
    near = np.abs(f - freq) <= 5
    floor = float(np.median(p[band])) + 1e-30
    out["peak_hz"] = round(float(f[band][np.argmax(p[band])]), 1)
    out["tone_over_floor_db"] = round(10 * np.log10((float(p[near].max()) + 1e-30) / floor), 1)
    win, hits, total = rate // 2, 0, 0
    for i in range(0, len(x) - win + 1, win):
        fw, pw = spectrum(x[i:i + win])
        bw = (fw > 100) & (fw < 4000)
        fl = float(np.median(pw[bw])) + 1e-30
        total += 1
        hits += int(10 * np.log10((float(pw[np.abs(fw - freq) <= 5].max()) + 1e-30) / fl) > 20)
    out["windows_with_tone"] = f"{hits}/{total}"
    out["detected"] = bool(abs(out["peak_hz"] - freq) <= 5 and out["tone_over_floor_db"] > 20)
    return out


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("wav"); ap.add_argument("--freq", type=float, default=440.0)
    a = ap.parse_args()
    r = analyse(a.wav, a.freq)
    print(json.dumps(r))
    sys.exit(0 if r["detected"] else 1)
