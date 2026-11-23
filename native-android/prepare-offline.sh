#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
cache="$PWD/.offline"
mkdir -p "$cache/assets"
whisper_revision=a8d002cfd879315632a579e73f0148d06959de36
if [[ ! -d "$cache/whisper.cpp/.git" ]]; then
    git clone --depth 1 --branch v1.7.6 https://github.com/ggml-org/whisper.cpp.git "$cache/whisper.cpp"
fi
test "$(git -C "$cache/whisper.cpp" rev-parse HEAD)" = "$whisper_revision"

download() {
    local url="$1" file="$2"
    curl --fail --silent --show-error --location --retry 3 --proto '=https' --proto-redir '=https' "$url" -o "$file"
}

# The Hub API provides the LFS SHA-256 and Git blob ID for a single resolved revision.
hub_files() {
    local repo="$1"
    shift
    local metadata revision path name id algorithm
    metadata="$(mktemp "$cache/hub.XXXXXX")"
    download "https://huggingface.co/api/models/$repo?blobs=true" "$metadata"
    revision="$(jq -er '.sha | select(test("^[a-f0-9]{40}$"))' "$metadata")"
    while (( $# )); do
        path="$1" name="$2"
        shift 2
        id="$(jq -er --arg path "$path" '.siblings[] | select(.rfilename == $path) | (.lfs.sha256 // .blobId)' "$metadata")"
        algorithm=sha256sum
        if [[ ${#id} == 40 ]]; then algorithm=git; fi
        valid() {
            if [[ "$algorithm" == git ]]; then
                [[ "$(git hash-object "$1")" == "$id" ]]
            else
                printf '%s  %s\n' "$id" "$1" | sha256sum --check --status
            fi
        }
        if [[ ! -f "$cache/assets/$name" ]] || ! valid "$cache/assets/$name"; then
            download "https://huggingface.co/$repo/resolve/$revision/$path" "$cache/assets/$name.part"
            valid "$cache/assets/$name.part"
            mv "$cache/assets/$name.part" "$cache/assets/$name"
        fi
        printf '%s %s %s\n' "$revision" "$id" "$name" >> "$cache/assets/model-versions.txt"
    done
    rm -f "$metadata"
}
: > "$cache/assets/model-versions.txt"
hub_files ggerganov/whisper.cpp ggml-small-q5_1.bin whisper-small-q5_1.bin
hub_files Xenova/multilingual-e5-small onnx/model_quantized.onnx e5-small-int8.onnx tokenizer.json e5-tokenizer.json

face_url=https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task
face="$cache/assets/face-landmarker.task"
curl --fail --silent --show-error --head "$face_url" > "$cache/face-headers"
face_md5="$(sed -nE 's/^x-goog-hash:.*md5=([a-zA-Z0-9+/=]+).*/\1/ip' "$cache/face-headers" | tail -1)"
test -n "$face_md5"
face_valid() { [[ "$(openssl dgst -md5 -binary "$1" | openssl base64 -A)" == "$face_md5" ]]; }
if [[ ! -f "$face" ]] || ! face_valid "$face"; then
    download "$face_url" "$face.part"
    face_valid "$face.part"
    mv "$face.part" "$face"
fi
sha256sum "$face" | awk '{print "mediapipe-face-landmarker-1 " $1 " face-landmarker.task"}' >> "$cache/assets/model-versions.txt"
cp "$cache/whisper.cpp/LICENSE" "$cache/assets/whisper-LICENSE"
download https://raw.githubusercontent.com/google-ai-edge/mediapipe/v0.10.21/LICENSE "$cache/assets/mediapipe-LICENSE"
download https://huggingface.co/Xenova/multilingual-e5-small/raw/main/README.md "$cache/assets/e5-model-card.md"
