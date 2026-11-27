import { ALL_FORMATS, AudioBufferSink, BlobSource, Input } from 'mediabunny';

// Browser-side ASR. Neither the source video nor its audio is uploaded.
let modelPromise;
const MODEL_URL = 'https://cdn.jsdelivr.net/npm/@huggingface/transformers@4.3.2';

async function getTranscriber(onProgress) {
  if (!modelPromise) {
    modelPromise = (async () => {
      const { pipeline } = await import(/* @vite-ignore */ MODEL_URL);
      return pipeline('automatic-speech-recognition', 'onnx-community/whisper-tiny', {
        device: 'wasm',
        dtype: 'q8',
        progress_callback: (e) => onProgress?.('AI dil modeli indiriliyor', e?.progress),
      });
    })().catch((error) => {
      modelPromise = null;
      throw error;
    });
  }
  return modelPromise;
}

async function audioPart(sink, start, end) {
  const sampleRate = 16000;
  const data = new Float32Array(Math.ceil((end - start) * sampleRate));
  let written = 0;
  for await (const { buffer, timestamp } of sink.buffers(start, end)) {
    const channels = Array.from({ length: Math.min(buffer.numberOfChannels, 2) },
      (_, n) => buffer.getChannelData(n));
    if (!channels.length) continue;
    const first = Math.max(0, Math.ceil((timestamp - start) * sampleRate));
    const last = Math.min(data.length, Math.ceil((timestamp + buffer.duration - start) * sampleRate));
    for (let dst = first; dst < last; dst++) {
      const src = (start + dst / sampleRate - timestamp) * buffer.sampleRate;
      const a = Math.max(0, Math.min(channels[0].length - 1, Math.floor(src)));
      const b = Math.min(channels[0].length - 1, a + 1);
      const fraction = Math.max(0, Math.min(1, src - a));
      let value = 0;
      for (const channel of channels) {
        value += channel[a] * (1 - fraction) + channel[b] * fraction;
      }
      data[dst] = value / channels.length;
    }
    written = Math.max(written, last);
  }
  if (written < sampleRate / 2) throw new Error('Seçilen aralıkta okunabilir konuşma sesi bulunamadı.');
  return data;
}

export async function transcribeVideoLocally(file, duration, onProgress) {
  const input = new Input({ source: new BlobSource(file), formats: ALL_FORMATS });
  const track = await input.getPrimaryAudioTrack();
  if (!track || !(await track.canDecode())) {
    throw new Error('Bu videonun ses kanalı telefonda çözülemiyor.');
  }
  const endAt = Math.min(duration, 180);
  const sink = new AudioBufferSink(track);
  onProgress?.('Türkçe ses modeli hazırlanıyor');
  const recognize = await getTranscriber(onProgress);
  const chunks = [];
  const paragraphs = [];
  const slice = 25; // Whisper accepts <=30s each pass.
  for (let start = 0; start < endAt; start += slice) {
    const end = Math.min(start + slice, endAt);
    onProgress?.('Konuşma çözümleniyor: ' + Math.round((start / endAt) * 100) + '%');
    const sound = await audioPart(sink, start, end);
    const out = await recognize(sound, {
      task: 'transcribe',
      language: 'turkish',
      return_timestamps: true,
    });
    if (out?.text) paragraphs.push(out.text.trim());
    if (Array.isArray(out?.chunks)) {
      for (const item of out.chunks) {
        if (!item.text?.trim()) continue;
        const [a, b] = item.timestamp || [0, end - start];
        const from = Math.max(start, start + (Number(a) || 0));
        const to = Math.min(end, start + (Number(b) || (end - start)));
        chunks.push({ start: from, end: Math.max(to, from + 0.2), text: item.text.trim() });
      }
    } else if (out?.text?.trim()) {
      chunks.push({ start, end, text: out.text.trim() });
    }
  }
  onProgress?.('Türkçe altyazı hazır');
  return { chunks, text: paragraphs.join(' '), analyzedSeconds: endAt };
}

export function suggestClips(chunks, totalDuration, maxItems = 5, length = 30) {
  if (!chunks?.length) return [];
  const endOfSpeech = Math.min(totalDuration, Math.max(...chunks.map(x => x.end)));
  const duration = Math.min(length, endOfSpeech);
  if (duration <= 1) return [];
  const results = [];
  for (let start = 0; start + duration <= endOfSpeech + 0.1; start += Math.max(5, duration / 3)) {
    const end = Math.min(start + duration, endOfSpeech);
    const pieces = chunks.filter(c => c.end > start && c.start < end);
    const text = pieces.map(c => c.text).join(' ');
    const words = text.split(/\s+/).filter(Boolean);
    if (words.length < 6) continue;
    const hooks = (text.match(/\?|!|ama|neden|nasıl|aslında|çünkü|gerçekten|hiç|ilk kez|sonra|birden|şimdi/gi) || []).length;
    const density = words.length / Math.max(1, end - start);
    const score = density * 3 + hooks * 2 + Math.min(words.length, 80) / 10;
    results.push({ start: Math.round(start * 10) / 10, end: Math.round(end * 10) / 10, score: Math.round(score * 10) / 10, text: text.slice(0, 110) });
  }
  results.sort((a, b) => b.score - a.score);
  const picked = [];
  for (const candidate of results) {
    if (picked.every(p => candidate.start >= p.end - 2 || candidate.end <= p.start + 2)) picked.push(candidate);
    if (picked.length >= maxItems) break;
  }
  return picked.sort((a, b) => a.start - b.start);
}
