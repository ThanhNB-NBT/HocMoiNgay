/* Giọng Heart của mesm-tts: engine pdn (wasm, dịch sang C bằng wasm2c) + model đã trải phẳng bằng mesm_pack.py. */
#include <stddef.h>
#include <stdint.h>

typedef struct Mesm Mesm;

Mesm* mesm_open(const void* pack, size_t size);
void mesm_close(Mesm* m);
/* Bắt đầu một câu; trả tổng số mẫu 24 kHz, 0 = lỗi. */
uint32_t mesm_begin(Mesm* m, const int32_t* ids, uint32_t n, uint32_t seed);
/* Sinh thêm `frames` khung (mỗi khung 300 mẫu); trả số mẫu mới và chỗ của chúng, 0 = hết câu, -1 = lỗi. */
int32_t mesm_step(Mesm* m, uint32_t frames, const float** pcm);
