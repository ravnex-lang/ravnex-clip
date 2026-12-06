# Third-Party Native Runtime Notice — whisper.cpp

- **Project:** `whisper.cpp` (ggml-org / Georgi Gerganov and contributors)
- **Repository:** https://github.com/ggml-org/whisper.cpp
- **Pinned Release Tag:** `v1.9.6`
- **License:** MIT License (full upstream license preserved verbatim in `whisper_vendor/LICENSE`)
- **Vendored Scope:** Minimal CPU-only inference core (`include/`, `src/whisper.cpp`, `src/whisper-arch.h`, `src/whisper-logging.h`, `src/aneforge/`, `ggml/CMakeLists.txt`, `ggml/cmake/`, `ggml/include/`, `ggml/src/` root files, `ggml/src/ggml-cpu/`). All desktop GPU/server backends (CUDA, Vulkan, Metal, SYCL, HIP, OpenCL, RPC) and example/test binaries were excluded to keep repository size minimal and Android NDK builds deterministic.
- **Model Weights:** NEVER bundled in APK. Downloaded on-demand by the user in Model Center from official Hugging Face `ggerganov/whisper.cpp` with mandatory SHA-256 verification.
