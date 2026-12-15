@ Code appended to libautoreceiver_infobank.so's added segment by patch_library_hevc.py, which holds
@ its bytes and rebuilds them from here with --assemble (llvm-mc, ld.lld --section-start=.text=0x1c5810).
@ The targets are addresses in the library, given to the linker (--defsym): type_is_valid,
@ setup_refused, config_next, copy_format, format_dtor, drop_codec, setup_vtable_got. Every branch
@ and address is PC-relative: the library loads anywhere.
@
@ The video sink's word at 0x4c (the viewing distance GPM never sets: nativeInit's 0, read only
@ by addDiscoveryInfo) holds the codec type of the phone's Setup instead: emptied when the
@ discovery reply is built, set by handleSetup, read by updateCodec.
        .syntax unified
        .arch   armv7-a
        .eabi_attribute Tag_CPU_arch, 10
        .eabi_attribute Tag_THUMB_ISA_use, 2
        .thumb
        .text
        .globl  setup_type, setup_codec, codec_mime, offer_codec, codec_made

@ Setup::MergePartialFromCodedStream, in place of "bl MediaCodecType_IsValid" with the type in r0
@ and the message in r7. The parse is one body with AudioFocusRequestNotification's, so 7 (H.265)
@ is valid only in a Setup (its vtable, as Setup::Setup loads it); 1-4 as before.
        .thumb_func
setup_type:
        cmp     r0, #7
        beq     1f
        b.w     type_is_valid
1:      ldr     r1, [r7]                @ the message's vtable pointer
        ldr     r2, .Lsetup_got
.Lpc_setup:
        add     r2, pc
        ldr     r2, [r2]
        adds    r2, #8                  @ Setup's
        cmp     r1, r2
        ite     eq
        moveq   r0, #1
        movne   r0, #0
        bx      lr

@ VideoSink::handleSetup, in place of "cmp r5, #3; bne refused" with the sink in r4 and the
@ Setup's type in r5: 3 as before, and 7 when GPM offered 7; the type is kept at 0x4c.
        .thumb_func
setup_codec:
        cmp     r5, #3
        beq     1f
        cmp     r5, #7
        bne     2f
        ldr     r0, [r4, #0x14]         @ the codec type GPM offered
        cmp     r0, #7
        bne     2f
1:      str     r5, [r4, #0x4c]
        bx      lr
2:      b.w     setup_refused           @ -8, as before

@ ProjectionRenderer::updateCodec, in place of "add r1, pc; add r6, pc" (r1 the "mime" key, r6
@ "video/avc", each pc-relative there: lr - 1 and lr + 1) with the renderer in r4 (its sink at
@ 0): video/hevc when GPM offered 7 and the Setup chose 7. r6 names the format's MIME type and
@ the decoder the constructor creates.
        .thumb_func
codec_mime:
        add     r1, lr
        subs    r1, #1
        add     r6, lr
        adds    r6, #1
        ldr     r0, [r4]
        ldr     r3, [r0, #0x14]         @ the codec type offered
        cmp     r3, #7
        bne     1f
        ldr     r3, [r0, #0x4c]         @ the Setup's
        cmp     r3, #7
        bne     1f
        adr     r6, hevc
1:      bx      lr

@ VideoSink::addDiscoveryInfo, for each video configuration, in place of
@ "ldr r1, [r6, #0x4c]; cbz r1, next" with the sink in r6: no Setup type yet for this session;
@ when GPM offers 7, the configuration's field 7 is set to 7 (r1), which the serializer writes
@ as field 10 (its codec type); else no field, as before.
        .thumb_func
offer_codec:
        movs    r1, #0
        str     r1, [r6, #0x4c]
        ldr     r1, [r6, #0x14]         @ the codec type offered
        cmp     r1, #7
        beq     1f
        b.w     config_next
1:      bx      lr

@ ProjectionRenderer::updateCodec, in place of "bl copy_format" (the format copied for
@ configure) with the new GalMediaCodec in r5 and the renderer in r4: when it holds no MediaCodec
@ (no decoder for the type; its constructor logged "create ERROR"), it is not configured or
@ started and no threads are made for it: the format is destroyed, the renderer marked stopped
@ (frames acknowledged and dropped, as after stop()), and the codec emptied as at a shutdown,
@ which then returns. The next surface or resume tries again.
        .thumb_func
codec_made:
        ldr     r3, [r5, #0x10]
        cbz     r3, 1f
        b.w     copy_format
1:      add     r0, sp, #0x1c
        bl      format_dtor
        movs    r0, #3
        str     r0, [r4, #4]
        b.w     drop_codec

        .p2align 2
.Lsetup_got:
        .word   setup_vtable_got - (.Lpc_setup + 4)
hevc:
        .asciz  "video/hevc"
        .p2align 2
