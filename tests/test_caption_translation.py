import json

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


def test_burned_turkish_captions_keep_dotted_and_dotless_i(tmp_path):
    from subtitles import generate_ass

    transcript = {
        "language": "tr",
        "segments": [{
            "start": 0.0, "end": 1.0, "text": "iyi ışık",
            "words": [{"word": " iyi", "start": 0.0, "end": 0.5},
                      {"word": " ışık", "start": 0.5, "end": 1.0}],
        }],
    }
    ass = tmp_path / "turkish.ass"
    assert generate_ass(transcript, 0.0, 1.0, ass, uppercase=True)
    output = ass.read_text(encoding="utf-8-sig")
    assert "İYİ" in output
    assert "IŞIK" in output


def test_translation_restarts_ids_for_each_batch_and_splits_incomplete_batches():
    segment = source_transcript()["segments"][0]
    source = {"language": "en", "segments": [segment] * 13}
    calls = []

    def translate(prompt, schema):
        rows = json.loads(prompt.partition("\n")[2])
        assert [row["id"] for row in rows] == list(range(len(rows)))
        calls.append(len(rows))
        return {"translations": [
            {"id": index, "text": "İyi sabahlar."}
            for index in range(len(rows)) if len(rows) < 12
        ]}

    result = turkish_captions(source, translate)
    assert calls == [12, 6, 6, 1]
    assert len(result["segments"]) == 13


def test_translated_word_crossing_cut_ends_at_clip_boundary(tmp_path):
    from subtitles import generate_ass

    source = {
        "language": "tr",
        "segments": [{"start": 1.0, "end": 2.0, "text": "merhaba",
                      "words": [{"word": " merhaba", "start": 1.0, "end": 2.0}]}],
    }
    ass = tmp_path / "cut.ass"
    assert generate_ass(source, 1.0, 1.5, ass)
    dialogue = next(line for line in ass.read_text(encoding="utf-8-sig").splitlines()
                    if line.startswith("Dialogue:"))
    assert dialogue.split(",")[1:3] == ["0:00:00.00", "0:00:00.50"]
