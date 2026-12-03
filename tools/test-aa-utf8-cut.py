#!/usr/bin/env python3
"""Verify the AA road-name UTF-8 cut helper in libautoreceiver_infobank.*.lpd.

Reads the 32-byte Thumb helper directly out of each common .lpd delta's extra
block (no stock binary required) and runs it in a minimal Thumb-1/Thumb-2
emulator across boundary and multi-byte UTF-8 cases:
  - len == 0 returns 0 with zero memory reads
  - strings <= 96 bytes (ASCII or ending in 2/3/4-byte UTF-8) are untouched
  - strings > 96 bytes are cut to <= 96 bytes before any split UTF-8 lead byte
  - all-continuation malformed input returns 0

Also verifies that the same test matrix fails on the old buggy 32-byte helper.
"""
import os
import struct
import sys
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CAP = 96

# Old buggy 32-byte helper (ran back-off even when len <= 96 and kept orphaned lead byte)
OLD_BUGGY = bytes.fromhex(
    "6029024628bf602108460139535c03f0c003802b00d070470029f5d108467047"
)

# Expected clean 32-byte Thumb helper (assembled from scratch)
NEW_HELPER = bytes.fromhex(
    "02460846602806d96020135c9b09022b01d10138f9d1704700bf00bf00bf00bf"
)

TARGETS = [
    "patches/common/libautoreceiver_infobank.tbt.lpd",
    "patches/common/libautoreceiver_infobank.ev.lpd",
]


def load_lpd_extra(path):
    raw = open(path, "rb").read()
    assert raw[:4] == b"LPD1", f"{path}: bad magic"
    comp, plen = struct.unpack("<II", raw[44:52])
    body = zlib.decompress(raw[52 : 52 + plen], -15) if comp == 1 else raw[52 : 52 + plen]
    n = struct.unpack("<I", body[:4])[0]
    p = 4 + 12 * n
    dl = struct.unpack("<I", body[p : p + 4])[0]
    p += 4 + dl
    el = struct.unpack("<I", body[p : p + 4])[0]
    return body[p + 4 : p + 4 + el]


def run_thumb(code, data):
    """Run a leaf Thumb helper(r0=ptr, r1=len) -> r0 on `data` with bounds checking."""
    base = 0x10000
    r = [base, len(data), 0, 0]
    n_flag = z_flag = c_flag = v_flag = False
    pc = 0
    it_cond = None
    it_left = 0

    def cond_ok(cc):
        if cc == 0x0:
            return z_flag
        if cc == 0x1:
            return not z_flag
        if cc == 0x2:
            return c_flag
        if cc == 0x3:
            return not c_flag
        if cc == 0x8:
            return c_flag and not z_flag
        if cc == 0x9:
            return (not c_flag) or z_flag
        raise AssertionError(f"unsupported cond {cc:#x}")

    def set_sub_flags(a, b):
        nonlocal n_flag, z_flag, c_flag, v_flag
        res = (a - b) & 0xFFFFFFFF
        n_flag = bool(res & 0x80000000)
        z_flag = res == 0
        c_flag = a >= b
        v_flag = bool(((a ^ b) & (a ^ res)) & 0x80000000)
        return res

    steps = 0
    while steps < 2000:
        steps += 1
        assert 0 <= pc <= len(code) - 2 and pc % 2 == 0, f"bad pc {pc:#x}"
        hw = struct.unpack_from("<H", code, pc)[0]

        execute = True
        if it_left > 0:
            execute = cond_ok(it_cond)
            it_left -= 1

        # 32-bit Thumb-2 AND imm: f003 03c0 (used only by OLD_BUGGY self-check)
        if (hw & 0xF800) == 0xF000:
            hw2 = struct.unpack_from("<H", code, pc + 2)[0]
            if hw == 0xF003 and hw2 == 0x03C0:
                if execute:
                    r[3] &= 0xC0
                pc += 4
                continue
            raise AssertionError(f"unsupported 32-bit instr {hw:#06x} {hw2:#06x} at {pc:#x}")

        pc += 2
        if not execute:
            continue

        if hw == 0x4770:  # bx lr
            return r[0]
        if hw == 0xBF00:  # nop
            continue
        if (hw & 0xFF00) == 0xBF00:  # IT (single-instruction form, mask 0x8)
            assert (hw & 0x0F) == 0x8, f"unsupported IT mask {hw:#06x}"
            it_cond = (hw >> 4) & 0xF
            it_left = 1
            continue
        if (hw & 0xFF00) == 0x4600:  # mov rd, rm (low regs)
            rd = (hw & 0x7) | ((hw >> 4) & 0x8)
            rm = (hw >> 3) & 0xF
            r[rd] = r[rm]
            continue
        if (hw & 0xF800) == 0x2000:  # movs rd, #imm8
            rd = (hw >> 8) & 0x7
            r[rd] = hw & 0xFF
            z_flag = r[rd] == 0
            n_flag = False
            continue
        if (hw & 0xF800) == 0x2800:  # cmp rn, #imm8
            rn = (hw >> 8) & 0x7
            set_sub_flags(r[rn], hw & 0xFF)
            continue
        if (hw & 0xF800) == 0x3800:  # subs rdn, #imm8
            rd = (hw >> 8) & 0x7
            r[rd] = set_sub_flags(r[rd], hw & 0xFF)
            continue
        if (hw & 0xF800) == 0x0800:  # lsrs rd, rm, #imm5
            rd = hw & 0x7
            rm = (hw >> 3) & 0x7
            imm = (hw >> 6) & 0x1F
            assert imm > 0
            c_flag = bool((r[rm] >> (imm - 1)) & 1)
            r[rd] = (r[rm] & 0xFFFFFFFF) >> imm
            z_flag = r[rd] == 0
            n_flag = False
            continue
        if (hw & 0xFE00) == 0x5C00:  # ldrb rt, [rn, rm]
            rt = hw & 0x7
            rn = (hw >> 3) & 0x7
            rm = (hw >> 6) & 0x7
            addr = (r[rn] + r[rm]) & 0xFFFFFFFF
            off = addr - base
            if not (0 <= off < len(data)):
                raise IndexError(f"OOB read at offset {off} (len={len(data)})")
            r[rt] = data[off]
            continue
        if (hw & 0xF000) == 0xD000:  # b<cond> imm8
            cc = (hw >> 8) & 0xF
            assert cc < 0xE
            imm8 = hw & 0xFF
            if imm8 >= 0x80:
                imm8 -= 0x100
            if cond_ok(cc):
                pc = pc + 2 + imm8 * 2
            continue
        raise AssertionError(f"unsupported 16-bit instr {hw:#06x} at {pc - 2:#x}")

    raise AssertionError("instruction step limit exceeded")


def reference_cut(data):
    if len(data) <= CAP:
        return len(data)
    n = CAP
    while n > 0 and (data[n] & 0xC0) == 0x80:
        n -= 1
    return n


CASES = [
    ("empty", b""),
    ("short ascii", b"Main St"),
    ("exact 96 ascii", b"A" * 96),
    ("97 ascii", b"A" * 97),
    ("200 ascii", b"A" * 200),
    ("short 2-byte end", "Hôtel-Dieu Rd é".encode("utf-8")),
    ("short 3-byte korean", "무령로".encode("utf-8")),
    ("short 3-byte cjk", "東京都渋谷区".encode("utf-8")),
    ("short 4-byte emoji", "Road 🚗".encode("utf-8")),
    ("short cyrillic", "Улица Ленина Я".encode("utf-8")),
    ("exact 96 ending in 2-byte", b"a" * 94 + "é".encode("utf-8")),
    ("exact 96 ending in 3-byte", b"a" * 93 + "로".encode("utf-8")),
    ("exact 96 ending in 4-byte", b"a" * 92 + "🚗".encode("utf-8")),
    ("97 boundary after 2-byte", b"a" * 94 + "éx".encode("utf-8")),
    ("97 split 2-byte (95+2)", b"a" * 95 + "é".encode("utf-8")),
    ("97 boundary after 3-byte", b"a" * 93 + "로x".encode("utf-8")),
    ("97 split 3-byte (94+3)", b"a" * 94 + "로".encode("utf-8")),
    ("98 split 3-byte (95+3)", b"a" * 95 + "로".encode("utf-8")),
    ("97 boundary after 4-byte", b"a" * 92 + "🚗x".encode("utf-8")),
    ("97 split 4-byte (93+4)", b"a" * 93 + "🚗".encode("utf-8")),
    ("98 split 4-byte (94+4)", b"a" * 94 + "🚗".encode("utf-8")),
    ("99 split 4-byte (95+4)", b"a" * 95 + "🚗".encode("utf-8")),
    ("long korean", ("무령로" * 20).encode("utf-8")),
    ("long emoji", ("🚗" * 30).encode("utf-8")),
    ("all continuation bytes", b"\x80" * 100),
]


def check_code(code, label):
    for name, data in CASES:
        want = reference_cut(data)
        got = run_thumb(code, data)
        if got != want:
            raise AssertionError(f"{label} [{name}]: got {got}, want {want}")
        if data != b"\x80" * 100:
            # Must decode as valid UTF-8 and never drop a complete char that fits in CAP
            data[:got].decode("utf-8")


def main():
    # Self-check: the old buggy 32-byte helper must fail our test matrix.
    try:
        check_code(OLD_BUGGY, "OLD_BUGGY")
    except (AssertionError, IndexError):
        print("ok    self-check: old 32-byte helper fails the UTF-8 test suite")
    else:
        sys.exit("FAIL  self-check: old 32-byte helper unexpectedly passed")

    for rel in TARGETS:
        path = os.path.join(ROOT, rel)
        extra = load_lpd_extra(path)
        if OLD_BUGGY in extra:
            sys.exit(f"FAIL  {rel}: still contains old buggy UTF-8 cut helper")
        cnt = extra.count(NEW_HELPER)
        if cnt != 1:
            sys.exit(f"FAIL  {rel}: expected 1 fixed UTF-8 cut helper in extra, found {cnt}")
        pos = extra.index(NEW_HELPER)
        extracted = extra[pos : pos + len(NEW_HELPER)]
        check_code(extracted, rel)
        print(f"ok    {rel}: {len(CASES)} UTF-8 cut cases passed")

    print("All AA UTF-8 cut tests passed.")


if __name__ == "__main__":
    main()
