"""Trải phẳng model .pdn của mesm-tts (đầu file là JSON) thành dạng mesm.c đọc thẳng: python mesm_pack.py v2g.pdn ra.bin"""
import json
import struct
import sys

DT = {"f32": 0, "f16": 1, "q8": 2, "q4": 3, "i32": 4, "q6": 5}
data = open(sys.argv[1], "rb").read()
assert data[:4] == b"PDN1"
n = struct.unpack_from("<I", data, 4)[0]
hdr, blob = json.loads(data[8:8 + n]), data[8 + n:]
cfg, desc = hdr["cfg"], b""
for t in hdr["tensors"]:
    size = 1
    for d in t.get("shape") or [t["rows"], t["cols"]]:
        size *= d
    rows, cols = (t["rows"], t["cols"]) if t.get("rows") else (1, size)
    desc += struct.pack("<24s9i4x", t["name"].encode()[:23], DT[t["dtype"]], rows, cols, t["off"], t.get("bits") or 0,
                        t.get("group") or 0, t.get("ngroups") or 0, t.get("soff") or 0, size)
icfg = cfg["icfg"] + [0] * 8  # engine đọc cờ vắng mặt ở cuối là 0
out = struct.pack("<4s4I", b"HMT1", len(hdr["tensors"]), len(icfg), len(cfg["fcfg"]), cfg["text"]["max_pos"])
out += desc + struct.pack(f"<{len(icfg)}i", *icfg) + struct.pack(f"<{len(cfg['fcfg'])}f", *cfg["fcfg"]) + blob
open(sys.argv[2], "wb").write(out)
