import pytest

from caption_translation import turkish_captions


def source_transcript():
    return {
        "language": "en",
        "segments": [{
            "start": 1.0, "end": 4.0, "text": "Good morning.",
            "words": [
                {"word": " Good", "start": 1.0, "end": 1.5},
                {"word": " morning.", "start": 3.0, "end": 4.0},
            ],
        }],
    }


def test_turkish_captions_preserve_source_pauses_and_word_boundaries():
    source = source_transcript()

    def translate(prompt, schema):
        assert "Good morning." in prompt
        return {"translations": [{"id": 0, "text": "İyi sabahlar."}]}

    result = turkish_captions(source, translate)
    assert result["language"] == "tr"
    assert result["segments"][0]["words"] == [
        {"word": " İyi", "start": 1.0, "end": 1.5},
        {"word": " sabahlar.", "start": 3.0, "end": 4.0},
    ]
    assert source["segments"][0]["text"] == "Good morning."


def test_original_turkish_keeps_acoustic_timestamps():
    source = {**source_transcript(), "language": "tr"}
    assert turkish_captions(source, lambda *_: pytest.fail("Unnecessary translation")) is source


@pytest.mark.parametrize("translations", [
    [],
    [{"id": 1, "text": "İyi sabahlar."}],
    [{"id": 0, "text": ""}],
    [{"id": 0, "text": "İyi."}, {"id": 0, "text": "Sabahlar."}],
])
def test_incomplete_translation_fails_loudly(translations):
    with pytest.raises(ValueError, match="missing, duplicate or empty"):
        turkish_captions(source_transcript(), lambda *_: {"translations": translations})
