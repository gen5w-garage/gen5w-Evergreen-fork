@ Code appended to libautoreceiver_infobank.so's added segment by patch_library_nav.py, which holds
@ its bytes and rebuilds them from here with --assemble (llvm-mc, ld.lld --section-start=.text=0x1c56cc).
@ The targets are addresses in the library, given to the linker (--defsym): parse_s, parse_p, handled,
@ send_version, open_plt, read_plt, close_plt, queue_outgoing, and later: the word just past .bss,
@ which the patch adds (the writable segment grown by 4 bytes); its byte says whether this session's
@ version request asks for more than 1.7. Every branch and address is PC-relative: the library loads
@ anywhere.
        .syntax unified
        .arch   armv7-a
        .eabi_attribute Tag_CPU_arch, 10
        .eabi_attribute Tag_THUMB_ISA_use, 2
        .thumb
        .text
        .globl  split, version, log_text, reply

@ After the dump of a navigation-status message the handler parses only 0x8006 (S) and 0x8007 (P);
@ 0x8008 and 0x8009, logged above, are handled with nothing more (return 0).
        .thumb_func
split:
        movw    r3, #0x8006
        cmp     r0, r3
        beq.w   parse_s
        adds    r3, #1
        cmp     r0, r3
        beq.w   parse_p
        b.w     handled

        .p2align 2
@ Controller::sendVersionRequest, in place of "mov r0, r8; bl send" with the request in r4 (and r1):
@ a file of at least two bytes (major, minor; major at least 1) sets the request's major and minor;
@ the file is emptied after one read, so it holds for one session. Then later is set when the request,
@ as it goes out, asks for more than 1.7, and cleared otherwise; then the send, as before.
        .thumb_func
version:
        push.w  {r0-r7, r12, lr}
        sub     sp, #8
        adr     r0, path
        movs    r1, #0                  @ O_RDONLY
        blx     open_plt
        cmp     r0, #0
        blt     done
        mov     r5, r0
        mov     r1, sp
        movs    r2, #4
        blx     read_plt
        mov     r6, r0
        mov     r0, r5
        blx     close_plt
        cmp     r6, #2
        blt     done
        adr     r0, path
        movw    r1, #0x201              @ O_WRONLY | O_TRUNC
        blx     open_plt
        cmp     r0, #0
        blt     use
        blx     close_plt
use:
        ldrb    r0, [sp, #0]
        cmp     r0, #1
        blt     done
        ldrb    r1, [sp, #1]
        ldr     r2, [sp, #24]           @ the saved r4: the request
        strb    r0, [r2, #3]
        strb    r1, [r2, #5]
done:
        ldr     r2, [sp, #24]           @ the request
        ldrb    r0, [r2, #3]            @ major
        ldrb    r1, [r2, #5]            @ minor
        orr.w   r0, r1, r0, lsl #8
        movw    r1, #0x107
        cmp     r0, r1
        ite     hi
        movhi   r0, #1
        movls   r0, #0
        ldr     r1, .Lflag_v
.Lpc_flag_v:
        add     r1, pc
        strb    r0, [r1]
        add     sp, #8
        pop.w   {r0-r7, r12, lr}
        mov     r0, r8
        b.w     send_version

@ MessageRouter::sendUnexpectedMessage, in place of "add r2, pc; add r3, pc" (the log line's tag and
@ format, each pc-relative there: lr - 1 and lr + 1): in a later session the format is "Dropped
@ unexpected message on channel %d" (below); else the library's own "Sending ...".
        .thumb_func
log_text:
        add     r2, lr
        subs    r2, #1
        add     r3, lr
        adds    r3, #1
        ldr.w   r12, .Lflag_l
.Lpc_flag_l:
        add     r12, pc
        ldrb.w  r12, [r12]
        cmp.w   r12, #0
        beq     1f
        adr     r3, dropped
1:      bx      lr

@ MessageRouter::sendUnexpectedMessage, in place of "bl ChannelManager::queueOutgoing" with the reply
@ in r0-r3 and on the stack: queued as before; in a later session nothing is queued and 0 returned,
@ as queueOutgoing returns when it queues one.
        .thumb_func
reply:
        ldr.w   r12, .Lflag_r
.Lpc_flag_r:
        add     r12, pc
        ldrb.w  r12, [r12]
        cmp.w   r12, #0
        bne     1f
        b.w     queue_outgoing
1:      movs    r0, #0
        bx      lr

        .p2align 2
.Lflag_v:
        .word   later - (.Lpc_flag_v + 4)
.Lflag_l:
        .word   later - (.Lpc_flag_l + 4)
.Lflag_r:
        .word   later - (.Lpc_flag_r + 4)
path:
        .asciz  "/data/data/com.google.android.projection.sink/files/evergreen/gal-version"
        .p2align 2
dropped:
        .asciz  "Dropped unexpected message on channel %d"
        .p2align 2
