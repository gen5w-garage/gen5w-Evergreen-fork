#!/usr/bin/env python3
"""Patch libautoreceiver_infobank.so: the navigation channel's newer messages logged, the
protocol version the head unit asks for settable for one session, and, in a session that asks for
a later version, no reply to the phone for a message the library doesn't handle.

On top of the turn-by-turn library (md5 afbfd0e6...) or the EV one (d83e9f44...): both carry
the turn-by-turn patch's added segment (0x1c4000-0x1c56ca, the end of the file), where
NavigationStatusEndpoint::routeMessage sends the messages it doesn't parse itself. There the
handler at 0x1c490c takes 0x8006 (navigation state) and 0x8007 (current position): it hands
each to GPM as a line of its own ("S" or "P", the length, then up to 600 bytes in hex, as turn
event 33, which GPM only logs) and then parses it. Every other type returns -253.

When an endpoint returns -253 (a type it doesn't know, or one it fails to parse), or a control
message is neither a channel open nor a channel close, the router calls
MessageRouter::sendUnexpectedMessage(channel). It logs "Sending unexpected message on channel %d"
(warning priority) and queues a two-byte message of type 0x00ff (unexpected message) to the phone
on that channel. A phone asked for a later protocol version (step 4) sends message types this
library doesn't know, on any channel, and a phone can reset the link when it gets that reply.
Steps 5 and 6 keep the stock reply and log line in a session that asks for 1.7 or lower (without
a file the request is 1.6, and phones answer 1.7). In a session that asks for more they send
nothing and log "Dropped unexpected message on channel %d" instead.

The library doesn't keep the version the phone reports. Controller::handleVersionResponse logs
it and hands it to GPM (ControllerCallbacks::versionResponseCallback calls into Java); the
Controller keeps only whether the versions matched (its byte at 0x11). So the request decides.
A phone answers 1.7 to any request up to 1.7, and its own latest version (5.x, 6.x) to a later
one, and its newer messages follow the version asked for. The appended code at the version
request sets a byte, "later", when the request as it goes out asks for more than 1.7, and clears
it otherwise (no file, a file it refuses, or 1.7 and lower). Each session sends that request
before anything else, so the byte holds for one session and the next one sets it again. A phone
that answers 1.7 to a later request still gets no reply.

"later" is the word just past .bss (0x1c38f4): the writable PT_LOAD grows by 4 bytes, memsz
0x1c39c -> 0x1c3a0, in the program headers the turn-by-turn patch moved into its segment. It is
zero when the library loads, and each process has its own. The added segment is not writable,
and RELRO ends at 0x1b9000. Nothing in the library refers to that word.

  1. 0x1c491c  cmp r3,#1 -> cmp r3,#3: the handler takes 0x8006 to 0x8009.
  2. 0x1c4974  the line's letter, from the type: 0x65 - 3 * (type - 0x8000), so S and P as
               before, M for 0x8008 (the vehicle energy forecast) and J for 0x8009 (route info).
  3. 0x1c4a80  movw/cmp/bne.w (the parse's choice) -> b.w split (appended): 0x8006 to the S
               parse, 0x8007 to the P parse, 0x8008 and 0x8009 return 0 once logged.
  4. 0xb1a40   in Controller::sendVersionRequest, mov r0,r8; bl send -> bl version (appended);
               nop. With a file GPM writes for the session (files/evergreen/gal-version: major,
               minor), the request's major and minor come from it; the file is emptied once read.
               Without one the request is 1.6, as before. Then "later" is set when the request
               asks for more than 1.7 (1.8, 5.1, 6.0), and cleared otherwise; then the send.
  5. 0xb5692   in MessageRouter::sendUnexpectedMessage, add r2,pc; add r3,pc (its log line's
               tag and format) -> bl log_text (appended): the same two addresses, then, when
               "later" is set, "Dropped unexpected message on channel %d" (appended) as the
               format. With the endpoints' own "Failed to dispatch message of type %d size=%lu"
               lines, it is the record of what arrived. The stock text at 0x17ca57 is unchanged.
  6. 0xb56b4   in the same function, with the message built: bl ChannelManager::queueOutgoing
               -> bl reply (appended): queueOutgoing as before, or, when "later" is set, nothing
               queued and 0 returned, as queueOutgoing returns when it queues one. Its callers:
               MessageRouter::routeMessage tail-calls it (and its caller,
               ChannelManager::queueIncoming, ignores the result); routeChannelControlMsg
               returns the result, so without a reply an unknown control message is a
               success, as it is when the reply is queued.
  7. split, version, log_text, reply and the text (navraw.s, assembled at 0x1c56cc) appended,
     the last PT_LOAD grown to hold them, and the writable PT_LOAD grown by the word for "later".

Usage: patch_library_nav.py <input.so> <output.so>
       patch_library_nav.py --assemble   (rebuild the appended bytes from navraw.s and compare)

Refuses an input whose md5, original bytes, size, or last or writable program header differ,
whose "later" is not just past .bss and outside RELRO, or whose log line is not where the log
call points or is not unique in the file. Prints each site before and after, and checks the
result's disassembly, that the appended code's three addresses of "later" point at it, and that
the stock log line and the appended one are each in the file once.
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
    "afbfd0e6532b8c846a07bf00b3842488": "turn-by-turn",
    "d83e9f4426986e534f267cb604fd3edc": "turn-by-turn + EV",
}
SIZE = 0x1C56CA
PHDR_LAST = (1, 0x1C4000, 0x1C4000, 0x1C4000, 0x16CA, 0x16CA, 5, 0x1000)
PHDR_RW = (1, 0x1A6558, 0x1A7558, 0x1A7558, 0x19D9C, 0x1C39C, 6, 0x1000)
PT_GNU_RELRO = 0x6474E552
LATER = 0x1C38F4          # the word past .bss: the writable PT_LOAD's memsz grows by 4 to hold it
STUB_AT = 0x1C56CC
SPLIT, VERSION, LOG_TEXT, REPLY = STUB_AT, 0x1C56E4, 0x1C5758, 0x1C5774
PATH_AT, DROPPED_AT = 0x1C5798, 0x1C57E4
# Each appended "ldr rX, [pc, #n]; add rX, pc" for "later": (the add's address, its literal's)
LATER_REFS = [(0x1C5748, 0x1C578C), (0x1C5764, 0x1C5790), (0x1C5778, 0x1C5794)]

# navraw.s linked at 0x1c56cc (--assemble rebuilds and compares)
STUB = bytes.fromhex(
    "48f2060398423ff4daa9013398423ff4f0adfff78abd00bf2de9ff5082b02ba00021e0f6eee900281cdb054669460422"
    "e0f6d4e906462846e0f614e8022e11db22a040f20121e0f6dce9002801dbe0f60ae89df80000012804db9df80110069a"
    "d0705171069ad078517941ea002040f2071188428cbf0120002011497944087002b0bde8ff504046ecf61bb97244013a"
    "73440133dff82cc0fc449cf800c0bcf1000f00d01ca37047dff81cc0fc449cf800c0bcf1000f01d11bf7f0bb00207047"
    "a8e1ffff8ce1ffff78e1ffff2f646174612f646174612f636f6d2e676f6f676c652e616e64726f69642e70726f6a6563"
    "74696f6e2e73696e6b2f66696c65732f65766572677265656e2f67616c2d76657273696f6e0000bf44726f7070656420"
    "756e6578706563746564206d657373616765206f6e206368616e6e656c2025640000bf00"
)
DEFSYMS = {
    "parse_s": 0x1C4A8B, "parse_p": 0x1C52BF, "handled": 0x1C51F7, "send_version": 0xB198F,
    "open_plt": 0xA5ACC, "read_plt": 0xA5AA8, "close_plt": 0xA5730, "queue_outgoing": 0xE0F69,
    "later": LATER,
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


NOP = bytes.fromhex("00bf")

# (offset, original, patched, what)
SITES = [
    (0x1C491C, bytes.fromhex("012b"), bytes.fromhex("032b"),
     "the handler takes 0x8006-0x8009"),
    (0x1C4974, bytes.fromhex("48f20603994214bf50235323"), bytes.fromhex("a1f5004303eb4303c3f16503"),
     "the line's letter from the type: S, P, M, J"),
    (0x1C4A80, bytes.fromhex("48f20603984240f01a84"), thumb_b_w(0x1C4A80, SPLIT, False) + NOP * 3,
     "the parse's choice: b.w split"),
    (0xB1A40, bytes.fromhex("4046fff7a4ff"), thumb_b_w(0xB1A40, VERSION, True) + NOP,
     "the version request: bl version"),
    (0xB5692, bytes.fromhex("7a447b44"), thumb_b_w(0xB5692, LOG_TEXT, True),
     "the unexpected-message log line's tag and format: bl log_text"),
    (0xB56B4, bytes.fromhex("2bf058fc"), thumb_b_w(0xB56B4, REPLY, True),
     "the unexpected-message reply: bl reply"),
]

# The format string of sendUnexpectedMessage's log line, which stays: the log call's literal (at
# LOG_LITERAL, added to the pc at LOG_ADD_PC in site 0xb5692) points at it. And the appended one.
SENDING = (0x17CA57, b"Sending unexpected message on channel %d\0")
DROPPED = b"Dropped unexpected message on channel %d\0"
LOG_ADD_PC, LOG_LITERAL = 0xB5694, 0xB56C0

# What the result disassembles to (capstone), site by site and the appended code
EXPECT = {
    0x1C491C: ["cmp r3, #3"],
    0x1C4974: ["sub.w r3, r1, #0x8000", "add.w r3, r3, r3, lsl #1", "rsb.w r3, r3, #0x65"],
    0x1C4A80: ["b.w #0x1c56cc", "nop", "nop", "nop"],
    0xB1A40: ["bl #0x1c56e4", "nop"],
    0xB5692: ["bl #0x1c5758", "blx #0xa53b8"],
    0xB56B4: ["bl #0x1c5774", "add sp, #0x14", "pop {r4, r5, pc}"],
    SPLIT: ["movw r3, #0x8006", "cmp r0, r3", "beq.w #0x1c4a8a", "adds r3, #1", "cmp r0, r3",
            "beq.w #0x1c52be", "b.w #0x1c51f6", "nop"],
    VERSION: ["push.w {r0, r1, r2, r3, r4, r5, r6, r7, ip, lr}", "sub sp, #8", "adr r0, #0xac",
              "movs r1, #0", "blx #0xa5acc", "cmp r0, #0", "blt #0x1c5730", "mov r5, r0", "mov r1, sp",
              "movs r2, #4", "blx #0xa5aa8", "mov r6, r0", "mov r0, r5", "blx #0xa5730", "cmp r6, #2",
              "blt #0x1c5730", "adr r0, #0x88", "movw r1, #0x201", "blx #0xa5acc", "cmp r0, #0",
              "blt #0x1c571e", "blx #0xa5730", "ldrb.w r0, [sp]", "cmp r0, #1", "blt #0x1c5730",
              "ldrb.w r1, [sp, #1]", "ldr r2, [sp, #0x18]", "strb r0, [r2, #3]", "strb r1, [r2, #5]",
              "ldr r2, [sp, #0x18]", "ldrb r0, [r2, #3]", "ldrb r1, [r2, #5]", "orr.w r0, r1, r0, lsl #8",
              "movw r1, #0x107", "cmp r0, r1", "ite hi", "movhi r0, #1", "movls r0, #0",
              "ldr r1, [pc, #0x44]", "add r1, pc", "strb r0, [r1]", "add sp, #8",
              "pop.w {r0, r1, r2, r3, r4, r5, r6, r7, ip, lr}", "mov r0, r8", "b.w #0xb198e"],
    LOG_TEXT: ["add r2, lr", "subs r2, #1", "add r3, lr", "adds r3, #1", "ldr.w ip, [pc, #0x2c]",
               "add ip, pc", "ldrb.w ip, [ip]", "cmp.w ip, #0", "beq #0x1c5772", "adr r3, #0x70", "bx lr"],
    REPLY: ["ldr.w ip, [pc, #0x1c]", "add ip, pc", "ldrb.w ip, [ip]", "cmp.w ip, #0", "bne #0x1c5788",
            "b.w #0xe0f68", "movs r0, #0", "bx lr"],
}
PATH = b"/data/data/com.google.android.projection.sink/files/evergreen/gal-version\0"


def disasm(data, addr, count):
    md = Cs(CS_ARCH_ARM, CS_MODE_THUMB)
    out = []
    for ins in md.disasm(data[addr:addr + 4 * count + 8], addr):
        out.append(f"{ins.mnemonic} {ins.op_str}".strip())
        if len(out) == count:
            break
    return out


def assemble():
    """navraw.s assembled and linked at STUB_AT with llvm-mc and ld.lld; its .text bytes."""
    src = Path(__file__).resolve().parent / "navraw.s"
    with tempfile.TemporaryDirectory() as d:
        obj, elf, binf = Path(d, "n.o"), Path(d, "n.elf"), Path(d, "n.bin")
        subprocess.run(["llvm-mc", "-triple=thumbv7-linux-androideabi", "-filetype=obj", "-o", str(obj), str(src)], check=True)
        subprocess.run(["ld.lld", "-o", str(elf), str(obj), f"--section-start=.text={STUB_AT:#x}", "-e", "split"]
                       + [f"--defsym={k}={v:#x}" for k, v in DEFSYMS.items()], check=True)
        subprocess.run(["llvm-objcopy", "-O", "binary", "--only-section=.text", str(elf), str(binf)], check=True)
        return binf.read_bytes()


def main():
    if sys.argv[1:] == ["--assemble"]:
        built = assemble()
        print(f"navraw.s: {len(built)} bytes; {'the same as' if built == STUB else 'DIFFERENT from'} STUB")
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
    headers = [phoff + phentsize * i for i in range(phnum)]
    last = headers[-1]
    if struct.unpack_from("<8I", data, last) != PHDR_LAST:
        sys.exit("FATAL: the last program header is not the added segment's")
    writable = [h for h in headers if struct.unpack_from("<I", data, h)[0] == 1
                and struct.unpack_from("<I", data, h + 24)[0] & 2]
    relro = [struct.unpack_from("<8I", data, h) for h in headers
             if struct.unpack_from("<I", data, h)[0] == PT_GNU_RELRO]
    if len(writable) != 1 or struct.unpack_from("<8I", data, writable[0]) != PHDR_RW:
        sys.exit("FATAL: the writable PT_LOAD is not the one expected")
    rw = writable[0]
    if PHDR_RW[2] + PHDR_RW[5] != LATER or LATER % 4 or (LATER + 4 + 0xFFF) & ~0xFFF > PHDR_LAST[2] or \
            len(relro) != 1 or relro[0][2] + relro[0][5] > LATER:
        sys.exit(f"FATAL: {LATER:#x} is not the word past .bss, before the added segment and outside RELRO")
    for off, orig, new, what in SITES:
        if bytes(data[off:off + len(orig)]) != orig:
            sys.exit(f"FATAL: {off:#x} ({what}): {data[off:off + len(orig)].hex()}, expected {orig.hex()}")
        assert len(new) == len(orig)
    if STUB[PATH_AT - STUB_AT:PATH_AT - STUB_AT + len(PATH)] != PATH or \
            STUB[DROPPED_AT - STUB_AT:DROPPED_AT - STUB_AT + len(DROPPED)] != DROPPED:
        sys.exit("FATAL: the appended code's path or log line is not where adr points")
    for add_at, literal_at in LATER_REFS:
        if (add_at + 4 + struct.unpack_from("<I", STUB, literal_at - STUB_AT)[0]) & 0xFFFFFFFF != LATER:
            sys.exit(f"FATAL: the appended code's add at {add_at:#x} does not reach {LATER:#x}")
    log_at, sending = SENDING
    if data[LOG_ADD_PC:LOG_ADD_PC + 2] != bytes.fromhex("7b44") or \
            (LOG_ADD_PC + 4 + struct.unpack_from("<I", data, LOG_LITERAL)[0]) & 0xFFFFFFFF != log_at:
        sys.exit(f"FATAL: the log call's format string (add r3, pc at {LOG_ADD_PC:#x}) is not at {log_at:#x}")
    if bytes(data[log_at:log_at + len(sending)]) != sending or data.count(sending) != 1 or data.count(DROPPED):
        sys.exit(f"FATAL: {log_at:#x} is not the only {sending[:-1].decode()!r}, or {DROPPED[:-1].decode()!r} is there")

    for off, orig, new, what in SITES:
        print(f"\n{off:#x}  {what}\n  before: {'; '.join(disasm(bytes(data), off, 6))[:150]}")
        data[off:off + len(new)] = new
        print(f"  after : {'; '.join(disasm(bytes(data), off, len(EXPECT[off])))}")
    data += b"\0" * (STUB_AT - len(data)) + STUB
    grown = len(data) - PHDR_LAST[1]
    struct.pack_into("<II", data, last + 16, grown, grown)
    print(f"\nappended {len(STUB)} bytes at {STUB_AT:#x}; last PT_LOAD filesz/memsz {grown:#x}")
    struct.pack_into("<I", data, rw + 20, PHDR_RW[5] + 4)
    print(f"writable PT_LOAD memsz {PHDR_RW[5]:#x} -> {PHDR_RW[5] + 4:#x}: \"later\" at {LATER:#x}")

    for addr, want in EXPECT.items():
        got = disasm(bytes(data), addr, len(want))
        if got != want:
            sys.exit(f"FATAL: {addr:#x} disassembles to\n  {got}\nexpected\n  {want}")
    if bytes(data[log_at:log_at + len(sending)]) != sending or data.count(sending) != 1 or \
            data.find(DROPPED) != DROPPED_AT or data.count(DROPPED) != 1:
        sys.exit(f"FATAL: the log lines are not {sending[:-1].decode()!r} at {log_at:#x} and "
                 f"{DROPPED[:-1].decode()!r} at {DROPPED_AT:#x}, each once")
    if struct.unpack_from("<8I", data, rw)[5] != LATER + 4 - PHDR_RW[2]:
        sys.exit(f"FATAL: the writable PT_LOAD does not end past {LATER:#x}")
    print("checked: every site and the appended code disassemble as expected; \"later\" is where the appended "
          "code reaches it; each log line once")
    dst.parent.mkdir(parents=True, exist_ok=True)
    dst.write_bytes(bytes(data))
    shutil.copymode(src, dst)
    print(f"output: {dst}\n        md5 {hashlib.md5(data).hexdigest()}")


if __name__ == "__main__":
    main()
