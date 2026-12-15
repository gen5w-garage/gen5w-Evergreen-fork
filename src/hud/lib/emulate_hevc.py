#!/usr/bin/env python3
"""Run patch_library_hevc.py's result in an emulator (unicorn): the library loaded as the linker
would (each PT_LOAD at its address, the relocations applied, at an address of its own), its
imports faked (memory, strings, the log), and each changed path run on the library given and on
the same library with its sites as they were ("before"; the appended code then unreachable).

  - the Setup parse (MessageLite::ParseFromArray on a Setup, then on an
    AudioFocusRequestNotification, the same parse code): types 1, 3, 7 and 9; 7 parses in a
    Setup only, and only patched;
  - VideoSink::handleSetup with 3, 5 and 7, with 3 or 7 offered: the phone's callback, the
    config reply and the return value, and the type kept at 0x4c (7 only when 7 was offered);
  - ProjectionRenderer::updateCodec making a codec, with the codec type offered and the Setup's:
    the MIME type the format names and the decoder is made for (the same text: video/hevc only
    for 7 offered and 7 chosen), and the calls (configure, scaling, start, buffers, the two
    threads), the same as before for everything but 7 and 7;
  - updateCodec when the decoder can't be made (the GalMediaCodec holds no MediaCodec): nothing
    configured, started or threaded, the format destroyed, the codec emptied (deleted once), the
    renderer stopped, back with sp, r4-r11 and the stack guard kept; before, it went on to
    configure;
  - the discovery reply (VideoSink::addDiscoveryInfo into a ServiceDiscoveryResponse, then
    ByteSize and SerializeWithCachedSizesToArray): with 3 offered, the same bytes as before (even
    with a Setup type left at 0x4c), and 0x4c emptied; with 7, field 10 = 7 in each video
    configuration and nothing else changed; in each case the length written is ByteSize's;
  - the library as it was, judged as patched, fails each part's H.265 cases; and each site put
    back on its own (a mutation) makes some check fail.

Usage: emulate_hevc.py <patched .so>     exit 0 all ok, 1 a check failed, 2 usage
Needs: pip install unicorn capstone (tested with unicorn 2.1); patch_library_hevc.py beside it
(its SITES).
"""
import struct
import sys
from pathlib import Path
from unicorn import Uc, UC_ARCH_ARM, UC_MODE_THUMB, UC_HOOK_CODE, UcError
from unicorn.arm_const import *

if len(sys.argv) != 2:
    print(__doc__.split('\n\n')[-1].strip())
    sys.exit(2)
sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True
from patch_library_hevc import SITES  # noqa: E402

LIB = open(sys.argv[1], 'rb').read()
BASE = 0x40000000
STACK = 0x7f000000
HEAP, HEAP_SIZE = 0x10000000, 0x400000
OBJ = 0x20000000          # objects made by hand, and where calls return to
RET = OBJ + 0x100
TRAP = 0x30000000         # one 0x40-byte slot per import the library names
KUSER = 0xffff0000        # the kernel's user helpers: memory barrier, cmpxchg, TLS
TLS = OBJ + 0xf000
CANARY = 0x5aa5c33c
fails = 0


def check(msg, cond):
    global fails
    print(('ok   ' if cond else 'FAIL ') + msg)
    if not cond: fails += 1
    return cond


def u32(b, o): return struct.unpack_from('<I', b, o)[0]


def cstr(b, o):
    return bytes(b[o:b.index(b'\0', o)]).decode('latin-1')


# The image: PT_LOADs at their addresses, then the relocations
phoff, (phentsize, phnum) = u32(LIB, 0x1c), struct.unpack_from('<HH', LIB, 0x2a)
loads, dyn = [], None
for i in range(phnum):
    p = struct.unpack_from('<8I', LIB, phoff + i * phentsize)
    if p[0] == 1: loads.append(p)
    if p[0] == 2: dyn = p
IMAGE_SIZE = (max(p[2] + p[5] for p in loads) + 0xfff) & ~0xfff
image = bytearray(IMAGE_SIZE)
for p in loads:
    image[p[2]:p[2] + p[4]] = LIB[p[1]:p[1] + p[4]]
tags = {}
for o in range(dyn[1], dyn[1] + dyn[4], 8):
    tag, val = struct.unpack_from('<iI', LIB, o)
    if tag == 0: break
    tags[tag] = val
SYMTAB, STRTAB = tags[6], tags[5]


def sym(i):
    name, value, _, _, _, shndx = struct.unpack_from('<IIIBBH', image, SYMTAB + 16 * i)
    return cstr(image, STRTAB + name), value, shndx


IMPORTS = {}              # trap address -> name
TRAP_OF = {}              # name -> trap address
SLOT_NAME = {}            # GOT slot -> import name (the PLT's)


def trap(name):
    if name not in TRAP_OF:
        TRAP_OF[name] = TRAP + 0x40 * len(TRAP_OF)
        IMPORTS[TRAP_OF[name]] = name
    return TRAP_OF[name]


def relocate(start, size):
    for o in range(start, start + size, 8):
        off, info = struct.unpack_from('<II', image, o)
        rtype, s = info & 0xff, info >> 8
        if rtype == 23:                                   # R_ARM_RELATIVE
            struct.pack_into('<I', image, off, (u32(image, off) + BASE) & 0xffffffff)
            continue
        name, value, shndx = sym(s)
        target = BASE + value if shndx else trap(name)
        if rtype == 2:                                    # R_ARM_ABS32
            struct.pack_into('<I', image, off, (u32(image, off) + target) & 0xffffffff)
        elif rtype in (21, 22):                           # R_ARM_GLOB_DAT, R_ARM_JUMP_SLOT
            struct.pack_into('<I', image, off, target)
            if rtype == 22: SLOT_NAME[off] = name
        else:
            raise SystemExit(f'relocation type {rtype} at {off:#x} not handled')


relocate(tags[17], tags[18])
relocate(tags[23], tags[2])


def arm_imm(ins):
    imm, rot = ins & 0xff, ((ins >> 8) & 0xf) * 2
    return ((imm >> rot) | (imm << (32 - rot))) & 0xffffffff if rot else imm


# The PLT: each entry's GOT slot, so its import (add ip, pc, #a; add ip, ip, #b; ldr pc, [ip, #c]!)
PLT = {}
shoff, (shentsize, shnum, shstrndx) = u32(LIB, 0x20), struct.unpack_from('<HHH', LIB, 0x2e)
secs = [struct.unpack_from('<10I', LIB, shoff + i * shentsize) for i in range(shnum)]
for s in secs:
    if cstr(LIB, secs[shstrndx][4] + s[0]) == '.plt':
        for a in range(s[3] + 20, s[3] + s[5], 12):
            w = struct.unpack_from('<3I', image, a)
            slot = a + 8 + arm_imm(w[0]) + arm_imm(w[1]) + (w[2] & 0xfff)
            PLT[BASE + a] = SLOT_NAME[slot]
assert PLT[BASE + 0xa53b8] == '__android_log_buf_print' and PLT[BASE + 0xa534c] == '_Znwj'

# The sites as they were, for "before" and the mutations
ORIG = {off: orig for off, orig, new, what in SITES}
WHAT = {off: what for off, orig, new, what in SITES}
for off, orig, new, what in SITES:
    assert bytes(LIB[off:off + len(new)]) == new, f'{off:#x} is not patched in {sys.argv[1]}'

# Addresses in the library
SETUP_CTOR, AFRN_CTOR, PARSE_FROM_ARRAY = 0x1536e4, 0x153890, 0x16ccbc
HANDLE_SETUP, SEND_CONFIG, SET_VIDEO_FOCUS = 0xbcadc, 0xb5488, 0xbca18
UPDATE_CODEC = 0xb74d8
STRING_CTOR, STRING_DTOR, MAP_CTOR, PAIR_MAKE, PAIR_COPY, MAP_INSERT, PAIR_DTOR = \
    0xa9f14, 0xa9e70, 0xaa074, 0xaf98c, 0xaf9a4, 0xb032e, 0xaf434
COPY_FORMAT, FORMAT_DTOR = 0xb019a, 0xb0122
CODEC_CTOR, CONFIGURE, SCALING, START, GET_BUFFERS = 0xb2b04, 0xb3000, 0xb2a98, 0xb295c, 0xb2a30
THREAD_CTOR, THREAD_START = 0xbda54, 0xbda80
SDR_CTOR, ADD_DISCOVERY, SDR_BYTESIZE, SERIALIZE_TO_ARRAY, CONFIG_CTOR = \
    0x151104, 0xbcbec, 0x144a2c, 0x16d080, 0x151460


class Machine:
    """The library in a fresh emulator; revert: the sites put back as they were."""

    def __init__(self, revert=()):
        mu = self.mu = Uc(UC_ARCH_ARM, UC_MODE_THUMB)
        img = bytearray(image)
        for off in revert:
            img[off:off + len(ORIG[off])] = ORIG[off]
        mu.mem_map(BASE, IMAGE_SIZE)
        mu.mem_write(BASE, bytes(img))
        mu.mem_map(STACK - 0x10000, 0x20000)
        mu.mem_map(HEAP, HEAP_SIZE)
        mu.mem_map(OBJ, 0x10000)
        mu.mem_map(TRAP, 0x10000)
        mu.mem_map(KUSER, 0x1000)
        mu.mem_write(TRAP_OF['__stack_chk_guard'], struct.pack('<I', CANARY))
        self.brk = HEAP
        self.fakes = {}      # address -> handler(machine) for library functions faked per case
        self.calls = []      # (name, args) of imports and fakes, in order
        self.log = []

    def w(self, a, v): self.mu.mem_write(a, struct.pack('<I', v & 0xffffffff))
    def r(self, a): return struct.unpack('<I', bytes(self.mu.mem_read(a, 4)))[0]
    def str_at(self, a): return bytes(self.mu.mem_read(a, 200)).split(b'\0')[0].decode('latin-1')
    def reg(self, n): return self.mu.reg_read(n)

    def alloc(self, n, fill=0):
        a = self.brk
        self.brk += (max(n, 4) + 15) & ~7
        assert self.brk < HEAP + HEAP_SIZE
        self.mu.mem_write(a, bytes([fill]) * n)
        return a

    def ret(self, v=0):
        self.mu.reg_write(UC_ARM_REG_R0, v & 0xffffffff)
        self.mu.reg_write(UC_ARM_REG_PC, self.mu.reg_read(UC_ARM_REG_LR))

    def args(self):
        return [self.mu.reg_read(r) for r in (UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2, UC_ARM_REG_R3)]

    def stack_arg(self, i):
        return self.r(self.mu.reg_read(UC_ARM_REG_SP) + 4 * i)

    def imp(self, name):
        a = self.args()
        mu = self.mu
        if name in ('_Znwj', '_Znaj', 'malloc'):
            return self.ret(self.alloc(a[0]))
        if name == 'calloc':
            return self.ret(self.alloc(a[0] * a[1]))
        if name == 'realloc':
            n = self.alloc(a[1])
            if a[0]: mu.mem_write(n, bytes(mu.mem_read(a[0], a[1])))
            return self.ret(n)
        if name == '_ZNSt12__node_alloc11_M_allocateERj':      # STLport's: the size by reference
            return self.ret(self.alloc(self.r(a[0])))
        if name in ('_ZdlPv', '_ZdaPv', 'free', '_ZNSt12__node_alloc13_M_deallocateEPvj'):
            self.calls.append((name, a[0]))
            return self.ret(0)
        if name == 'memset':
            mu.mem_write(a[0], bytes([a[1] & 0xff]) * a[2]); return self.ret(a[0])
        if name in ('memcpy', 'memmove'):
            mu.mem_write(a[0], bytes(mu.mem_read(a[1], a[2]))); return self.ret(a[0])
        if name == 'memcmp':
            x, y = bytes(mu.mem_read(a[0], a[2])), bytes(mu.mem_read(a[1], a[2]))
            return self.ret(0 if x == y else (-1 if x < y else 1))
        if name == 'strlen':
            return self.ret(len(self.str_at(a[0])))
        if name == '__android_log_buf_print':
            self.log.append(self.str_at(a[3])); return self.ret(1)
        if name == '__android_log_print':
            self.log.append(self.str_at(a[2])); return self.ret(1)
        if name in ('fprintf', 'fflush'):                  # protobuf's own log (stderr)
            if name == 'fprintf': self.log.append(self.str_at(a[1]))
            return self.ret(0)
        if name == '__sprintf_chk':
            fmt, v = self.str_at(a[3]), self.stack_arg(0)
            text = (fmt.replace('%d', str(v - (1 << 32) if v & 0x80000000 else v)) + '\0').encode()
            mu.mem_write(a[0], text); return self.ret(len(text) - 1)
        if name == '__stack_chk_fail':
            self.calls.append((name,)); self.stack_fail = True; mu.emu_stop(); return
        if name.startswith('pthread_') or name.startswith('_ZNK7android7RefBase') or name == '__cxa_guard_release':
            self.calls.append((name,)); return self.ret(0)
        if name == '__cxa_guard_acquire':
            return self.ret(0)
        self.calls.append(('unknown import', name)); self.unknown = True
        return self.ret(0)

    def call(self, fn, args, limit=200000):
        """fn(args) (fn an address in the library, or a hand-made one) returning to RET."""
        mu = self.mu
        self.stack_fail = self.unknown = False
        self.error = None
        start = BASE + fn if fn < IMAGE_SIZE else fn

        def hook(uc, addr, size, ud):
            if addr == RET:
                uc.emu_stop(); return
            if addr in self.fakes:
                self.fakes[addr](self); return
            name = PLT.get(addr) or IMPORTS.get(addr & ~1)
            if name:
                self.imp(name)
            elif addr & ~1 == KUSER + 0xfa0:                 # __kuser_memory_barrier
                self.ret(self.args()[0])
            elif addr & ~1 == KUSER + 0xfc0:                 # __kuser_cmpxchg(old, new, ptr): 0 and C when swapped
                old, new, ptr, _ = self.args()
                swapped = self.r(ptr) == old
                if swapped: self.w(ptr, new)
                cpsr = uc.reg_read(UC_ARM_REG_CPSR)
                uc.reg_write(UC_ARM_REG_CPSR, cpsr | (1 << 29) if swapped else cpsr & ~(1 << 29))
                self.ret(0 if swapped else 1)
            elif addr & ~1 == KUSER + 0xfe0:                 # __kuser_get_tls
                self.ret(TLS)
        h = mu.hook_add(UC_HOOK_CODE, hook)
        kept = [UC_ARM_REG_R4, UC_ARM_REG_R5, UC_ARM_REG_R6, UC_ARM_REG_R7, UC_ARM_REG_R8, UC_ARM_REG_R9,
                UC_ARM_REG_R10, UC_ARM_REG_R11]
        for i, r in enumerate(kept): mu.reg_write(r, 0x4040 + i)
        for r, v in zip((UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2, UC_ARM_REG_R3), args): mu.reg_write(r, v)
        mu.reg_write(UC_ARM_REG_SP, STACK)
        mu.reg_write(UC_ARM_REG_LR, RET | 1)
        try:
            mu.emu_start(start | 1, 0, count=limit)
        except UcError as e:
            self.error = f'{e} at {mu.reg_read(UC_ARM_REG_PC):#x}'
        finally:
            mu.hook_del(h)
        self.back = (mu.reg_read(UC_ARM_REG_PC) == RET and mu.reg_read(UC_ARM_REG_SP) == STACK
                     and [mu.reg_read(r) for r in kept] == [0x4040 + i for i in range(len(kept))]
                     and not self.stack_fail and self.error is None)
        return mu.reg_read(UC_ARM_REG_R0)

    def fake(self, addr, name, result=0, record=None):
        """The library function at addr: recorded (record(m) -> its arguments) and returning result."""
        def h(m):
            m.calls.append((name, record(m) if record else tuple(m.args())))
            m.ret(result(m) if callable(result) else result)
        self.fakes[BASE + addr] = h


def signed(v): return v - (1 << 32) if v & 0x80000000 else v


# 1. The Setup parse. Setup and AudioFocusRequestNotification share it (one body); its type is
#    field 1 (has-bit 1 at 0x1c, value at 0x24).
def parse(revert, ctor, t):
    m = Machine(revert)
    obj = m.alloc(0x40)
    m.call(ctor, (obj,))
    data = OBJ + 0x800
    m.mu.mem_write(data, bytes([0x08, t]))
    ok = m.call(PARSE_FROM_ARRAY, (obj, data, 2))
    return m, ok & 0xff, m.r(obj + 0x1c) & 1, m.r(obj + 0x24)


def parse_cases(revert, judge):
    results = []
    for ctor, kind in ((SETUP_CTOR, 'Setup'), (AFRN_CTOR, 'AudioFocusRequestNotification')):
        for t in (1, 3, 7, 9):
            m, ok, has, v = parse(revert, ctor, t)
            want = t in (1, 3) or (t == 7 and kind == 'Setup' and 0x164ff2 not in judge)
            results.append((f'parse {kind} type {t}: {"parsed" if ok else "refused"}, type '
                            f'{"kept " + str(v) if has else "not kept"} (want {"parsed" if want else "refused"}'
                            f'{", calls " + str(m.calls) if m.unknown else ""})',
                            m.back and not m.unknown and bool(ok) == want and bool(has) == want and (not has or v == t)))
    return results


# 2. VideoSink::handleSetup(sink, type): the phone's callback (sink 0x3c, method 0x14), sendConfig(2),
#    setVideoFocus when the sink's byte 0x34 says so.
def handle_setup(revert, offer, t, focus=1):
    m = Machine(revert)
    sink = OBJ + 0x1000
    m.mu.mem_write(sink, bytes(0x60))
    m.w(sink + 0x14, offer)
    m.w(sink + 0x4c, 0x55)
    m.mu.mem_write(sink + 0x34, bytes([focus]))
    cb, vt = OBJ + 0x1100, OBJ + 0x1180
    m.w(sink + 0x3c, cb)
    m.w(cb, vt)
    m.w(vt + 0x14, OBJ + 0x1201)
    m.fakes[OBJ + 0x1200] = lambda mm: (mm.calls.append(('setupCallback', mm.args()[1])), mm.ret(0))
    m.fake(SEND_CONFIG, 'sendConfig', record=lambda mm: mm.args()[1])
    m.fake(SET_VIDEO_FOCUS, 'setVideoFocus', record=lambda mm: tuple(mm.args()[1:3]))
    r = signed(m.call(HANDLE_SETUP, (sink, t)))
    return m, r, m.r(sink + 0x4c)


def handle_setup_cases(revert, judge):
    results = []
    for offer in (3, 7):
        for t in (3, 5, 7):
            m, r, kept = handle_setup(revert, offer, t)
            took = t == 3 or (t == 7 and offer == 7 and 0xbcaf2 not in judge)
            calls = [c for c in m.calls if c[0] in ('setupCallback', 'sendConfig', 'setVideoFocus')]
            want_calls = [('setupCallback', t), ('sendConfig', 2), ('setVideoFocus', (1, 1))] if took else []
            want_kept = t if took and 0xbcaf2 not in judge else 0x55
            results.append((f'handleSetup, {offer} offered, Setup {t}: returns {r}, {calls}, 0x4c {kept:#x} '
                            f'(want {0 if took else -8}, {want_calls}, {want_kept:#x})',
                            m.back and r == (0 if took else -8) and calls == want_calls and kept == want_kept))
    return results


# 3. ProjectionRenderer::updateCodec making a codec: the renderer (its sink at 0, state 2 at 4, a
#    surface at 8, width and height at 0xc and 0x10, no codec at 0x14/0x18) and the sink (the type
#    offered at 0x14, the Setup's at 0x4c). The format's strings, the GalMediaCodec constructor and
#    what it is called with are faked; the shared pointers are the library's own.
RENDERER, SINK, CODEC_VT = OBJ + 0x2000, OBJ + 0x2200, OBJ + 0x2300
MEDIACODEC = OBJ + 0x2400


def update_codec(revert, offer, setup, made=True):
    m = Machine(revert)
    m.mu.mem_write(RENDERER, bytes(0x94))
    m.mu.mem_write(SINK, bytes(0x60))
    m.w(RENDERER, SINK); m.w(RENDERER + 4, 2); m.w(RENDERER + 8, OBJ + 0x2800)
    m.w(RENDERER + 0xc, 1920); m.w(RENDERER + 0x10, 1080)
    m.w(SINK + 0x14, offer); m.w(SINK + 0x4c, setup)
    m.w(CODEC_VT + 4, OBJ + 0x2501)              # the deleting destructor
    m.fakes[OBJ + 0x2500] = lambda mm: (mm.calls.append(('codec deleted', mm.args()[0])), mm.ret(0))
    m.strings = []

    def string_ctor(mm):
        mm.strings.append((mm.args()[1], mm.str_at(mm.args()[1])))
        mm.ret(mm.args()[0])
    m.fakes[BASE + STRING_CTOR] = string_ctor
    for a in (STRING_DTOR, MAP_CTOR, PAIR_MAKE, PAIR_COPY, MAP_INSERT, PAIR_DTOR):   # the format's other parts
        m.fakes[BASE + a] = lambda mm: mm.ret(mm.args()[0])
    m.fake(COPY_FORMAT, 'copy format', result=lambda mm: mm.args()[0],
           record=lambda mm: (mm.args()[0] - STACK + 0x178, mm.args()[1] - STACK + 0x178))
    m.fake(FORMAT_DTOR, 'format dtor', record=lambda mm: mm.args()[0] - STACK + 0x178)

    def codec_ctor(mm):
        a = mm.args()
        mm.calls.append(('GalMediaCodec', mm.str_at(a[1]), a[1], a[2], a[3]))
        mm.w(a[0], CODEC_VT); mm.w(a[0] + 0x10, MEDIACODEC if made else 0)
        mm.ret(a[0])
    m.fakes[BASE + CODEC_CTOR] = codec_ctor
    for a, name in ((CONFIGURE, 'configure'), (SCALING, 'setVideoScalingMode'), (START, 'start'),
                    (GET_BUFFERS, 'getBuffers'), (THREAD_START, 'Thread::start')):
        m.fake(a, name, record=lambda mm: mm.r(mm.args()[0] + 0x10) if mm.args()[0] else None)
    m.fake(THREAD_CTOR, 'Thread', result=lambda mm: mm.args()[0], record=lambda mm: ())
    m.call(UPDATE_CODEC, (RENDERER,))
    return m


def mime_of(m):
    """The format's MIME text and pointer (the string after "mime"), and the constructor's."""
    keys = [s for _, s in m.strings]
    if 'mime' not in keys or keys.index('mime') + 1 >= len(keys): return None
    fmt = m.strings[keys.index('mime') + 1]
    ctor = [c for c in m.calls if c[0] == 'GalMediaCodec']
    return fmt, (ctor[0][1], ctor[0][2]) if ctor else None


MADE_CALLS = ['GalMediaCodec', 'copy format', 'configure', 'format dtor', 'setVideoScalingMode', 'start',
              'getBuffers', 'Thread', 'Thread::start', 'Thread', 'Thread::start', 'format dtor']
DECODER_CALLS = set(MADE_CALLS) | {'codec deleted'}


def update_codec_cases(revert, judge):
    results = []
    for offer, setup in ((3, 3), (3, 0), (3, 7), (7, 0), (7, 3), (7, 7)):
        m = update_codec(revert, offer, setup)
        mm = mime_of(m)
        hevc = offer == 7 and setup == 7 and 0xb7536 not in judge
        want = 'video/hevc' if hevc else 'video/avc'
        seq = [c[0] for c in m.calls if c[0] in DECODER_CALLS]
        ok = (m.back and mm is not None and mm[0][1] == want and mm[1] == (mm[0][1], mm[0][0])
              and m.strings[0][1] == 'mime' and seq == MADE_CALLS
              and m.r(RENDERER + 0x18) != 0 and m.r(RENDERER + 4) == 2)
        results.append((f'updateCodec, {offer} offered, Setup {setup}: format mime {mm and mm[0][1]}, '
                        f'decoder {mm and mm[1] and mm[1][0]} (want {want}, the same pointer); calls {seq}', ok))
    # no decoder for the type
    m = update_codec(revert, 7, 7, made=False)
    seq = [c for c in m.calls if c[0] in DECODER_CALLS]
    guarded = 0xb7676 not in judge
    if guarded:
        ok = (m.back and [c[0] for c in seq] == ['GalMediaCodec', 'format dtor', 'codec deleted']
              and seq[1][1] == 0x1c and m.r(RENDERER + 0x18) == 0 and m.r(RENDERER + 4) == 3
              and not m.unknown)
        want = 'the codec made, the format destroyed (sp+0x1c), the codec deleted; slot 0, state 3, back'
    else:
        ok = m.back and 'configure' in [c[0] for c in seq]
        want = 'on to configure with no MediaCodec'
    results.append((f'updateCodec, no decoder: {[c[0] for c in seq]}, slot {m.r(RENDERER + 0x18):#x}, '
                    f'state {m.r(RENDERER + 4)}, back {m.back} {m.error or ""} (want {want})', ok))
    return results


# 4. The discovery reply: a ServiceDiscoveryResponse, the sink's three video configurations
#    (shared pointers: count, object) added by VideoSink::addDiscoveryInfo, then its size and bytes.
CONFIGS = [  # resolution, frame rate, width margin, height margin, density, decoder depth, aspect, real density
    (3, 1, 0, 360, 240, 3, 10000, 167), (2, 1, 0, 240, 160, 3, 10000, 167), (1, 1, 0, 0, 160, 3, 10000, 167)]


def discovery(revert, offer, setup):
    m = Machine(revert)
    sink = m.alloc(0x60)
    m.mu.mem_write(sink + 0xc, bytes([3]))       # its channel
    m.w(sink + 0x14, offer); m.w(sink + 0x4c, setup)
    vec = m.alloc(8 * len(CONFIGS))
    for i, c in enumerate(CONFIGS):
        cfg = m.alloc(0x48)
        m.call(CONFIG_CTOR, (cfg,))
        for off, v in zip((0x24, 0x28, 0x2c, 0x30, 0x34, 0x38, 0x40, 0x44), c): m.w(cfg + off, v)
        count = m.alloc(4); m.w(count, 1)
        m.w(vec + 8 * i, count); m.w(vec + 8 * i + 4, cfg)
    m.w(sink + 0x40, vec); m.w(sink + 0x44, vec + 8 * len(CONFIGS)); m.w(sink + 0x48, vec + 8 * len(CONFIGS))
    resp = m.alloc(0x100)
    m.call(SDR_CTOR, (resp,))
    m.call(ADD_DISCOVERY, (sink, resp))
    back = m.back
    size = m.call(SDR_BYTESIZE, (resp,))
    back = back and m.back
    buf = m.alloc(size + 64, fill=0xee)
    end = m.call(SERIALIZE_TO_ARRAY, (resp, buf))
    back = back and m.back
    return m, back, size, end - buf, bytes(m.mu.mem_read(buf, max(0, min(end - buf, size + 64)))), m.r(sink + 0x4c)


def fields(b):
    """A message's fields: (number, value), value an int or bytes."""
    out, i = [], 0
    def varint():
        nonlocal i
        v = s = 0
        while True:
            x = b[i]; i += 1; v |= (x & 0x7f) << s; s += 7
            if not x & 0x80: return v
    while i < len(b):
        key = varint()
        n, wt = key >> 3, key & 7
        if wt == 0: out.append((n, varint()))
        elif wt == 2:
            ln = varint(); out.append((n, b[i:i + ln])); i += ln
        else: raise ValueError(f'wire type {wt}')
    return out


def video_service(b):
    """The video service's MediaSinkService fields and its video configurations' fields."""
    for n, svc in fields(b):
        if n != 1: continue
        for n2, sub in fields(svc):
            if isinstance(sub, bytes):
                try:
                    ms = fields(sub)
                except (ValueError, IndexError):
                    continue
                cfgs = [fields(v) for k, v in ms if k == 4 and isinstance(v, bytes)]
                if cfgs: return ms, cfgs
    return None, None


def discovery_cases(revert, judge):
    """Expected, per configuration: the field set from 0x4c (without offer_codec) or from the
    offer (with it: 7 only), written as field 10 with the serializer's change, else as 7."""
    results = []
    before = tuple(sorted(off for off, *_ in SITES))
    base = discovery(before, 3, 0)[4]
    base_cfgs = video_service(base)[1]
    rest = lambda cs: [[f for f in c if f[0] not in (7, 10)] for c in cs]
    for offer, setup in ((3, 0), (3, 7), (7, 0), (7, 3)):
        m, back, size, written, b, left = discovery(revert, offer, setup)
        try:
            ms, cfgs = video_service(b)
        except (ValueError, IndexError):
            ms, cfgs = None, None
        value = (7 if offer == 7 else 0) if 0xbcd0c not in judge else setup
        tag = 10 if 0x1413ee not in judge else 7
        want = [(tag, value)] if value else []
        want_left = 0 if 0xbcd0c not in judge else setup
        extra = [[f for f in c if f[0] in (7, 10)] for c in cfgs] if cfgs else None
        same = b == base
        ok = (back and written == size and cfgs is not None and len(cfgs) == 3 and dict(ms).get(1) == offer
              and extra == [want] * 3 and rest(cfgs) == rest(base_cfgs) and left == want_left
              and same == (offer == 3 and not want))
        results.append((f'discovery, {offer} offered, Setup type {setup} left at 0x4c: {written} bytes of {size}, '
                        f'service codec {ms and dict(ms).get(1)}, configurations\' field 7/10 {extra}, '
                        f'{"the same bytes as" if same else "not the bytes of"} 3 before, 0x4c then {left} '
                        f'(want {want} each{", the same bytes" if offer == 3 and not want else ""}, 0x4c {want_left})', ok))
    return results


SUITES = [('the Setup parse', parse_cases), ('handleSetup', handle_setup_cases),
          ('updateCodec', update_codec_cases), ('the discovery reply', discovery_cases)]

print('patched:')
for title, suite in SUITES:
    print(f'-- {title}')
    for msg, ok in suite((), ()):
        check(msg, ok)

# Before (every site as it was): the H.265 cases change, the rest hold.
print('\nbefore (each site as it was): what changes, and what must not')
everything = tuple(ORIG)
for title, suite in SUITES:
    for msg, ok in suite(everything, everything):
        check('before: ' + msg, ok)

# The library as it was, judged as patched: each part's H.265 cases fail.
print('\nbefore, judged as patched')
for title, suite in SUITES:
    failed = [msg for msg, ok in suite(everything, ()) if not ok]
    check(f'before, {title}: {len(failed)} check(s) fail' + ''.join(f'\n       {msg}' for msg in failed), len(failed) > 0)

# Each site put back alone, judged as patched: some check must fail.
print('\nmutations: each site put back alone, judged as patched')
for off in ORIG:
    failed = [msg for title, suite in SUITES for msg, ok in suite((off,), ()) if not ok]
    check(f'{off:#x} ({WHAT[off]}) put back: {len(failed)} check(s) fail'
          + ''.join(f'\n       {msg}' for msg in failed[:4]), len(failed) > 0)

print(f'FAILED: {fails} checks' if fails else 'all ok')
sys.exit(1 if fails else 0)
