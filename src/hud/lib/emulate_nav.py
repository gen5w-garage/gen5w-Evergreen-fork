#!/usr/bin/env python3
"""Run patch_library_nav.py's result in an emulator (unicorn), loaded at an address of its own
(the library is position independent): every patched site and the appended code, with open, read,
close, the log call and ChannelManager::queueOutgoing faked. A write by the library's code into
the library outside its writable PT_LOAD (from the program headers of the library given) fails
the case.

  - the handler takes 0x8006 to 0x8009 (and returns -253 for 0x8005, 0x800a, 0x8014);
  - the line's letter: S, P, M, J;
  - the parse's choice: 0x8006 to the S parse, 0x8007 to the P parse, 0x8008 and 0x8009 return 0;
  - the version request: no file, 1.6, 1.7, 1.8, 2.0, 7.0, 5.1 with more bytes, one byte, empty,
    major 0, and a file that can't be emptied; each reaches the send with the registers it had
    (r0 this, r1 the request, r2 its length, lr back, sp, r4-r7, r12), the request as asked or
    1.6, the file emptied once used, and "later" (the byte past .bss) set for a request above
    1.7 and cleared otherwise, whatever it held before;
  - the unexpected-message reply; queueOutgoing records what it is given and returns -5, so a
    result shows whose value it is:
      - MediaSinkBase::routeMessage, which the patch doesn't change: 0x8014 and 0x8020 log "Failed
        to dispatch message of type %d size=%lu" and return -253; 0x0001 (codec setup) goes to
        its handler with the payload and returns 0, with neither line; MessageRouter::routeMessage
        to that endpoint with 0x0001 doesn't reach sendUnexpectedMessage;
      - one process through a run of sessions, each started by the version request: none yet,
        1.6 (no file), 1.7, 6.1, 1.6, 5.1, 1.7, 1.8, a refused file (1.6), 2.0, 6.1 with a file
        that can't be emptied, one byte (1.6). In each, MessageRouter::sendUnexpectedMessage, then
        MessageRouter::routeMessage to the endpoint with 0x8014 (its "Failed to dispatch" line
        first), then MessageRouter::routeChannelControlMsg with control message 0x000b (neither
        a channel open nor a close). At 1.7 and lower each logs "Sending unexpected message on
        channel %d", queues the two bytes 00 ff on that channel once and returns queueOutgoing's
        value, as the library did; above 1.7 each logs "Dropped unexpected message on channel %d"
        (the same priority, channel, log buffer and tag), queues nothing and returns 0. Each comes
        back with sp and r4-r11 kept.
    Each of these runs on the library given, on the same library with the reply's three sites
    (0xb1a40, 0xb5692, 0xb56b4) as they were ("before": the library's own reply in every session),
    and with each of them put back alone (what is left of the patch then). Judged as patched,
    "before" and each site put back alone must fail some check.

Usage: emulate_nav.py <patched .so>     exit 0 all ok, 1 a check failed, 2 usage
Needs: pip install unicorn (tested with 2.1).
"""
import struct
import sys
from unicorn import Uc, UC_ARCH_ARM, UC_MODE_THUMB, UC_HOOK_CODE, UC_HOOK_MEM_WRITE, UcError
from unicorn.arm_const import *

if len(sys.argv) != 2:
    print(__doc__.split('\n\n')[-1].strip())
    sys.exit(2)
LIB = open(sys.argv[1], 'rb').read()
BASE = 0x40000000
STACK = 0x7f000000
fails = 0
def check(msg, cond):
    global fails
    print(('ok   ' if cond else 'FAIL ') + msg)
    if not cond: fails += 1

# The file is mapped as it is, at BASE: the code at its addresses (the text and the added segment
# start at offset 0 and 0x1c4000), the writable segment's data at theirs. "later" is the byte past
# .bss, zero in a new process. The writable PT_LOAD, from the program headers, less PT_GNU_RELRO
# (read-only once the linker has relocated it): a write by the library's code anywhere else in the
# library is recorded in RO_WRITES.
LATER = 0x1c38f4
SIZE = (len(LIB) + 0xfff) & ~0xfff
_phoff, (_phentsize, _phnum) = struct.unpack_from('<I', LIB, 0x1c)[0], struct.unpack_from('<HH', LIB, 0x2a)
_PH = [struct.unpack_from('<8I', LIB, _phoff + i * _phentsize) for i in range(_phnum)]
_RELRO = [(p[2], p[2] + p[5]) for p in _PH if p[0] == 0x6474e552]

def _less(ranges, cut):
    out = []
    for lo, hi in ranges:
        if cut[1] <= lo or hi <= cut[0]:
            out.append((lo, hi))
            continue
        if lo < cut[0]: out.append((lo, cut[0]))
        if cut[1] < hi: out.append((cut[1], hi))
    return out

WRITABLE = [(p[2], p[2] + p[5]) for p in _PH if p[0] == 1 and p[6] & 2]
for _r in _RELRO:
    WRITABLE = _less(WRITABLE, _r)
RO_WRITES = []

def machine():
    mu = Uc(UC_ARCH_ARM, UC_MODE_THUMB)
    mu.mem_map(BASE, SIZE + 0x1000)
    mu.mem_write(BASE, LIB)
    mu.mem_write(BASE + LATER, bytes(4))
    mu.mem_map(STACK - 0x10000, 0x20000)
    mu.mem_map(0x10000000, 0x1000)  # heap for the request
    mu.reg_write(UC_ARM_REG_SP, STACK)
    def on_write(uc, access, addr, size, value, ud):
        a = addr - BASE
        if 0 <= a < SIZE + 0x1000 and not any(lo <= a and a + size <= hi for lo, hi in WRITABLE):
            RO_WRITES.append(a)
    mu.hook_add(UC_HOOK_MEM_WRITE, on_write)
    return mu

def run_until(mu, start, stops, regs, limit=200):
    for r, v in regs.items(): mu.reg_write(r, v)
    hit = {}
    def hook(uc, addr, size, ud):
        if addr in stops:
            hit['at'] = addr
            uc.emu_stop()
    h = mu.hook_add(UC_HOOK_CODE, hook)
    try:
        mu.emu_start(BASE + start | 1, 0, count=limit)
    finally:
        mu.hook_del(h)
    return hit.get('at')

# 1. type range: from 0x1c4912 (sub.w r3, r1, #0x8000 ...) to the bhi at 0x1c492a: taken (0x1c55ea) or not (0x1c492e)
for t in (0x8005, 0x8006, 0x8007, 0x8008, 0x8009, 0x800a, 0x8014):
    mu = machine()
    at = run_until(mu, 0x1c4912, {BASE + 0x1c55ea, BASE + 0x1c492e}, {UC_ARM_REG_R1: t, UC_ARM_REG_R2: 0, UC_ARM_REG_R3: 0})
    want = BASE + 0x1c492e if 0x8006 <= t <= 0x8009 else BASE + 0x1c55ea
    check(f"type {t:#x}: {'handled' if at == BASE + 0x1c492e else 'unhandled (-253)'}", at == want)

# 2. the letter: 0x1c4974 .. 0x1c4980
for t, ch in ((0x8006, 'S'), (0x8007, 'P'), (0x8008, 'M'), (0x8009, 'J')):
    mu = machine()
    run_until(mu, 0x1c4974, {BASE + 0x1c4980}, {UC_ARM_REG_R1: t})
    check(f"type {t:#x}: letter {chr(mu.reg_read(UC_ARM_REG_R3))!r} (want {ch!r})", chr(mu.reg_read(UC_ARM_REG_R3)) == ch)

# 3. the parse's choice: from 0x1c4a80 with r0 = type
for t, dest, name in ((0x8006, 0x1c4a8a, 'S parse'), (0x8007, 0x1c52be, 'P parse'), (0x8008, 0x1c51f6, 'return 0'), (0x8009, 0x1c51f6, 'return 0')):
    mu = machine()
    at = run_until(mu, 0x1c4a80, {BASE + 0x1c4a8a, BASE + 0x1c52be, BASE + 0x1c51f6}, {UC_ARM_REG_R0: t})
    check(f"type {t:#x}: to the {name}", at == BASE + dest)

# 4. the version request, from the bl at 0xb1a40 to the send at 0xb198e
PATH = "/data/data/com.google.android.projection.sink/files/evergreen/gal-version"
VERSION_SITE, SEND, REQ = 0xb1a40, 0xb198e, 0x10000100
FILE_CALLS = {BASE + 0xa5acc: 'open', BASE + 0xa5aa8: 'read', BASE + 0xa5730: 'close'}

def asked(content):
    """The request a file's content asks for: major and minor, or 1.6 (no file, short, major 0)."""
    return (content[0], content[1]) if content is not None and len(content) >= 2 and content[0] >= 1 else (1, 6)

def version_request(mu, content, trunc_ok=True, back=0xb1a44):
    """Controller::sendVersionRequest from 0xb1a40 to the send, with a new request (1.6) and
    gal-version holding content (None: no file). The request as sent, the file after, the calls,
    and whether it reached the send with the registers it had (r0 this, r1 the request, r2 its
    length, lr back: after "bl version", or 0xb1a46 after the library's own "bl send"; sp, r4-r7,
    r12) and no write outside the writable segment."""
    mu.mem_write(REQ, bytes([0, 1, 0, 1, 0, 6]))
    files = {} if content is None else {PATH: bytearray(content)}
    fds = {}
    calls = []
    def ret(uc, v):
        uc.reg_write(UC_ARM_REG_R0, v & 0xffffffff)
        uc.reg_write(UC_ARM_REG_PC, uc.reg_read(UC_ARM_REG_LR))   # odd: back to Thumb
    def hook(uc, addr, size, ud):
        if addr in FILE_CALLS:
            name = FILE_CALLS[addr]
            r0, r1, r2 = (uc.reg_read(r) for r in (UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2))
            if name == 'open':
                path = bytes(uc.mem_read(r0, 120)).split(b'\0')[0].decode()
                calls.append(('open', path, r1))
                if path != PATH or path not in files or (r1 & 3 and not trunc_ok): return ret(uc, -2)
                if r1 & 0x200: files[path][:] = b''
                fd = 10 + len(fds); fds[fd] = path; return ret(uc, fd)
            if name == 'read':
                data = bytes(files[fds[r0]][:r2]); uc.mem_write(r1, data); calls.append(('read', r2)); return ret(uc, len(data))
            if name == 'close':
                calls.append(('close', r0)); return ret(uc, 0)
        if addr == BASE + SEND:
            uc.emu_stop()
    regs = {UC_ARM_REG_R4: REQ, UC_ARM_REG_R1: REQ, UC_ARM_REG_R2: 6, UC_ARM_REG_R8: 0x12345678,
            UC_ARM_REG_R5: 0x55, UC_ARM_REG_R6: 6, UC_ARM_REG_R7: 1, UC_ARM_REG_R12: 0xcc, UC_ARM_REG_SP: STACK}
    for r, v in regs.items(): mu.reg_write(r, v)
    h = mu.hook_add(UC_HOOK_CODE, hook)
    RO_WRITES.clear()
    try:
        mu.emu_start(BASE + VERSION_SITE | 1, 0, count=400)
    except UcError:
        pass
    finally:
        mu.hook_del(h)
    ok = (mu.reg_read(UC_ARM_REG_PC) == BASE + SEND and mu.reg_read(UC_ARM_REG_R0) == 0x12345678
          and mu.reg_read(UC_ARM_REG_R1) == REQ and mu.reg_read(UC_ARM_REG_R2) == 6
          and mu.reg_read(UC_ARM_REG_LR) == BASE + back + 1
          and mu.reg_read(UC_ARM_REG_SP) == STACK and mu.reg_read(UC_ARM_REG_R4) == REQ
          and mu.reg_read(UC_ARM_REG_R5) == 0x55 and mu.reg_read(UC_ARM_REG_R6) == 6 and mu.reg_read(UC_ARM_REG_R7) == 1
          and mu.reg_read(UC_ARM_REG_R12) == 0xcc and not RO_WRITES)
    return bytes(mu.mem_read(REQ, 6)), files.get(PATH), calls, ok

def later(mu): return mu.mem_read(BASE + LATER, 1)[0]

def version_case(desc, content, trunc_ok=True, want_trunc=None):
    """One request in a new process, with "later" left at what a request of the other kind (or
    garbage) would leave: the request, the file, and "later" set only above 1.7."""
    want = asked(content)
    want_later = 1 if want > (1, 7) else 0
    mu = machine()
    mu.mem_write(BASE + LATER, bytes([0 if want_later else 0xa5]))
    b, left, calls, ok = version_request(mu, content, trunc_ok)
    check(f"version, {desc}: at the send with r0=this, r1=request, r2=6, lr back, sp and r4-r7, r12 kept; "
          f"no write outside the writable segment {[hex(a) for a in RO_WRITES]}", ok)
    check(f"version, {desc}: request {b.hex()} (want {want[0]}.{want[1]}), later {later(mu)} (want {want_later})",
          b == bytes([0, 1, 0, want[0], 0, want[1]]) and later(mu) == want_later)
    if want_trunc is not None:
        check(f"version, {desc}: file {'emptied' if want_trunc else 'left'} ({None if left is None else bytes(left).hex()})",
              (left is not None and len(left) == 0) == want_trunc)
    print('      calls', calls)

version_case("no file", None)
version_case("1.6", b'\x01\x06', want_trunc=True)
version_case("1.7", b'\x01\x07', want_trunc=True)
version_case("1.8", b'\x01\x08', want_trunc=True)
version_case("2.0", b'\x02\x00', want_trunc=True)
version_case("7.0", b'\x07\x00', want_trunc=True)
version_case("5.1 and more bytes", b'\x05\x01\x09\x09\x09', want_trunc=True)
version_case("one byte", b'\x07', want_trunc=False)
version_case("empty", b"")
version_case("major 0", b'\x00\x05', want_trunc=True)
version_case("6.1, cannot empty it", b'\x06\x01', trunc_ok=False, want_trunc=False)

# 5. the unexpected-message reply
SEND_UNEXPECTED, ROUTE, ROUTE_CONTROL, SINK_ROUTE = 0xb5680, 0xb56ce, 0xb5858, 0xb50ec
LOG_PLT, STACK_FAIL_PLT, QUEUE_OUT = 0xa53b8, 0xa537c, 0xe0f68
# The sites the reply depends on, as they were: the version request (which sets "later"), the log
# line's tag and format (add r2, pc; add r3, pc), the reply (bl ChannelManager::queueOutgoing)
REPLY_SITES = {VERSION_SITE: bytes.fromhex('4046fff7a4ff'), 0xb5692: bytes.fromhex('7a447b44'),
               0xb56b4: bytes.fromhex('2bf058fc')}
GUARD_SLOT = 0x1b8218   # the GOT entry of __stack_chk_guard
SENDING = 'Sending unexpected message on channel %d'
DROPPED = 'Dropped unexpected message on channel %d'
FAILED = 'Failed to dispatch message of type %d size=%lu'
CH = 5
OBJ = 0x20000000        # the objects: router, endpoint, its table of methods, buffers
RET = OBJ + 0x100       # where the call returns to
GUARD = OBJ + 0x200
CODEC = OBJ + 0x400     # the endpoint's codec setup handler (method 0x24)
ROUTER, SINK, VTABLE, CHANMGR = OBJ + 0x1000, OBJ + 0x2000, OBJ + 0x2100, OBJ + 0x3000
IOBUF, IOBUF_SP, DATA = OBJ + 0x4000, OBJ + 0x4100, OBJ + 0x5000
FRAME, FRAME_SP, CONTROL = OBJ + 0x6000, OBJ + 0x6100, OBJ + 0x7000

def reply_machine(revert):
    """The library in a new process, with the objects the router and an endpoint need; revert:
    those of REPLY_SITES put back as they were."""
    mu = machine()
    mu.mem_map(OBJ, 0x10000)
    for off in revert:
        mu.mem_write(BASE + off, REPLY_SITES[off])
    w = lambda a, v: mu.mem_write(a, struct.pack('<I', v & 0xffffffff))
    w(GUARD, 0x5aa5c33c)
    w(BASE + GUARD_SLOT, GUARD)
    mu.mem_write(ROUTER, b'\xff' * 0x100)       # channel -> endpoint index, 0xff none
    mu.mem_write(ROUTER + CH, b'\x00')
    w(ROUTER + 0x40 * 4, SINK)                   # endpoint 0
    w(ROUTER + 0x4fc, CHANMGR)
    w(SINK, VTABLE)                              # byte 0x10 left 0: messages by type
    w(VTABLE + 0x14, BASE + SINK_ROUTE | 1)
    w(VTABLE + 0x24, CODEC | 1)
    w(IOBUF_SP + 4, IOBUF)
    w(FRAME_SP + 4, FRAME)
    mu.mem_write(FRAME, bytes([CH]))
    return mu

def message(mu, mtype, payload):
    """The message (type, big-endian, then payload) in an IoBuffer: data, length, offset, size."""
    body = struct.pack('>H', mtype) + payload
    mu.mem_write(DATA, body)
    mu.mem_write(IOBUF, struct.pack('<4I', DATA, len(body), 0, len(body)))
    return len(body)

def call(mu, fn, args, limit=3000):
    """fn(args) from RET; the log lines, queueOutgoing's and the codec handler's calls, r0, and
    whether it came back with sp and r4-r11 as they were and wrote nothing outside the library's
    writable segment."""
    seen = {'log': [], 'tag': [], 'queue': [], 'codec': [], 'stack_fail': False}
    cstr = lambda a: bytes(mu.mem_read(a, 120)).split(b'\0')[0].decode('latin-1')
    word = lambda a: struct.unpack('<I', bytes(mu.mem_read(a, 4)))[0]
    def ret(uc, v):
        uc.reg_write(UC_ARM_REG_R0, v & 0xffffffff)
        uc.reg_write(UC_ARM_REG_PC, uc.reg_read(UC_ARM_REG_LR))
    def hook(uc, addr, size, ud):
        r = [uc.reg_read(x) for x in (UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2, UC_ARM_REG_R3, UC_ARM_REG_SP)]
        if addr == BASE + LOG_PLT:
            seen['log'].append((r[1], cstr(r[3]), word(r[4]), word(r[4] + 4)))
            seen['tag'].append((r[0], cstr(r[2])))
            return ret(uc, 1)
        if addr == BASE + QUEUE_OUT:
            n = word(r[4])
            seen['queue'].append((r[0], r[1], r[2], bytes(uc.mem_read(r[3], n)).hex(), n))
            return ret(uc, -5)
        if addr == CODEC:
            seen['codec'].append((r[0], r[1], r[2], bytes(uc.mem_read(r[1], r[2])).hex()))
            return ret(uc, 0)
        if addr == BASE + STACK_FAIL_PLT:
            seen['stack_fail'] = True
            uc.emu_stop()
        if addr == RET:
            uc.emu_stop()
    h = mu.hook_add(UC_HOOK_CODE, hook)
    kept = [UC_ARM_REG_R4, UC_ARM_REG_R5, UC_ARM_REG_R6, UC_ARM_REG_R7, UC_ARM_REG_R8, UC_ARM_REG_R9,
            UC_ARM_REG_R10, UC_ARM_REG_R11]
    for i, r in enumerate(kept): mu.reg_write(r, 0x4040 + i)
    for r, v in zip((UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2, UC_ARM_REG_R3), args): mu.reg_write(r, v)
    mu.reg_write(UC_ARM_REG_SP, STACK)
    mu.reg_write(UC_ARM_REG_LR, RET | 1)
    RO_WRITES.clear()
    try:
        mu.emu_start(BASE + fn | 1, 0, count=limit)
    except UcError as e:
        seen['error'] = str(e)
    finally:
        mu.hook_del(h)
    seen['back'] = (mu.reg_read(UC_ARM_REG_PC) == RET and mu.reg_read(UC_ARM_REG_SP) == STACK
                    and [mu.reg_read(r) for r in kept] == [0x4040 + i for i in range(len(kept))]
                    and not RO_WRITES)
    seen['r0'] = mu.reg_read(UC_ARM_REG_R0)
    return seen

def signed(v): return v - (1 << 32) if v & 0x80000000 else v
def texts(seen): return [t for _, t, _, _ in seen['log']]
REPLY = (CHANMGR, CH, 0, '00ff', 2)
TAG = (3, 'GalReceiver')   # the log buffer (system) and tag of sendUnexpectedMessage's line

# One process through a run of sessions: (what, gal-version's content or None, whether it can be
# emptied). None as the session: no version request yet.
SESSIONS = [("no session yet", None, None), ("1.6 (no file)", None, True), ("1.7", b'\x01\x07', True),
            ("6.1", b'\x06\x01', True), ("1.6 again (no file)", None, True), ("5.1", b'\x05\x01', True),
            ("1.7 again", b'\x01\x07', True), ("1.8", b'\x01\x08', True),
            ("a file it refuses (major 0): 1.6", b'\x00\x09', True), ("2.0", b'\x02\x00', True),
            ("6.1, the file can't be emptied", b'\x06\x01', False), ("one byte: 1.6", b'\x07', True)]

def reply_suite(revert, judge):
    """Every case on the library with the sites in revert put back; expected as for the sites in
    judge put back (none: as patched). A list of (what, ok)."""
    out = []
    # the media endpoint's own routing, unchanged by the patch, in a new process
    for mtype in (0x8014, 0x8020):
        mu = reply_machine(revert)
        n = message(mu, mtype, b'\x08\x01\x10\x02\x18\x03')
        s = call(mu, SINK_ROUTE, (SINK, CH, mtype, IOBUF_SP))
        out.append((f"MediaSinkBase::routeMessage, type {mtype:#x}: returns {signed(s['r0'])}, "
                    f"logs {[(p, t, a, b) for p, t, a, b in s['log']]} (want -253, (6, {FAILED!r}, {mtype}, {n}))",
                    s['back'] and not s['stack_fail'] and signed(s['r0']) == -253
                    and s['log'] == [(6, FAILED, mtype, n)] and not s['queue'] and not s['codec']))
    mu = reply_machine(revert)
    message(mu, 0x0001, b'\x00\x00\x00\x01\x67\x42')
    s = call(mu, SINK_ROUTE, (SINK, CH, 0x0001, IOBUF_SP))
    out.append((f"MediaSinkBase::routeMessage, type 0x1: returns {signed(s['r0'])}, handler {s['codec']}, "
                f"logs {texts(s)} (want 0, the payload, no failure)",
                s['back'] and not s['stack_fail'] and s['r0'] == 0
                and s['codec'] == [(SINK, DATA + 2, 6, '000000016742')]
                and FAILED not in texts(s) and SENDING not in texts(s) and DROPPED not in texts(s) and not s['queue']))
    mu = reply_machine(revert)
    message(mu, 0x0001, b'\x00\x00\x00\x01')
    s = call(mu, ROUTE, (ROUTER, CH, IOBUF_SP))
    out.append((f"MessageRouter::routeMessage, type 0x1: handler {len(s['codec'])} call(s), logs {texts(s)}, "
                f"queueOutgoing {s['queue']}, returns {signed(s['r0'])}",
                s['back'] and len(s['codec']) == 1 and SENDING not in texts(s) and DROPPED not in texts(s)
                and FAILED not in texts(s) and not s['queue'] and s['r0'] == 0))

    # the sessions, one after another in one process
    mu = reply_machine(revert)
    for what, content, trunc_ok in SESSIONS:
        if trunc_ok is not None:
            b, _, _, ok = version_request(mu, content, trunc_ok, 0xb1a44 if VERSION_SITE not in judge else 0xb1a46)
            want_req = asked(content) if VERSION_SITE not in judge else (1, 6)
            out.append((f"session {what}: the request {b.hex()} reaches the send (want {want_req[0]}.{want_req[1]})",
                        ok and b == bytes([0, 1, 0, want_req[0], 0, want_req[1]])))
        else:
            want_req = (1, 6)
        is_later = VERSION_SITE not in judge and want_req > (1, 7)
        want_text = DROPPED if is_later and 0xb5692 not in judge else SENDING
        queued = not (is_later and 0xb56b4 not in judge)
        want_queue, want_r0 = ([REPLY], -5) if queued else ([], 0)
        tail = f"(want {want_text[:7]}, queued {queued}, returns {want_r0})"

        s = call(mu, SEND_UNEXPECTED, (ROUTER, CH))
        out.append((f"session {what}: sendUnexpectedMessage logs {s['log']} to {s['tag']}, queueOutgoing "
                    f"{s['queue']}, returns {signed(s['r0'])}, {'back' if s['back'] else 'NOT back'} "
                    f"({s.get('error', 'no error')}) {tail}",
                    s['back'] and [l[:3] for l in s['log']] == [(5, want_text, CH)] and s['tag'] == [TAG]
                    and s['queue'] == want_queue and signed(s['r0']) == want_r0))
        message(mu, 0x8014, b'\x08\x01')
        s = call(mu, ROUTE, (ROUTER, CH, IOBUF_SP))
        out.append((f"session {what}: routeMessage, type 0x8014: logs {texts(s)}, the last to {s['tag'][-1:]}, "
                    f"queueOutgoing {s['queue']}, returns {signed(s['r0'])} {tail}",
                    s['back'] and texts(s) == [FAILED, want_text] and s['tag'][-1:] == [TAG]
                    and s['queue'] == want_queue and signed(s['r0']) == want_r0))
        mu.mem_write(CONTROL, b'\x00\x0b\x08\x01')   # neither a channel open nor a channel close
        s = call(mu, ROUTE_CONTROL, (ROUTER, FRAME_SP, CONTROL, 4))
        out.append((f"session {what}: routeChannelControlMsg, type 0xb: logs {texts(s)} to {s['tag']}, "
                    f"queueOutgoing {s['queue']}, returns {signed(s['r0'])} {tail}",
                    s['back'] and not s['stack_fail'] and texts(s) == [want_text] and s['tag'] == [TAG]
                    and s['queue'] == want_queue and signed(s['r0']) == want_r0))
    return out

ALL = tuple(REPLY_SITES)
print('\nthe reply, patched:')
for msg, ok in reply_suite((), ()):
    check(msg, ok)
print('\nthe reply, before (its three sites as they were): the library\'s own reply in every session')
for msg, ok in reply_suite(ALL, ALL):
    check('before: ' + msg, ok)
for off in ALL:
    print(f'\nthe reply, {off:#x} put back alone: what is left of the patch')
    for msg, ok in reply_suite((off,), (off,)):
        check(f'{off:#x} put back: ' + msg, ok)
print('\njudged as patched: before, and each site put back alone, must fail some check')
for revert in (ALL,) + tuple((off,) for off in ALL):
    failed = [msg for msg, ok in reply_suite(revert, ()) if not ok]
    check(f"{'before' if revert == ALL else f'{revert[0]:#x} put back'}: {len(failed)} check(s) fail"
          + ''.join(f'\n       {msg}' for msg in failed[:3]), len(failed) > 0)

print(f'FAILED: {fails} checks' if fails else 'all ok')
sys.exit(1 if fails else 0)
