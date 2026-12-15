#!/usr/bin/env python3
"""Patch libautoreceiver_infobank.so: H.265 (HEVC) video from the phone, when GPM offers it.

On top of patch_library_nav.py's result on the EV library (md5 510637a3...). The library takes
H.264 only: GPM names the codec type it offers (VideoSink.setCodecType, the sink's word at 0x14),
the discovery reply sends it once for the video service (MediaSinkService field 1), the phone
answers with a Setup naming the type it will send, and the decoder is always made for
"video/avc". GPM offers 7 (MEDIA_CODEC_VIDEO_H265) only when switch aa_hevc is on and the car's
decoder passed its test (GPM's AaHevc); everything here keys off that offer, so with 3 offered
the messages and the decoder are what they were.

The sink's word at 0x4c, the viewing distance (zeroed by nativeInit, read only by
addDiscoveryInfo, set by nothing else: GPM has no call for it), holds the codec type of the
phone's Setup instead.

  1. 0x164ff2  Setup::MergePartialFromCodedStream: bl MediaCodecType_IsValid -> bl setup_type
               (appended): 7 is a valid type too, in a Setup only. The parse is one body with
               AudioFocusRequestNotification's (and the check one with
               AudioFocusRequestType_IsValid), so setup_type compares the message's vtable with
               Setup's, loaded from the GOT entry Setup::Setup uses (0x1b8b00). Before, a Setup
               naming 7 failed to parse and the channel got -253.
  2. 0xbcaf2   VideoSink::handleSetup: cmp r5,#3; bne refused -> bl setup_codec (appended): 3 as
               before, and 7 when 7 was offered; the type is kept at 0x4c. Anything else is
               refused with -8 as before.
  3. 0xb7536   ProjectionRenderer::updateCodec: add r1,pc; add r6,pc -> bl codec_mime
               (appended): the same two addresses ("mime" and "video/avc"), then "video/hevc"
               (appended) in r6 when 7 was offered and the Setup chose 7. r6 is the format's
               MIME type and the type the GalMediaCodec constructor asks
               MediaCodec::CreateByType for. The codec is made again on each surface and
               resume, with no new Setup: the type at 0x4c holds for the session.
  4. 0xbcd0c   VideoSink::addDiscoveryInfo, per video configuration: ldr r1,[r6,#0x4c];
               cbz r1,next -> bl offer_codec (appended): 0x4c emptied (a new session, no Setup
               yet), and, when 7 is offered, the configuration's field 7 (viewing distance) set
               to 7; otherwise no field, as before (the field was never set: 0x4c was always 0).
  5. 0x1413ee  VideoConfiguration::SerializeWithCachedSizes: movs r0,#7 -> movs r0,#10: that
               field goes out as field 10, the configuration's codec type in later protocol
               versions. Both tags take one byte, so ByteSize's count holds. It is written
               between fields 6 and 8 (field order is free in the wire format).
  6. 0xb7676   ProjectionRenderer::updateCodec: bl copy_format -> bl codec_made (appended):
               when the GalMediaCodec holds no MediaCodec (no decoder for the type), it is not
               configured or started and no threads are made for it (each would go through the
               null MediaCodec): the format is destroyed, the renderer marked stopped (state 3:
               frames acknowledged and dropped, as after stop()), and the codec emptied by the
               shutdown's own code at 0xb77de, which then returns. The next surface or resume
               tries again.
  7. hevcraw.s, assembled at 0x1c5810, appended, and the last PT_LOAD grown to hold it.

Usage: patch_library_hevc.py <input.so> <output.so>
       patch_library_hevc.py --assemble   (rebuild the appended bytes from hevcraw.s and compare)

Refuses an input whose md5, original bytes, size or last program header differ, whose branch
targets or Setup's vtable entry are not as expected, or that already holds "video/hevc". Prints
each site before and after, and checks the result's disassembly against what is expected.
"""

import hashlib
import shutil
import struct
import subprocess
import sys
import tempfile
from pathlib import Path

from capstone import Cs, CS_ARCH_ARM, CS_MODE_THUMB

BASES = {
    "510637a365edb439557668bb74838a31": "EV + navigation (patch_library_nav.py)",
}
SIZE = 0x1C5810
PHDR_LAST = (1, 0x1C4000, 0x1C4000, 0x1C4000, 0x1810, 0x1810, 5, 0x1000)
STUB_AT = 0x1C5810
SETUP_TYPE, SETUP_CODEC, CODEC_MIME, OFFER_CODEC, CODEC_MADE = 0x1C5810, 0x1C582C, 0x1C5842, 0x1C585C, 0x1C586C
HEVC = 0x1C5888

# hevcraw.s linked at 0x1c5810 (--assemble rebuilds and compares)
STUB = bytes.fromhex(
    "072801d07ff766bb39681a4a7a441268083291420cbf012000207047032d04d0072d04d16069072801d1e5647047f7f6"
    "6db9714401397644013620684369072b03d1c36c072b00d10ba670470021f1647169072901d0f7f659ba70472b690bb1"
    "eaf693bc07a8eaf654fc03206060f1f6aebf00bfe032ffff766964656f2f686576630000"
)
DEFSYMS = {
    "type_is_valid": 0x144EE5, "setup_refused": 0xBCB1D, "config_next": 0xBCD1D,
    "copy_format": 0xB019B, "format_dtor": 0xB0123, "drop_codec": 0xB77DF,
    "setup_vtable_got": 0x1B8B00,
}


def thumb_b_w(from_addr, to_addr, link):
    """A Thumb-2 B.W (T4), or BL (T1) with link, at from_addr to the Thumb code at to_addr."""
    offset = to_addr - (from_addr + 4)
    assert offset % 2 == 0 and -(1 << 24) <= offset < (1 << 24), hex(offset)
    x = (offset >> 1) & 0xFFFFFF
    s = (x >> 23) & 1
    i1, i2 = (x >> 22) & 1, (x >> 21) & 1
    j1, j2 = (i1 ^ s) ^ 1, (i2 ^ s) ^ 1
    hw1 = 0xF000 | (s << 10) | ((x >> 11) & 0x3FF)
    hw2 = (0xD000 if link else 0x9000) | (j1 << 13) | (j2 << 11) | (x & 0x7FF)
    return struct.pack("<HH", hw1, hw2)


# (offset, original, patched, what)
SITES = [
    (0x164FF2, bytes.fromhex("dff777ff"), thumb_b_w(0x164FF2, SETUP_TYPE, True),
     "the Setup's codec type: bl setup_type (7 valid in a Setup)"),
    (0xBCAF2, bytes.fromhex("032d12d1"), thumb_b_w(0xBCAF2, SETUP_CODEC, True),
     "handleSetup: bl setup_codec (3, or 7 when offered; kept at 0x4c)"),
    (0xB7536, bytes.fromhex("79447e44"), thumb_b_w(0xB7536, CODEC_MIME, True),
     "updateCodec's MIME type: bl codec_mime"),
    (0xBCD0C, bytes.fromhex("f16c29b1"), thumb_b_w(0xBCD0C, OFFER_CODEC, True),
     "the discovery's video configurations: bl offer_codec"),
    (0x1413EE, bytes.fromhex("0720"), bytes.fromhex("0a20"),
     "the configuration's field 7 written as field 10"),
    (0xB7676, bytes.fromhex("f8f790fd"), thumb_b_w(0xB7676, CODEC_MADE, True),
     "updateCodec, a codec made: bl codec_made"),
]

# Bytes the appended code relies on, unchanged: (offset, bytes, what)
CONTEXT = [
    (0x144EE4, bytes.fromhex("01380328"), "MediaCodecType_IsValid: subs r0,#1; cmp r0,#3"),
    (0xBCB1C, bytes.fromhex("6ff0070038bd"), "handleSetup's refusal: mvn r0,#7; pop"),
    (0xBCD10, bytes.fromhex("42f4bf72"), "addDiscoveryInfo: orr r2,r2,#0x17e (field 7 set)"),
    (0xBCD1C, bytes.fromhex("e1691b6c"), "addDiscoveryInfo: the next field (ldr r1,[r4,#0x1c])"),
    (0xB019A, bytes.fromhex("37b50d46"), "the format's copy (push; mov r5,r1)"),
    (0xB0122, bytes.fromhex("10b50369"), "the format's destructor (push; ldr r3,[r0,#0x10])"),
    (0xB7670, bytes.fromhex("0da807a9a569"), "updateCodec: add r0,sp,#0x34; add r1,sp,#0x1c; ldr r5,[r4,#0x18]"),
    (0xB77DE, bytes.fromhex("002304200e93"), "updateCodec's shutdown: the codec emptied (movs r3,#0; movs r0,#4; str r3,[sp,#0x38])"),
    (0x1536E4, bytes.fromhex("084b13b57b441b6804460833"), "Setup::Setup: its vtable from the GOT, +8"),
    (0x153708, struct.pack("<I", 0x1B8B00 - 0x1536EC), "Setup::Setup's literal: GOT entry 0x1b8b00"),
    (0x1B8B00 - 0x1000, struct.pack("<I", 0x1B59B8), "GOT entry 0x1b8b00 (file 0x1b7b00): _ZTV5Setup (relative)"),
    (0x17D565, b"video/avc\0", "the decoder's MIME type"),
]

# What the result disassembles to (capstone), site by site and the appended code
EXPECT = {
    0x164FF2: ["bl #0x1c5810", "cbz r0, #0x165006"],
    0xBCAF2: ["bl #0x1c582c", "ldr r0, [r4, #0x3c]"],
    0xB7536: ["bl #0x1c5842", "add r0, sp, #0x4c"],
    0xBCD0C: ["bl #0x1c585c", "orr r2, r2, #0x17e"],
    0x1413EE: ["movs r0, #0xa", "ldr r1, [r4, #0x3c]"],
    0xB7676: ["bl #0x1c586c", "ldr r0, [r4, #8]"],
    SETUP_TYPE: ["cmp r0, #7", "beq #0x1c5818", "b.w #0x144ee4", "ldr r1, [r7]", "ldr r2, [pc, #0x68]",
                 "add r2, pc", "ldr r2, [r2]", "adds r2, #8", "cmp r1, r2", "ite eq", "moveq r0, #1",
                 "movne r0, #0", "bx lr"],
    SETUP_CODEC: ["cmp r5, #3", "beq #0x1c583a", "cmp r5, #7", "bne #0x1c583e", "ldr r0, [r4, #0x14]",
                  "cmp r0, #7", "bne #0x1c583e", "str r5, [r4, #0x4c]", "bx lr", "b.w #0xbcb1c"],
    CODEC_MIME: ["add r1, lr", "subs r1, #1", "add r6, lr", "adds r6, #1", "ldr r0, [r4]",
                 "ldr r3, [r0, #0x14]", "cmp r3, #7", "bne #0x1c585a", "ldr r3, [r0, #0x4c]", "cmp r3, #7",
                 "bne #0x1c585a", "adr r6, #0x2c", "bx lr"],
    OFFER_CODEC: ["movs r1, #0", "str r1, [r6, #0x4c]", "ldr r1, [r6, #0x14]", "cmp r1, #7", "beq #0x1c586a",
                  "b.w #0xbcd1c", "bx lr"],
    CODEC_MADE: ["ldr r3, [r5, #0x10]", "cbz r3, #0x1c5874", "b.w #0xb019a", "add r0, sp, #0x1c", "bl #0xb0122",
                 "movs r0, #3", "str r0, [r4, #4]", "b.w #0xb77de"],
}
HEVC_TEXT = b"video/hevc\0"
SETUP_GOT_LITERAL = 0x1C5884   # setup_type's word: the GOT entry, from its add r2, pc at 0x1c581c


def disasm(data, addr, count):
    md = Cs(CS_ARCH_ARM, CS_MODE_THUMB)
    out = []
    for ins in md.disasm(data[addr:addr + 4 * count + 8], addr):
        out.append(f"{ins.mnemonic} {ins.op_str}".strip())
        if len(out) == count:
            break
    return out


def assemble():
    """hevcraw.s assembled and linked at STUB_AT with llvm-mc and ld.lld; its .text bytes."""
    src = Path(__file__).resolve().parent / "hevcraw.s"
    with tempfile.TemporaryDirectory() as d:
        obj, elf, binf = Path(d, "h.o"), Path(d, "h.elf"), Path(d, "h.bin")
        subprocess.run(["llvm-mc", "-triple=thumbv7-linux-androideabi", "-filetype=obj", "-o", str(obj), str(src)], check=True)
        subprocess.run(["ld.lld", "-o", str(elf), str(obj), f"--section-start=.text={STUB_AT:#x}", "-e", "setup_type"]
                       + [f"--defsym={k}={v:#x}" for k, v in DEFSYMS.items()], check=True)
        subprocess.run(["llvm-objcopy", "-O", "binary", "--only-section=.text", str(elf), str(binf)], check=True)
        return binf.read_bytes()


def main():
    if sys.argv[1:] == ["--assemble"]:
        built = assemble()
        print(f"hevcraw.s: {len(built)} bytes; {'the same as' if built == STUB else 'DIFFERENT from'} STUB")
        if built != STUB:
            print(built.hex())
            sys.exit(1)
        return
    if len(sys.argv) != 3:
        print(__doc__.split("\n\n")[-2])
        sys.exit(2)
    src, dst = Path(sys.argv[1]), Path(sys.argv[2])
    data = bytearray(src.read_bytes())
    md5 = hashlib.md5(data).hexdigest()
    print(f"input : {src}\n        md5 {md5}")
    if md5 not in BASES:
        sys.exit(f"FATAL: not a library this patch knows ({', '.join(BASES)}), refusing.")
    print(f"        the {BASES[md5]} library")
    if len(data) != SIZE:
        sys.exit(f"FATAL: size {len(data):#x}, expected {SIZE:#x}")
    phoff, phentsize, phnum = struct.unpack_from("<I", data, 0x1C)[0], *struct.unpack_from("<HH", data, 0x2A)
    last = phoff + phentsize * (phnum - 1)
    if struct.unpack_from("<8I", data, last) != PHDR_LAST:
        sys.exit("FATAL: the last program header is not the added segment's")
    for off, orig, new, what in SITES:
        if bytes(data[off:off + len(orig)]) != orig:
            sys.exit(f"FATAL: {off:#x} ({what}): {data[off:off + len(orig)].hex()}, expected {orig.hex()}")
        assert len(new) == len(orig)
    for off, want, what in CONTEXT:
        if bytes(data[off:off + len(want)]) != want:
            sys.exit(f"FATAL: {off:#x} ({what}): {data[off:off + len(want)].hex()}, expected {want.hex()}")
    if data.count(b"video/avc\0") != 1 or data.count(HEVC_TEXT[:-1]):
        sys.exit("FATAL: \"video/avc\" is not the only decoder type, or \"video/hevc\" is there already")
    word = struct.unpack_from("<I", STUB, SETUP_GOT_LITERAL - STUB_AT)[0]
    if (0x1C581C + 4 + word) & 0xFFFFFFFF != DEFSYMS["setup_vtable_got"] or \
            STUB[HEVC - STUB_AT:HEVC - STUB_AT + len(HEVC_TEXT)] != HEVC_TEXT:
        sys.exit("FATAL: the appended code's GOT entry or \"video/hevc\" is not where it points")

    for off, orig, new, what in SITES:
        print(f"\n{off:#x}  {what}\n  before: {'; '.join(disasm(bytes(data), off, 3))[:150]}")
        data[off:off + len(new)] = new
        print(f"  after : {'; '.join(disasm(bytes(data), off, len(EXPECT[off])))}")
    data += b"\0" * (STUB_AT - len(data)) + STUB
    grown = len(data) - PHDR_LAST[1]
    struct.pack_into("<II", data, last + 16, grown, grown)
    print(f"\nappended {len(STUB)} bytes at {STUB_AT:#x}; last PT_LOAD filesz/memsz {grown:#x}")

    for addr, want in EXPECT.items():
        got = disasm(bytes(data), addr, len(want))
        if got != want:
            sys.exit(f"FATAL: {addr:#x} disassembles to\n  {got}\nexpected\n  {want}")
    if data.count(HEVC_TEXT) != 1 or data.find(HEVC_TEXT) != HEVC:
        sys.exit(f"FATAL: \"video/hevc\" is not once, at {HEVC:#x}")
    print("checked: every site and the appended code disassemble as expected; \"video/hevc\" once, where adr points")
    dst.parent.mkdir(parents=True, exist_ok=True)
    dst.write_bytes(bytes(data))
    shutil.copymode(src, dst)
    print(f"output: {dst}\n        md5 {hashlib.md5(data).hexdigest()}")


if __name__ == "__main__":
    main()
