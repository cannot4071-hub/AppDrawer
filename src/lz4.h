/*
 * A small LZ4 block compressor and decompressor (the standard block format), for the "LZ4
 * compression" switch. It squeezes the packed pictures of pack.h further, mostly patterns that
 * repeat from row to row, which run-length packing cannot see.
 */
#define LZ4_HASH_BITS 13     /* the most; small inputs use fewer, so there is less to clear */

/* one sequence: literals, then a match (len 0: none, the last one). 0 if it does not fit. */
static int lz4_emit(uint8_t *dst, size_t *o, size_t cap, const uint8_t *lit, size_t nlit,
                    size_t offset, size_t len) {
    if (*o + nlit + nlit / 255 + len / 255 + 8 > cap) return 0;
    size_t m = len ? len - 4 : 0;
    uint8_t *d = dst + *o;
    *d++ = (uint8_t)(((nlit < 15 ? nlit : 15) << 4) | (m < 15 ? m : 15));
    if (nlit >= 15) {
        size_t r = nlit - 15;
        for (; r >= 255; r -= 255) *d++ = 255;
        *d++ = (uint8_t)r;
    }
    memcpy(d, lit, nlit);
    d += nlit;
    if (len) {
        *d++ = (uint8_t)offset;
        *d++ = (uint8_t)(offset >> 8);
        if (m >= 15) {
            size_t r = m - 15;
            for (; r >= 255; r -= 255) *d++ = 255;
            *d++ = (uint8_t)r;
        }
    }
    *o = (size_t)(d - dst);
    return 1;
}

/* Returns the compressed size, or 0 if it would not fit in cap. */
static size_t lz4_compress(const uint8_t *src, size_t n, uint8_t *dst, size_t cap) {
    uint32_t seen[1 << LZ4_HASH_BITS];          /* position + 1 */
    int bits = 8;
    while (bits < LZ4_HASH_BITS && ((size_t)1 << bits) < n / 2) bits++;
    memset(seen, 0, sizeof(uint32_t) << bits);
    size_t i = 0, from = 0, o = 0, misses = 0;
    /* the format's end rules: a match starts 12 bytes or more before the end, and the last
     * 5 bytes are literals */
    while (n >= 13 && i <= n - 12) {
        uint32_t v = get32(src + i);
        uint32_t h = (v * 2654435761u) >> (32 - bits);
        size_t at = seen[h];
        seen[h] = (uint32_t)(i + 1);
        if (!at || i - (at - 1) > 65535 || get32(src + at - 1) != v) {
            i += 1 + (misses++ >> 6);           /* hurry through what will not compress */
            continue;
        }
        misses = 0;
        size_t m = at - 1, len = 4;
        while (i > from && m > 0 && src[i - 1] == src[m - 1]) { i--; m--; len++; }
        while (i + len < n - 5 && src[m + len] == src[i + len]) len++;
        if (!lz4_emit(dst, &o, cap, src + from, i - from, i - m, len)) return 0;
        i += len;
        from = i;
        if (i <= n - 12)                        /* so the next match can start just behind */
            seen[(get32(src + i - 2) * 2654435761u) >> (32 - bits)] = (uint32_t)(i - 1);
    }
    return lz4_emit(dst, &o, cap, src + from, n - from, 0, 0) ? o : 0;
}

/* Adds the extra length bytes to *len. 0 if the input ends first. */
static int lz4_more(const uint8_t **s, const uint8_t *end, size_t *len) {
    uint8_t b;
    do {
        if (*s >= end) return 0;
        b = *(*s)++;
        *len += b;
    } while (b == 255);
    return 1;
}

/* 1 if src decompressed to exactly size bytes; never reads or writes outside either buffer. */
static int lz4_decompress(const uint8_t *src, size_t n, uint8_t *dst, size_t size) {
    const uint8_t *s = src, *end = src + n;
    size_t o = 0;
    while (s < end) {
        unsigned token = *s++;
        size_t nlit = token >> 4;
        if (nlit == 15 && !lz4_more(&s, end, &nlit)) return 0;
        if (nlit > (size_t)(end - s) || nlit > size - o) return 0;
        memcpy(dst + o, s, nlit);
        s += nlit;
        o += nlit;
        if (s == end) break;
        if (end - s < 2) return 0;
        size_t offset = s[0] | (size_t)s[1] << 8, len = token & 15;
        s += 2;
        if (len == 15 && !lz4_more(&s, end, &len)) return 0;
        len += 4;
        if (!offset || offset > o || len > size - o) return 0;
        if (offset >= len) memcpy(dst + o, dst + o - offset, len);
        else {                                  /* a repeating pattern: copy it, doubling */
            memcpy(dst + o, dst + o - offset, offset);
            for (size_t done = offset; done < len; ) {
                size_t k = done < len - done ? done : len - done;
                memcpy(dst + o + done, dst + o, k);
                done += k;
            }
        }
        o += len;
    }
    return o == size;
}
