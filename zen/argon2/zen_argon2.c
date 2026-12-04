/*
 * Argon2id for Vault for Zen: the reference implementation (src/, untouched, release 20190702)
 * built into WebAssembly, with only what it needs from the C library written out below.
 *
 * The page asks for memory with zen_alloc, puts the password and salt there, calls zen_argon2id,
 * reads the key, wipes everything (zen_wipe) and throws the whole module away.
 */
#include <stdint.h>
#include <stddef.h>
#include "src/argon2.h"
#include "src/core.h"

/* ---- Memory: one run per module, so a simple bump allocator does; nothing is ever given back. ---- */
extern unsigned char __heap_base;
static uintptr_t top = 0;

void *malloc(size_t n) {
    if (top == 0) top = (uintptr_t)&__heap_base;
    uintptr_t at = (top + 63) & ~(uintptr_t)63;
    uintptr_t end = at + n;
    if (end < at) return NULL;
    size_t have = __builtin_wasm_memory_size(0) * 65536;
    if (end > have) {
        size_t pages = (end - have + 65535) / 65536;
        if (__builtin_wasm_memory_grow(0, pages) == (size_t)-1) return NULL;
    }
    top = end;
    return (void *)at;
}

void free(void *p) { (void)p; }

/* With bulk memory on, these become single WebAssembly instructions, not calls back into themselves. */
void *memcpy(void *dst, const void *src, size_t n) { __builtin_memcpy(dst, src, n); return dst; }
void *memmove(void *dst, const void *src, size_t n) { __builtin_memmove(dst, src, n); return dst; }
void *memset(void *dst, int c, size_t n) { __builtin_memset(dst, c, n); return dst; }
int memcmp(const void *a, const void *b, size_t n) {
    const unsigned char *x = a, *y = b;
    for (size_t i = 0; i < n; i++) if (x[i] != y[i]) return x[i] - y[i];
    return 0;
}
size_t strlen(const char *s) { size_t n = 0; while (s[n]) n++; return n; }

/* ---- What the page calls ---- */
__attribute__((export_name("zen_alloc")))
void *zen_alloc(size_t n) { return malloc(n); }

/* Zeroes everything handed out so far (the password, the key, Argon2's own memory). */
__attribute__((export_name("zen_wipe")))
void zen_wipe(void) {
    uintptr_t from = (uintptr_t)&__heap_base;
    if (top > from) secure_wipe_memory((void *)from, top - from);
}

/*
 * Argon2id, version 1.3, the same as Bouncy Castle on the phone: [m] KiB, [t] passes, [p] lanes.
 * Returns 0 (ARGON2_OK) or Argon2's own error number.
 */
__attribute__((export_name("zen_argon2id")))
int zen_argon2id(uint8_t *pwd, uint32_t pwdlen, uint8_t *salt, uint32_t saltlen,
                 uint8_t *secret, uint32_t secretlen, uint8_t *ad, uint32_t adlen,
                 uint32_t t, uint32_t m, uint32_t p, uint8_t *out, uint32_t outlen) {
    argon2_context c;
    c.out = out; c.outlen = outlen;
    c.pwd = pwd; c.pwdlen = pwdlen;
    c.salt = salt; c.saltlen = saltlen;
    c.secret = secretlen ? secret : NULL; c.secretlen = secretlen;
    c.ad = adlen ? ad : NULL; c.adlen = adlen;
    c.t_cost = t; c.m_cost = m; c.lanes = p; c.threads = 1;
    c.version = ARGON2_VERSION_13;
    c.allocate_cbk = NULL; c.free_cbk = NULL;
    c.flags = ARGON2_DEFAULT_FLAGS;
    return argon2_ctx(&c, Argon2_id);
}

/* ---- argon2_ctx, as in the reference argon2.c (left out: it brings the text encoding with it) ---- */
int argon2_ctx(argon2_context *context, argon2_type type) {
    int result = validate_inputs(context);
    uint32_t memory_blocks, segment_length;
    argon2_instance_t instance;
    if (ARGON2_OK != result) return result;
    if (Argon2_d != type && Argon2_i != type && Argon2_id != type) return ARGON2_INCORRECT_TYPE;
    memory_blocks = context->m_cost;
    if (memory_blocks < 2 * ARGON2_SYNC_POINTS * context->lanes) memory_blocks = 2 * ARGON2_SYNC_POINTS * context->lanes;
    segment_length = memory_blocks / (context->lanes * ARGON2_SYNC_POINTS);
    memory_blocks = segment_length * (context->lanes * ARGON2_SYNC_POINTS);
    instance.version = context->version;
    instance.memory = NULL;
    instance.passes = context->t_cost;
    instance.memory_blocks = memory_blocks;
    instance.segment_length = segment_length;
    instance.lane_length = segment_length * ARGON2_SYNC_POINTS;
    instance.lanes = context->lanes;
    instance.threads = context->threads;
    instance.type = type;
    if (instance.threads > instance.lanes) instance.threads = instance.lanes;
    result = initialize(&instance, context);
    if (ARGON2_OK != result) return result;
    result = fill_memory_blocks(&instance);
    if (ARGON2_OK != result) return result;
    finalize(context, &instance);
    return ARGON2_OK;
}
