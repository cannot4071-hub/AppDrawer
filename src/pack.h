/*
 * Icons and labels are kept in memory run-length packed, and drawn straight from that form, so no
 * unpacked copy is needed to show them. Lossless.
 *
 * A packed picture is one block: uint32_t at[h + 1], then the rows. at[y] is the byte offset of
 * row y from the start of the block, and at[h] is the size of the whole block. A row is a series
 * of tokens: two bits of kind, six bits of length - 1, then the pixels the kind needs.
 * Pixels are 4 bytes (RGBA), 2 (565, 0 is see-through) or 1 (label coverage).
 */
#define PACK_SKIP 0x00          /* all zero: nothing follows */
#define PACK_RUN  0x40          /* one pixel follows, repeated */
#define PACK_LIT  0x80          /* every pixel follows */
#define PACK_MOST 64

/* __builtin_: the sandbox build is freestanding and would otherwise call memcpy for these */
static inline uint16_t get16(const uint8_t *p) { uint16_t v; __builtin_memcpy(&v, p, 2); return v; }
static inline uint32_t get32(const uint8_t *p) { uint32_t v; __builtin_memcpy(&v, p, 4); return v; }
static inline uint32_t get_px(const uint8_t *p, int bpp) {
    return bpp == 4 ? get32(p) : bpp == 2 ? get16(p) : *p;
}

/* how many pixels from x on are the same as the one at x */
static int run_length(const uint8_t *row, int x, int w, int bpp) {
    uint32_t v = get_px(row + (size_t)x * bpp, bpp);
    int n = 1;
    while (n < PACK_MOST && x + n < w && get_px(row + (size_t)(x + n) * bpp, bpp) == v) n++;
    return n;
}

/* the largest a packed picture can be */
static size_t pack_most(int w, int h, int bpp) {
    return (size_t)(h + 1) * 4 + (size_t)w * h * (bpp + 1);
}

static uint32_t *pack(const void *src, size_t stride, int w, int h, int bpp) {
    uint32_t *at = malloc(pack_most(w, h, bpp));
    if (!at) return NULL;
    uint8_t *base = (uint8_t *)at, *o = base + (size_t)(h + 1) * 4;
    int worth = bpp == 4 ? 2 : 3;          /* shorter repeats cost more than they save */
    for (int y = 0; y < h; y++) {
        const uint8_t *row = (const uint8_t *)src + (size_t)y * stride;
        at[y] = (uint32_t)(o - base);
        for (int x = 0; x < w; ) {
            int n = run_length(row, x, w, bpp);
            if (n >= worth) {
                if (!get_px(row + (size_t)x * bpp, bpp)) {
                    *o++ = (uint8_t)(PACK_SKIP | (n - 1));
                } else {
                    *o++ = (uint8_t)(PACK_RUN | (n - 1));
                    memcpy(o, row + (size_t)x * bpp, bpp);
                    o += bpp;
                }
                x += n;
                continue;
            }
            int from = x;
            x += n;
            while (x < w && x - from < PACK_MOST) {
                int m = run_length(row, x, w, bpp);
                if (m >= worth) break;
                int room = PACK_MOST - (x - from);
                x += m < room ? m : room;
            }
            *o++ = (uint8_t)(PACK_LIT | (x - from - 1));
            memcpy(o, row + (size_t)from * bpp, (size_t)(x - from) * bpp);
            o += (size_t)(x - from) * bpp;
        }
    }
    at[h] = (uint32_t)(o - base);
    uint32_t *fit = realloc(at, at[h]);        /* hand the unused room back */
    return fit ? fit : at;
}

/* a plain copy, for converting; NULL if out of memory */
static void *unpack(const uint32_t *at, int w, int h, int bpp) {
    uint8_t *out = calloc((size_t)w * h, bpp);
    if (!out) return NULL;
    for (int y = 0; y < h; y++) {
        const uint8_t *s = (const uint8_t *)at + at[y];
        uint8_t *d = out + (size_t)y * w * bpp;
        for (int x = 0, n; x < w; x += n) {
            int kind = *s & 0xc0;
            n = (*s++ & 63) + 1;
            if (kind == PACK_LIT) {
                memcpy(d + (size_t)x * bpp, s, (size_t)n * bpp);
                s += (size_t)n * bpp;
            } else if (kind == PACK_RUN) {
                for (int k = 0; k < n; k++) memcpy(d + (size_t)(x + k) * bpp, s, bpp);
                s += bpp;
            }
        }
    }
    return out;
}

/* A block read from a file is only drawn if every row stays inside it. */
static int pack_ok(const uint32_t *at, size_t size, int w, int h, int bpp) {
    size_t head = (size_t)(h + 1) * 4;
    if (size < head || at[0] != head || at[h] != size) return 0;
    for (int y = 0; y < h; y++) {
        if (at[y] > at[y + 1] || at[y + 1] > size) return 0;
        const uint8_t *s = (const uint8_t *)at + at[y], *end = (const uint8_t *)at + at[y + 1];
        int x = 0;
        while (x < w) {
            if (s >= end) return 0;
            int kind = *s & 0xc0, n = (*s++ & 63) + 1;
            if (kind == 0xc0) return 0;
            size_t take = kind == PACK_LIT ? (size_t)n * bpp : kind == PACK_RUN ? (size_t)bpp : 0;
            if (take > (size_t)(end - s)) return 0;
            s += take;
            x += n;
        }
        if (x != w || s != end) return 0;
    }
    return 1;
}
