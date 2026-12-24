#!/usr/bin/env bash
# Dựng lại giọng đọc đóng sẵn: app/src/main/jniLibs/*/libhoc_tts.so và app/src/main/assets/tts/.
# Kết quả đã commit nên build app KHÔNG cần chạy script này; chỉ chạy khi đổi hoc_tts.c hoặc nâng phiên bản.
# Cần: bash, git, curl, python, Rust có 3 target Android bên dưới, NDK r28.
#   ANDROID_NDK_HOME=.../ndk/28.2.13676358 native/build.sh [thư mục làm việc]
set -euo pipefail
ENGINE=032850bbe7e5db4e70c08432085a9dd55bbba557 # github.com/li-ming1/chotu_tts (MIT; model Chotu-TTS v0.3 Apache-2.0)
MESM=40a3b2aa25ac9f1eea64b7ecb1da39891590820e    # huggingface.co/mesmertech/mesm-tts (Apache-2.0): giọng Heart, engine pdn
WABT=1.0.42                                      # github.com/WebAssembly/wabt (Apache-2.0): wasm2c dịch engine pdn sang C
SIMDE=0.8.4                                      # github.com/simd-everywhere/simde (MIT): lệnh SIMD của wasm trên ARM/x86
G2P=v1.2.2                                       # github.com/cB-Sigma/uccharan (Apache-2.0)

here=$(cd "$(dirname "$0")" && pwd)
main=$here/../app/src/main
work=${1:-$here/../build/native}
mkdir -p "$work" && cd "$work"
[ -d engine ] || git clone -q https://github.com/li-ming1/chotu_tts engine
git -C engine checkout -q "$ENGINE"
[ -d uccharan ] || git clone -q --depth 1 -c advice.detachedHead=false -b "$G2P" https://github.com/cB-Sigma/uccharan

case "$(uname -s)" in
MINGW* | MSYS*) host=windows-x86_64 cmd=.cmd wabt=windows-x64 ;;
Darwin) host=darwin-x86_64 cmd= wabt=macos-arm64 ;;
*) host=linux-x86_64 cmd= wabt=linux-x64 ;;
esac
bin=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$host/bin

mkdir -p mesm && (
    cd mesm
    for f in engine/pdn.wasm models/v2g.pdn; do
        curl -sSfL -o "${f##*/}" "https://huggingface.co/mesmertech/mesm-tts/resolve/$MESM/web/v2/$f"
    done
    curl -sSfL -o NOTICE "https://huggingface.co/mesmertech/mesm-tts/resolve/$MESM/NOTICE"
    curl -sSfL -o "wabt-$wabt.tgz" "https://github.com/WebAssembly/wabt/releases/download/$WABT/wabt-$WABT-$wabt.tar.gz"
    curl -sSfL -o simde.txz "https://github.com/simd-everywhere/simde/releases/download/v$SIMDE/simde-amalgamated-$SIMDE.tar.xz"
    sha256sum -c --quiet --ignore-missing <<'SUMS'
03bb25d967a3210eea7338dfca6e0d8b3be35b11eaf0e515b41b905cac1be040  pdn.wasm
e265507ca8387a9d5874748fa4b99304d0522a2964aba431150e7a5acaeb24b4  v2g.pdn
62f1eb2b51aa57cf0f0b8ba333bf2c72a049930aa9c5de01dcad271c4fe48c88  wabt-windows-x64.tgz
84895407a6bbb80e918f33b16b2fb2206021c150b6bc9ff6f761263a745ab131  wabt-linux-x64.tgz
3f654779b436c628db3ca4323c51538815f5fbc887a6d5f3bb1c18d36281e240  wabt-macos-arm64.tgz
f1872cac958309907a5577647e0c13ee83d205be484f6d1324e9e4a8073e2b72  simde.txz
SUMS
    rm -rf wabt simde && tar xzf "wabt-$wabt.tgz" && mv "wabt-$WABT" wabt
    tar xJf simde.txz && mv "simde-amalgamated-$SIMDE" simde
    wabt/bin/wasm2c pdn.wasm --module-name pdn -o pdn_wasm.c
    # Xin sẵn 128 MB địa chỉ (RAM chỉ tốn phần chạm tới, câu dài nhất cần 118 MB): nới dần từng trang phải chép lại hết, chậm cả giây
    sed -i.bak 's/wasm_rt_allocate_memory(&instance->w2c_memory, 64,/wasm_rt_allocate_memory(\&instance->w2c_memory, 2048,/' pdn_wasm.c
    grep -q 'w2c_memory, 2048,' pdn_wasm.c
)
# Kiểm biên tường minh thay cho bẫy SIGSEGV: tín hiệu đó ART đang dùng
rt=mesm/wabt/share/wabt/wasm2c
pdn="-DNDEBUG -DWASM_RT_USE_MMAP=0 -DWASM_RT_MEMCHECK_BOUNDS_CHECK=1 -I$here -Imesm -Imesm/wabt/include -I$rt
    $here/mesm.c mesm/pdn_wasm.c $rt/wasm-rt-impl.c $rt/wasm-rt-exceptions-impl.c $rt/wasm-rt-mem-impl.c"

build() { # <abi> <target Rust> <target clang>
    local cc=$bin/${3}26-clang$cmd up
    up=$(echo "$2" | tr a-z- A-Z_)
    export "CARGO_TARGET_${up}_LINKER=$cc"
    (cd uccharan && cargo rustc -q --release --locked -p uccharan-capi --lib --no-default-features \
        --crate-type staticlib --target "$2")
    mkdir -p "$main/jniLibs/$1"
    "$cc" -shared -O3 -std=c11 -fPIC -fvisibility=hidden -ffp-contract=off -s \
        -Iengine/include -Iuccharan/crates/uccharan-capi/include \
        "$here/hoc_tts.c" engine/src/engine.c engine/src/model_plan.c $pdn \
        "uccharan/target/$2/release/libuccharan.a" -lm -ldl -Wl,--gc-sections -Wl,--exclude-libs,ALL \
        -Wl,-z,max-page-size=16384 -o "$main/jniLibs/$1/libhoc_tts.so"
}
build arm64-v8a aarch64-linux-android aarch64-linux-android
build armeabi-v7a armv7-linux-androideabi armv7a-linux-androideabi
build x86_64 x86_64-linux-android x86_64-linux-android

out=$main/assets/tts
mkdir -p "$out"
cp engine/model.weights engine/vocab.json engine/[ab][fm]_*.bin "$out"
python "$here/mesm_pack.py" mesm/v2g.pdn "$out/mesm_heart.bin"
for p in en-us en-gb kokoro-en-us kokoro-en-gb; do
    curl -sSfL -o "$out/$p.ucd" "https://github.com/cB-Sigma/uccharan/releases/download/$G2P/$p.ucd"
done
(cd "$out" && sha256sum -c --quiet <<'SUMS'
c267d028790da5440ae90df87da7b131800f7932124afe356193e387aaab13ad  en-gb.ucd
337e2c2c25c3d1a376f857634c20e2a220bcc91e65876ec58623f2feaf997aac  en-us.ucd
dcd66185dfe6f43c0d244287ffbd895a0f17465e533d1d0394a7d9ed9d7ccea0  kokoro-en-gb.ucd
05a70e6f2314c04fcfc7b0a50387025a4919436551cb69a6074417df0641aa76  kokoro-en-us.ucd
1a87a977d58b01aebf01f836da116d22411b481cad5a807467cdc5c5708d4eb2  model.weights
1f1edd211bbffe27fa457455b252fe7e6f182e4286cc6eb35efb64b287b7ac5d  mesm_heart.bin
5a648d3e7d4e2a961671c5e01b1a183341fd73859d160ad5b4d6efb9e4624835  vocab.json
SUMS
)
cp engine/LICENSE "$out/LICENSE-chotu_tts.txt"
cp engine/NOTICE "$out/NOTICE-chotu_tts.txt"
cp engine/licenses/Apache-2.0.txt "$out/LICENSE-Apache-2.0.txt"
cp uccharan/NOTICE "$out/NOTICE-uccharan.txt"
cp mesm/NOTICE "$out/NOTICE-mesm-tts.txt"
{ echo "pdn engine translated to C with wasm2c (WABT $WABT, Apache-2.0) and SIMDe $SIMDE:"; sed -n 4,29p mesm/simde/wasm/simd128.h; } >"$out/LICENSE-wasm-runtime.txt"
ls -l "$main"/jniLibs/*/libhoc_tts.so
