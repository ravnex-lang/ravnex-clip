#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
cache="$PWD/.offline"
assets="$cache/assets"
metadata_dir="$cache/publisher-metadata"
mkdir -p "$assets" "$metadata_dir"

whisper_revision=a8d002cfd879315632a579e73f0148d06959de36
if [[ ! -d "$cache/whisper.cpp/.git" ]]; then
    git clone --depth 1 --branch v1.7.6 https://github.com/ggml-org/whisper.cpp.git "$cache/whisper.cpp"
fi
test "$(git -C "$cache/whisper.cpp" rev-parse HEAD)" = "$whisper_revision"

work="$(mktemp -d "$cache/stage.XXXXXX")"
trap 'rm -rf -- "$work"' EXIT
versions="$work/model-versions.txt"
checksums="$work/model-checksums.txt"
touch "$versions"

download() {
    curl --fail --silent --show-error --location --retry 2 \
         --connect-timeout 20 --max-time 600 --proto '=https' --proto-redir '=https' "$@"
}

matches() {
    local file="$1" id="$2"
    case "${#id}" in
        40) [[ "$(git hash-object "$file")" == "$id" ]] ;;
        64) printf '%s  %s\n' "$id" "$file" | sha256sum --check --status ;;
        *) return 1 ;;
    esac
}

download_model() {
    local repo="$1" revision="$2" path="$3" dest="$4" id="$5"
    local origin="https://huggingface.co/$repo/resolve/$revision/$path"
    local mirror="${RAVNEX_HF_MIRROR:-https://hf-mirror.com}"
    local fresh="${origin}?download=true&ravnex_refresh=$(date +%s)"
    if download "$origin" -o "$dest" && matches "$dest" "$id"; then return 0; fi

    # A cached redirect to a signed object can expire before the download starts.
    if download -H 'Cache-Control: no-cache' "$fresh" -o "$dest" && matches "$dest" "$id"; then return 0; fi

    if [[ "$mirror" =~ ^https://[a-zA-Z0-9.-]+$ && "$mirror" != https://huggingface.co ]]; then
        echo "Trying the model mirror with the publisher digest: $repo/$path" >&2
        if download "$mirror/$repo/resolve/$revision/$path" -o "$dest" && matches "$dest" "$id"; then return 0; fi
    fi
    echo "Model unavailable or publisher digest mismatch: $repo/$path" >&2
    return 1
}

read_model_id() {
    jq -er --arg path "$2" '
        .siblings[] | select(.rfilename == $path) |
        (.lfs.sha256 // .blobId) | select(test("^([a-f0-9]{40}|[a-f0-9]{64})$"))
    ' "$1"
}

hub_files() {
    local repo="$1" metadata revision path name id
    shift
    metadata="$metadata_dir/${repo//\//_}.json"
    if [[ ! -s "$metadata" ]]; then
        if ! download "https://huggingface.co/api/models/$repo?blobs=true" -o "$work/hub.json"; then
            echo "Official model metadata is inaccessible: huggingface.co/api/models/$repo" >&2
            return 1
        fi
        revision="$(jq -er '.sha | select(test("^[a-f0-9]{40}$"))' "$work/hub.json")"
        local args=("$@") index
        for ((index = 0; index < ${#args[@]}; index += 2)); do
            read_model_id "$work/hub.json" "${args[index]}" > /dev/null
        done
        mv "$work/hub.json" "$metadata"
    fi
    revision="$(jq -er '.sha | select(test("^[a-f0-9]{40}$"))' "$metadata")"
    while (( $# )); do
        path="$1" name="$2"
        shift 2
        id="$(read_model_id "$metadata" "$path")"
        if [[ ! -s "$assets/$name" ]] || ! matches "$assets/$name" "$id"; then
            download_model "$repo" "$revision" "$path" "$work/$name" "$id"
            mv "$work/$name" "$assets/$name"
        fi
        printf '%s %s %s\n' "$revision" "$id" "$name" >> "$versions"
    done
}

hub_files ggerganov/whisper.cpp ggml-small-q5_1.bin whisper-small-q5_1.bin
e5_repo=Xenova/multilingual-e5-small
hub_files "$e5_repo" onnx/model_quantized.onnx e5-small-int8.onnx tokenizer.json e5-tokenizer.json README.md e5-model-card.md

face_url=https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task
face="$assets/face-landmarker.task"
face_digest="$metadata_dir/face-landmarker-1.md5"
if [[ ! -s "$face_digest" ]]; then
    if ! download --head "$face_url" -o "$work/face-headers"; then
        echo "Official Face Landmarker metadata is inaccessible: storage.googleapis.com" >&2
        exit 1
    fi
    face_md5="$(sed -nE 's/^x-goog-hash:.*md5=([a-zA-Z0-9+/=]+).*/\1/ip' "$work/face-headers" | tail -1)"
    [[ "$face_md5" =~ ^[a-zA-Z0-9+/]{22}==$ ]]
    printf '%s\n' "$face_md5" > "$work/face-md5"
    mv "$work/face-md5" "$face_digest"
fi
face_md5="$(cat "$face_digest")"
[[ "$face_md5" =~ ^[a-zA-Z0-9+/]{22}==$ ]]
face_valid() { [[ "$(openssl dgst -md5 -binary "$1" | openssl base64 -A)" == "$face_md5" ]]; }
if [[ ! -s "$face" ]] || ! face_valid "$face"; then
    download "$face_url" -o "$work/face-landmarker.task"
    face_valid "$work/face-landmarker.task"
    mv "$work/face-landmarker.task" "$face"
fi
sha256sum "$face" | awk '{print "mediapipe-face-landmarker-1 " $1 " face-landmarker.task"}' >> "$versions"

cp "$cache/whisper.cpp/LICENSE" "$assets/whisper-LICENSE"
if [[ ! -s "$assets/mediapipe-LICENSE" ]]; then
    download https://raw.githubusercontent.com/google-ai-edge/mediapipe/v0.10.21/LICENSE -o "$work/mediapipe-LICENSE"
    mv "$work/mediapipe-LICENSE" "$assets/mediapipe-LICENSE"
fi
(cd "$assets" && sha256sum whisper-small-q5_1.bin e5-small-int8.onnx e5-tokenizer.json face-landmarker.task) > "$checksums"
mv "$versions" "$assets/model-versions.txt"
mv "$checksums" "$assets/model-checksums.txt"
