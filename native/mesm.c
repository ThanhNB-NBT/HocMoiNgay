/* Làm đúng việc của web/v2/engine/pdn.mjs trong repo mesm-tts. Mọi con trỏ của engine là địa chỉ 32 bit trong bộ nhớ wasm. */
#include "mesm.h"

#include <stdlib.h>
#include <string.h>

#include "pdn_wasm.h"
#include "wasm-rt-exceptions.h"
#include "wasm-rt-impl.h"

struct Mesm {
    w2c_pdn w;
    uint32_t ids, max_ids, total, done;
};

static uint32_t put(Mesm* m, const void* src, uint32_t n)
{
    uint32_t p = w2c_pdn_pdn_alloc(&m->w, n);
    memcpy(m->w.w2c_memory.data + p, src, n);
    return p;
}

Mesm* mesm_open(const void* pack, size_t size)
{
    /* "HMT1", số tensor, số icfg, số fcfg, max_pos; rồi bảng tensor 64 byte/mục, icfg, fcfg, trọng số */
    uint32_t h[5];
    if (size < sizeof h || memcmp(pack, "HMT1", 4)) return NULL;
    memcpy(h, pack, sizeof h);
    size_t head = sizeof h + 64 * (size_t)h[1] + 4 * ((size_t)h[2] + h[3]);
    if (size <= head) return NULL;
    Mesm* m = calloc(1, sizeof *m);
    if (!m) return NULL;
    wasm_rt_init();
    if (wasm_rt_impl_try() != WASM_RT_TRAP_NONE) {
        mesm_close(m);
        return NULL;
    }
    wasm2c_pdn_instantiate(&m->w);
    const uint8_t* p = (const uint8_t*)pack + sizeof h;
    uint32_t blob = put(m, (const uint8_t*)pack + head, (uint32_t)(size - head));
    uint32_t desc = put(m, p, 64 * h[1]);
    uint32_t icfg = put(m, p += 64 * h[1], 4 * h[2]);
    uint32_t fcfg = put(m, p + 4 * h[2], 4 * h[3]);
    m->max_ids = h[4];
    m->ids = w2c_pdn_pdn_alloc(&m->w, 4 * m->max_ids);
    if (w2c_pdn_pdn_init(&m->w, blob, desc, h[1], icfg, fcfg)) {
        mesm_close(m);
        return NULL;
    }
    return m;
}

void mesm_close(Mesm* m)
{
    if (!m) return;
    wasm2c_pdn_free(&m->w);
    free(m);
}

uint32_t mesm_begin(Mesm* m, const int32_t* ids, uint32_t n, uint32_t seed)
{
    m->total = m->done = 0;
    if (!n || n > m->max_ids || wasm_rt_impl_try() != WASM_RT_TRAP_NONE) return 0;
    memcpy(m->w.w2c_memory.data + m->ids, ids, 4 * n);
    w2c_pdn_pdn_noise_mode(&m->w, 0, seed);
    w2c_pdn_pdn_text(&m->w, m->ids, n, 1.0f);
    return m->total = w2c_pdn_pdn_dec_begin(&m->w);
}

int32_t mesm_step(Mesm* m, uint32_t frames, const float** pcm)
{
    uint32_t from = m->done;
    if (wasm_rt_impl_try() != WASM_RT_TRAP_NONE) return -1;
    /* Engine có thể giữ lại một khúc chưa đủ dữ liệu, nên gọi tới khi có mẫu mới */
    while (m->done == from && m->done < m->total) m->done = w2c_pdn_pdn_dec_step(&m->w, frames);
    if (m->done > m->total) return -1;
    *pcm = (const float*)(m->w.w2c_memory.data + w2c_pdn_pdn_wave(&m->w)) + from;
    return (int32_t)(m->done - from);
}
