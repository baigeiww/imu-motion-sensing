"""Connect ONE WitMotion sensor from this Mac over BLE and print its acceleration live.

Purpose: axis calibration without the phone app. Put a racket in a pose, hold still; the script prints the mean
acceleration each second and, once it is still for >= --hold seconds, a 'POSE' line with the mean and dominant axis.
Which sensor is which: with the racket RED side up, s1 reads about +1 g on X and s2 about -1 g on X (from the 3 sessions
of 2026-12-19). The script also saves the raw 20-byte frames to a csv so the measurement can be re-analysed.

IMPORTANT: close the phone app / disconnect it from the sensor first (a WT sensor accepts one connection).
Usage:  imu_live.py --scan
        imu_live.py [--name WT901BLE67 | --index 0] [--seconds 120] [--out file.csv]
Needs: bleak (installed in tools/pose_server/.venv). macOS asks for Bluetooth permission for the terminal app.
Frame: 0x55 0x61, 3x int16 acc (x16/32768 g), 3x int16 gyro (x2000/32768 dps), 3x int16 angle (x180/32768 deg).
"""
import argparse, asyncio, csv, struct, sys, time
import numpy as np
from bleak import BleakClient, BleakScanner

NOTIFY = "0000ffe4-0000-1000-8000-00805f9a34fb"
ALL = "--all" in sys.argv   # list every BLE device that is seen (to find the sensor by name/RSSI)


def parse(buf: bytearray):
    """Yield (acc3, gyro3) from a byte buffer, consuming whole frames; resync on 0x55 0x61."""
    out = []
    while len(buf) >= 20:
        if buf[0] == 0x55 and buf[1] == 0x61:
            v = struct.unpack("<9h", bytes(buf[2:20]))
            out.append(([x / 32768 * 16 for x in v[0:3]], [x / 32768 * 2000 for x in v[3:6]]))
            del buf[:20]
        else:
            del buf[0]
    return out


async def scan():
    found = await BleakScanner.discover(timeout=6.0, return_adv=True)
    def is_wt(d, a):
        return ((d.name or a.local_name or "").upper().startswith(("WT", "BWT", "HC-")) or
                any(u.lower().startswith("0000ffe5") for u in (a.service_uuids or [])))
    rows = [(d, a) for d, a in found.values() if ALL or is_wt(d, a)]
    rows.sort(key=lambda r: -r[1].rssi)
    return rows


async def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--scan", action="store_true"); ap.add_argument("--all", action="store_true"); ap.add_argument("--diff", action="store_true"); ap.add_argument("--probe", action="store_true"); ap.add_argument("--address", help="CoreBluetooth UUID of the sensor, from --probe (the advertisement carries no name on macOS)"); ap.add_argument("--name"); ap.add_argument("--index", type=int, default=0)
    ap.add_argument("--seconds", type=float, default=120); ap.add_argument("--out", default="imu_live.csv")
    ap.add_argument("--hold", type=float, default=3.0); ap.add_argument("--gyro-dps", type=float, default=8.0)
    a = ap.parse_args()
    if a.diff:
        async def snap():
            f = await BleakScanner.discover(timeout=8.0, return_adv=True)
            return {d.address: (d, adv) for d, adv in f.values()}
        input("1/2  Sensor must be OFF or asleep and disconnected from the phone. Press Enter to scan (8 s) ... ")
        before = await snap(); print(len(before), "devices seen")
        input("2/2  Now wake the sensor (press its button, keep it next to the Mac). Press Enter, then scan runs 8 s ... ")
        after = await snap(); print(len(after), "devices seen")
        print("NEW or much stronger after waking the sensor:")
        for addr, (d, adv) in sorted(after.items(), key=lambda kv: -kv[1][1].rssi):
            old = before.get(addr)
            if old is None or adv.rssi - old[1].rssi >= 12:
                print(f"  {d.name or adv.local_name}  {addr}  rssi {adv.rssi} (was {old[1].rssi if old else 'absent'})  mfg {dict((k, v.hex()) for k, v in (adv.manufacturer_data or {}).items())}  svc {[u[4:8] for u in (adv.service_uuids or [])]}")
        return 0
    if a.probe:
        # Read-only: connect briefly to NEARBY (rssi >= -65) non-Apple devices and look at their GATT service list for FFE5.
        found = await BleakScanner.discover(timeout=8.0, return_adv=True)
        cands = [(d, adv) for d, adv in found.values() if adv.rssi >= -65 and 76 not in (adv.manufacturer_data or {})]
        cands.sort(key=lambda r: -r[1].rssi)
        print(len(cands), "nearby non-Apple candidates")
        for d, adv in cands:
            mfg = dict((k, v.hex()[:16]) for k, v in (adv.manufacturer_data or {}).items())
            try:
                async with BleakClient(d, timeout=6.0) as c:
                    svcs = [sv.uuid[4:8] for sv in c.services]
                    print(f"  {d.name or adv.local_name}  {d.address}  rssi {adv.rssi}  mfg {mfg}  services {svcs}  {'<== FFE5 SENSOR' if 'ffe5' in svcs else ''}")
            except Exception as e:
                print(f"  {d.name or adv.local_name}  {d.address}  rssi {adv.rssi}  mfg {mfg}  connect failed: {type(e).__name__}")
        return 0
    if a.address:
        dev = a.address; rows = [None]
    else:
        rows = await scan()
    if not a.address and not rows:
        print("no WT* / FFE5 sensor found (wake it: press its button; disconnect it from the phone; try --all)"); return 1
    for i, (d, adv) in enumerate([] if a.address else rows):
        print(f"[{i}] {d.name or adv.local_name}  {d.address}  rssi {adv.rssi}  svc {[u[4:8] for u in (adv.service_uuids or [])]}")
    if a.scan: return 0
    if not a.address:
        dev = next((d for d, adv in rows if (d.name or adv.local_name) == a.name), None) if a.name else rows[a.index][0]
    if dev is None: print("name not found"); return 1
    buf = bytearray(); samples = []   # (t, acc, gyro)
    f = open(a.out, "w", newline=""); w = csv.writer(f); w.writerow(["tSec", "axG", "ayG", "azG", "gxDps", "gyDps", "gzDps"])
    t0 = time.monotonic()
    def cb(_, data: bytearray):
        buf.extend(data); now = time.monotonic() - t0
        for acc, gyr in parse(buf):
            samples.append((now, acc, gyr)); w.writerow([f"{now:.4f}", *map(lambda x: f"{x:.5f}", acc), *map(lambda x: f"{x:.3f}", gyr)])
    async with BleakClient(dev, timeout=20.0) as c:
        print("connected to", getattr(dev, "name", None) or getattr(dev, "address", dev), "- hold the pose still; Ctrl-C to stop")
        await c.start_notify(NOTIFY, cb)
        last_pose_end = -1.0; i0 = 0; start_still = None
        while time.monotonic() - t0 < a.seconds:
            await asyncio.sleep(1.0)
            recent = [s for s in samples if s[0] > time.monotonic() - t0 - 1.0]
            if len(recent) < 20: print("  (few samples: %d)" % len(recent)); continue
            A = np.array([s[1] for s in recent]); G = np.array([s[2] for s in recent])
            m = A.mean(axis=0); g = np.linalg.norm(G, axis=1).mean(); steady = np.linalg.norm(A, axis=1).std() < 0.05 and g < a.gyro_dps
            ax = int(np.argmax(np.abs(m)))
            print(f"  {len(recent):3d} fr/s  acc g = ({m[0]:+.3f}, {m[1]:+.3f}, {m[2]:+.3f})  gyro {g:5.1f} dps  {'STILL' if steady else 'moving'}  dominant {'+-'[int(m[ax] < 0)]}{'XYZ'[ax]}")
            if steady:
                start_still = start_still or (time.monotonic() - t0)
                if time.monotonic() - t0 - start_still >= a.hold and start_still != last_pose_end:
                    seg = np.array([s[1] for s in samples if s[0] >= start_still])
                    pm = seg.mean(axis=0); px = int(np.argmax(np.abs(pm)))
                    print(f"POSE  mean g = ({pm[0]:+.3f}, {pm[1]:+.3f}, {pm[2]:+.3f})  n={len(seg)}  dominant {'+-'[int(pm[px] < 0)]}{'XYZ'[px]}   <- change pose now")
                    last_pose_end = start_still
            else:
                start_still = None
        await c.stop_notify(NOTIFY)
    f.close(); print("saved", a.out, len(samples), "samples")


if __name__ == "__main__":
    try: sys.exit(asyncio.run(main()) or 0)
    except KeyboardInterrupt: pass
