/*
 * "Color options" for the home screen. The grid is always drawn as 32-bit RGBA; these turn
 * finished pixels into what was chosen. Android has no 4 or 8-bit window buffers, so those are
 * reduced palettes shown in a 16-bit buffer.
 */
#define SCRGB_DATASPACE 411107328          /* ADATASPACE_SCRGB: sRGB curve, for 64-bit */

/* The 16 colours of 4-bit: the old VGA set, {r, g, b} */
static const uint8_t PALETTE4[16][3] = {
    {0,0,0}, {128,0,0}, {0,128,0}, {128,128,0}, {0,0,128}, {128,0,128}, {0,128,128}, {192,192,192},
    {128,128,128}, {255,0,0}, {0,255,0}, {255,255,0}, {0,0,255}, {255,0,255}, {0,255,255},
    {255,255,255}};
static uint32_t g_near4[4096];             /* nearest palette colour, by 4 bits per channel */
static uint16_t g_half[256];               /* i / 255 as a 16-bit float */

static void color_tables(void) {
    for (int i = 0; i < 4096; i++) {
        int r = (i & 15) * 17, g = ((i >> 4) & 15) * 17, b = (i >> 8) * 17, best = 0, least = 1 << 30;
        for (int k = 0; k < 16; k++) {
            int dr = r - PALETTE4[k][0], dg = g - PALETTE4[k][1], db = b - PALETTE4[k][2];
            int d = dr * dr + dg * dg + db * db;
            if (d < least) { least = d; best = k; }
        }
        g_near4[i] = PALETTE4[best][0] | (uint32_t)PALETTE4[best][1] << 8
                     | (uint32_t)PALETTE4[best][2] << 16;
    }
    for (int i = 1; i < 256; i++) {
        union { float f; uint32_t u; } v;
        v.f = (float)i / 255.0f;
        g_half[i] = (uint16_t)((v.u - (112u << 23) + 0x1000u) >> 13);   /* rebias and round */
    }
}

/* bits: 4, 8, 16, or anything else to leave the colour alone. gray wins. Alpha is kept. */
static inline uint32_t tone(uint32_t p, int bits, int gray) {
    uint32_t a = p >> 24, r = p & 255, g = (p >> 8) & 255, b = (p >> 16) & 255;
    if (gray) {
        r = g = b = (r * 54 + g * 183 + b * 19) >> 8;
    } else if (bits == 4) {
        uint32_t c = g_near4[(r >> 4) | (g & 0xf0) | ((b & 0xf0) << 4)];
        r = c & 255; g = (c >> 8) & 255; b = c >> 16;
    } else if (bits == 8) {                /* 3 bits red, 3 green, 2 blue */
        r = ((r * 7 + 127) / 255) * 255 / 7;
        g = ((g * 7 + 127) / 255) * 255 / 7;
        b = ((b * 3 + 127) / 255) * 85;
    } else if (bits == 16) {
        r = (r & 0xf8) | (r >> 5);
        g = (g & 0xfc) | (g >> 6);
        b = (b & 0xf8) | (b >> 5);
    } else {
        return p;
    }
    if (r > a) r = a;                      /* see-through pixels stay premultiplied */
    if (g > a) g = a;
    if (b > a) b = a;
    return r | g << 8 | b << 16 | a << 24;
}

static inline uint16_t to565(uint32_t p) {
    return (uint16_t)(((p & 0xf8) << 8) | ((p & 0xfc00) >> 5) | ((p >> 19) & 0x1f));
}
