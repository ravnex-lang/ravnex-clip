import React, { useEffect, useMemo, useRef, useState } from 'react';
import { ALL_FORMATS, BlobSource, BufferTarget, Conversion, Input, Mp4OutputFormat, Output, Quality } from 'mediabunny';
import { Download, Scissors, Upload, AlertTriangle, CheckCircle2, Loader2, Sparkles } from 'lucide-react';
import { transcribeVideoLocally, suggestClips } from '../lib/ravnexLocalAI';

const presets = {
  '1080p': [1080, 1920],
  '2K': [1440, 2560],
  '4K': [2160, 3840],
};
const frameRates = [24, 30, 45, 60, 90, 120];

export default function RavnexLocalClip() {
  const [file, setFile] = useState(null);
  const [preview, setPreview] = useState('');
  const [duration, setDuration] = useState(0);
  const [sourceSize, setSourceSize] = useState('');
  const [start, setStart] = useState(0);
  const [end, setEnd] = useState(30);
  const [resolution, setResolution] = useState('1080p');
  const [fps, setFps] = useState(30);
  const [textOverlay, setTextOverlay] = useState('');
  const [subtitleChunks, setSubtitleChunks] = useState([]);
  const [clipSuggestions, setClipSuggestions] = useState([]);
  const [transcript, setTranscript] = useState('');
  const [aiStatus, setAiStatus] = useState('');
  const [autoCaption, setAutoCaption] = useState(true);
  const [analyzedSeconds, setAnalyzedSeconds] = useState(0);
  const [busy, setBusy] = useState(false);
  const [progress, setProgress] = useState(0);
  const [error, setError] = useState('');
  const [resultUrl, setResultUrl] = useState('');
  const [resultBytes, setResultBytes] = useState(0);
  const [batchResults, setBatchResults] = useState([]);
  const batchUrlsRef = useRef([]);
  const fileInput = useRef(null);
  const outputUrlRef = useRef('');
  const inputUrlRef = useRef('');
  const runningRef = useRef(false);
  const selectedLength = Math.max(0, Number(end) - Number(start));
  const displayTime = (time) => {
    const n = Math.max(0, Number(time) || 0);
    const min = Math.floor(n / 60).toString().padStart(2, '0');
    const secs = (n % 60).toFixed(1).padStart(4, '0');
    return min + ':' + secs;
  };

  useEffect(() => () => {
    if (inputUrlRef.current) URL.revokeObjectURL(inputUrlRef.current);
    if (outputUrlRef.current) URL.revokeObjectURL(outputUrlRef.current);
    batchUrlsRef.current.forEach(url => URL.revokeObjectURL(url));
  }, []);

  const resetResult = () => {
    if (outputUrlRef.current) URL.revokeObjectURL(outputUrlRef.current);
    outputUrlRef.current = '';
    setResultUrl('');
    setResultBytes(0);
    setError('');
  };

  const selectFile = async (picked) => {
    if (!picked) return;
    if (runningRef.current) return;
    resetResult();
    batchUrlsRef.current.forEach(url => URL.revokeObjectURL(url));
    batchUrlsRef.current = [];
    setBatchResults([]);
    setFile(null);
    setDuration(0);
    setSubtitleChunks([]);
    setClipSuggestions([]);
    setTranscript('');
    setAiStatus('');
    setAnalyzedSeconds(0);
    if (inputUrlRef.current) URL.revokeObjectURL(inputUrlRef.current);
    inputUrlRef.current = '';
    setPreview('');
    try {
      if (!picked.type.startsWith('video/') && !/\.(mp4|mkv|mov|webm|m4v)$/i.test(picked.name)) {
        throw new Error('MP4, MOV, MKV veya WebM video seç.');
      }
      const input = new Input({ source: new BlobSource(picked), formats: ALL_FORMATS });
      const track = await input.getPrimaryVideoTrack();
      if (!track) throw new Error('Dosyada okunabilir video kanalı bulunamadı.');
      const total = await input.computeDuration();
      if (!Number.isFinite(total) || total <= 0) throw new Error('Video süresi okunamadı.');
      const width = typeof track.getDisplayWidth === 'function' ? await track.getDisplayWidth() : track.displayWidth;
      const height = typeof track.getDisplayHeight === 'function' ? await track.getDisplayHeight() : track.displayHeight;
      if (!Number.isFinite(width) || !Number.isFinite(height)) throw new Error('Videonun görüntü boyutları okunamadı.');
      setSourceSize(width + ' × ' + height);
      setDuration(total);
      setStart(0);
      setEnd(Math.min(30, total));
      setFile(picked);
      const url = URL.createObjectURL(picked);
      inputUrlRef.current = url;
      setPreview(url);
    } catch (e) {
      setError(e?.message || 'Video açılamadı.');
    }
  };

  const canExport = useMemo(() => !!file && selectedLength >= 0.5
    && Number(start) >= 0 && Number(end) <= duration + 0.05
    && Number(end) > Number(start), [file, selectedLength, start, end, duration]);

  const analyze = async () => {
    if (!file || runningRef.current) return;
    runningRef.current = true;
    setBusy(true);
    setError('');
    setAiStatus('Türkçe konuşma çözümleme hazırlanıyor...');
    try {
      const data = await transcribeVideoLocally(file, duration, (message) => setAiStatus(message));
      setSubtitleChunks(data.chunks);
      setTranscript(data.text);
      setAnalyzedSeconds(data.analyzedSeconds);
      const suggestions = suggestClips(data.chunks, duration, 5, Math.min(60, duration));
      setClipSuggestions(suggestions);
      if (suggestions.length) {
        setStart(suggestions[0].start);
        setEnd(suggestions[0].end);
      }
      setAiStatus(data.chunks.length
        ? data.chunks.length + ' altyazı bölümü hazır · ' + suggestions.length + ' klip adayı'
        : 'Konuşma tespit edilemedi.');
    } catch (e) {
      setAiStatus('');
      setError('Türkçe altyazı: ' + (e?.message || String(e)));
    } finally {
      setBusy(false);
      runningRef.current = false;
    }
  };

  // Render each proposed interval independently; one editor, one MP4 pipeline.
  const renderClip = async (fromSec, toSec, onProgress = () => {}) => {
    let converter;
      if (!('VideoEncoder' in window) || !('VideoDecoder' in window)) {
        throw new Error('Tarayıcın video dışa aktarmayı desteklemiyor. Güncel Chrome dene.');
      }
      const [width, height] = presets[resolution];
      const input = new Input({ source: new BlobSource(file), formats: ALL_FORMATS });
      const track = await input.getPrimaryVideoTrack();
      if (!track) throw new Error('Video kanalı bulunamadı.');
      const output = new Output({
        format: new Mp4OutputFormat({ fastStart: 'in-memory' }),
        target: new BufferTarget(),
      });
      const caption = textOverlay.trim();
      const timedSubtitles = autoCaption && !caption ? subtitleChunks : [];
      const options = {
        width, height, fit: 'cover', frameRate: Number(fps),
        codec: 'avc', quality: new Quality('high'),
        keyFrameInterval: 2,
      };
      if (caption || timedSubtitles.length) {
        let canvas;
        let ctx;
        options.process = (sample) => {
          if (!canvas) {
            canvas = new OffscreenCanvas(width, height);
            ctx = canvas.getContext('2d', { alpha: false });
            if (!ctx) throw new Error('Video çizimi bu tarayıcıda desteklenmiyor.');
          }
          ctx.clearRect(0, 0, width, height);
          // Preserve a full-frame 9:16 crop when captions are composited.
          sample.drawWithFit(ctx, { fit: 'cover' });
          ctx.save();
          ctx.textAlign = 'center';
          ctx.textBaseline = 'middle';
          ctx.font = '900 ' + Math.max(36, Math.floor(width * 0.067)) + 'px system-ui, sans-serif';
          ctx.lineWidth = Math.max(5, width * 0.009);
          ctx.strokeStyle = 'rgba(0,0,0,0.92)';
          ctx.fillStyle = '#fff';
          const time = Number(fromSec) + Number(sample.timestamp || 0);
          const timed = timedSubtitles.find(item => time >= item.start && time < item.end);
          const lineText = caption || timed?.text || '';
          const words = lineText.split(/\s+/).filter(Boolean);
          const rows = [];
          let row = '';
          for (const word of words) {
            const next = row ? row + ' ' + word : word;
            if (ctx.measureText(next).width > width * .83 && row) {
              rows.push(row);
              row = word;
            } else row = next;
          }
          if (row) rows.push(row);
          const lines = rows.slice(0, 4);
          const lineHeight = Math.floor(width * .083);
          const base = height * .77 - ((lines.length - 1) * lineHeight) / 2;
          lines.forEach((line, i) => {
            const y = base + i * lineHeight;
            ctx.strokeText(line, width / 2, y);
            ctx.fillText(line, width / 2, y);
          });
          ctx.restore();
          return canvas;
        };
        options.processedWidth = width;
        options.processedHeight = height;
      }
      converter = await Conversion.init({
        input, output,
        trim: { start: Number(fromSec), end: Number(toSec) },
        video: options,
        audio: { codec: 'aac' },
      });
      if (!converter.isValid) {
        const reasons = (converter.discardedTracks || []).map((item) => item.reason).filter(Boolean);
        throw new Error('Bu videoyu dönüştürmek mümkün değil: ' + reasons.join(', '));
      }
      const discardedVideo = (converter.discardedTracks || []).some((item) =>
        item.track?.type === 'video' || item.track?.isVideo || /video/i.test(String(item.track?.constructor?.name || '')));
      if (discardedVideo) throw new Error('Çıkış videosu oluşturulamıyor: video kodlayıcı desteklenmiyor.');
      converter.onProgress = (fraction) => onProgress(Math.max(0, Math.min(100, Math.round(fraction * 100))));
      await converter.execute();
      const bytes = output.target.buffer;
      if (!bytes || bytes.byteLength < 1024) throw new Error('MP4 oluşturulamadı.');
      const url = URL.createObjectURL(new Blob([bytes], { type: 'video/mp4' }));
      return { url, bytes: bytes.byteLength };
  };

  const exportClip = async () => {
    if (runningRef.current || !canExport) return;
    resetResult();
    runningRef.current = true;
    setBusy(true);
    setProgress(0);
    try {
      const result = await renderClip(Number(start), Number(end), setProgress);
      outputUrlRef.current = result.url;
      setResultUrl(result.url);
      setResultBytes(result.bytes);
      setProgress(100);
    } catch (e) {
      setError((e?.message || String(e)).slice(0, 500));
    } finally {
      runningRef.current = false;
      setBusy(false);
    }
  };

  const exportSuggestedClips = async () => {
    if (runningRef.current || !clipSuggestions.length) return;
    resetResult();
    batchUrlsRef.current.forEach((url) => URL.revokeObjectURL(url));
    batchUrlsRef.current = [];
    setBatchResults([]);
    runningRef.current = true;
    setBusy(true);
    setProgress(0);
    setAiStatus('Önerilen klipler MP4 olarak oluşturuluyor...');
    try {
      for (let i = 0; i < clipSuggestions.length; i++) {
        const clip = clipSuggestions[i];
        setAiStatus('Klip ' + (i + 1) + '/' + clipSuggestions.length + ' hazırlanıyor');
        const result = await renderClip(clip.start, clip.end, (p) => {
          setProgress(Math.round(((i + p / 100) / clipSuggestions.length) * 100));
        });
        batchUrlsRef.current.push(result.url);
        setBatchResults(previous => [...previous, {
          ...result, index: i + 1, start: clip.start, end: clip.end,
        }]);
      }
      setProgress(100);
      setAiStatus(clipSuggestions.length + ' klip MP4 olarak hazır.');
    } catch (e) {
      setError('Toplu MP4: ' + (e?.message || String(e)).slice(0, 400));
    } finally {
      runningRef.current = false;
      setBusy(false);
    }
  };

  return (
    <div className="h-full overflow-y-auto px-4 py-6 sm:px-8 sm:py-10 bg-[#0b0d12] text-white">
      <div className="max-w-3xl mx-auto space-y-6 pb-12">
        <header className="space-y-2">
          <p className="text-xs tracking-[.24em] text-amber-400 uppercase">RAVNEX / LOCAL STUDIO</p>
          <h1 className="text-3xl font-bold tracking-tight">Video Kes &amp; MP4 Al</h1>
          <p className="text-sm text-zinc-400 leading-relaxed">
            Sunucu beklemeden kendi telefonunda video kes, 9:16 oranına dönüştür ve MP4 olarak indir.
            Dosyan sunucuya yüklenmez.
          </p>
        </header>

        <button onClick={() => fileInput.current?.click()} disabled={busy}
          className="w-full rounded-2xl border border-dashed border-amber-400/40 bg-zinc-900 p-6 flex flex-col items-center gap-3 hover:border-amber-400 transition-colors disabled:opacity-50">
          <Upload size={26} className="text-amber-400" />
          <span className="font-semibold">{file ? file.name : 'Video yükle / telefondan seç'}</span>
          <span className="text-zinc-400 text-xs">{file ? (file.size / 1048576).toFixed(1) + ' MB · ' + sourceSize : 'MP4 · MOV · MKV · WebM'}</span>
        </button>
        <input ref={fileInput} type="file" accept="video/*,.mkv,.webm" className="hidden"
          onChange={(e) => selectFile(e.target.files?.[0])} />

        {file && (
          <div className="rounded-2xl border border-amber-400/30 bg-zinc-900 p-4 sm:p-6 space-y-3">
            <div className="flex gap-2 items-center text-amber-400 font-bold">
              <Sparkles size={20}/> AI Türkçe Altyazı + Otomatik Klip
            </div>
            <p className="text-xs text-zinc-400">
              İlk 180 saniyedeki konuşmayı Whisper ile telefonda çözümle, zamanlı altyazı ve klip önerileri hazırla.
              İlk çalıştırmada dil modeli internetten indirilir; video internete yüklenmez.
              İşlem hızı telefonuna bağlıdır.
            </p>
            <button onClick={analyze} disabled={busy}
              className="bg-zinc-800 hover:bg-zinc-700 border border-zinc-600 text-white font-bold rounded-xl p-3 w-full disabled:opacity-50 flex justify-center items-center gap-2">
              {busy ? <Loader2 size={18} className="animate-spin"/> : <Sparkles size={18}/>}
              {busy ? 'AI çalışıyor...' : 'AI ile Türkçe altyazı + klip öner'}
            </button>
            {aiStatus && <p role="status" className="text-sm text-amber-200">{aiStatus}</p>}
            {!!subtitleChunks.length && (
              <>
                <label className="text-sm flex items-center gap-2">
                  <input type="checkbox" checked={autoCaption} onChange={e => setAutoCaption(e.target.checked)}/>
                  Zamanlı Türkçe altyazıları videoya işle
                </label>
                <p className="text-xs text-zinc-400">Çözümlenen ses: {displayTime(analyzedSeconds)}</p>
                <div className="max-h-28 overflow-y-auto text-sm text-zinc-300 rounded-lg bg-zinc-950 p-3">
                  {transcript}
                </div>
              </>
            )}
            {!!clipSuggestions.length && (
              <div className="space-y-2">
                <p className="text-sm text-zinc-300">Klip önerileri (konuşma yoğunluğu / ifadeler)</p>
                {clipSuggestions.map((item,i)=>(
                  <button key={i} onClick={()=>{setStart(item.start);setEnd(item.end);resetResult();}}
                    className="w-full rounded-lg bg-zinc-950 border border-zinc-700 hover:border-amber-400 text-left px-3 py-2 text-sm">
                    <strong>{i+1}. {displayTime(item.start)} - {displayTime(item.end)}</strong>
                    <span className="block text-xs text-zinc-400 truncate">{item.text}</span>
                  </button>
                ))}
                <button
                  onClick={exportSuggestedClips}
                  disabled={busy}
                  className="w-full rounded-xl p-3 bg-amber-400 hover:bg-amber-300 text-black font-bold disabled:opacity-50"
                >
                  {busy ? 'MP4 videolar hazırlanıyor... %' + progress : 'Tüm önerilen klipleri otomatik MP4 oluştur'}
                </button>

              </div>
            )}
          </div>
        )}
        {preview && (
          <div className="space-y-5 rounded-2xl bg-zinc-900 p-4 sm:p-6 border border-zinc-800">
            <video controls playsInline preload="metadata" src={preview}
              className="max-h-72 mx-auto w-full object-contain bg-black rounded-xl" />
            <p className="text-xs text-zinc-400">Kaynak süresi: {displayTime(duration)} · Süre aralığını saniye olarak seç.</p>
            <div className="grid grid-cols-2 gap-3">
              <label className="text-sm text-zinc-300">Başlangıç (sn)
                <input aria-label="Başlangıç" className="mt-2 w-full p-3 rounded-lg bg-zinc-950 border border-zinc-700 text-white"
                  type="number" inputMode="decimal" min="0" max={duration} step="0.1" value={start}
                  onChange={(e) => setStart(e.target.value)} disabled={busy}/>
              </label>
              <label className="text-sm text-zinc-300">Bitiş (sn)
                <input aria-label="Bitiş" className="mt-2 w-full p-3 rounded-lg bg-zinc-950 border border-zinc-700 text-white"
                  type="number" inputMode="decimal" min="0" max={duration} step="0.1" value={end}
                  onChange={(e) => setEnd(e.target.value)} disabled={busy}/>
              </label>
            </div>
            <div className="text-sm text-amber-300">Çıktı: {displayTime(selectedLength)}</div>
            <div className="grid grid-cols-2 gap-3">
              <label className="text-sm text-zinc-300">Çözünürlük
                <select value={resolution} onChange={(e) => setResolution(e.target.value)} disabled={busy}
                  className="mt-2 w-full p-3 rounded-lg bg-zinc-950 border border-zinc-700 text-white">
                  {Object.keys(presets).map((r) => <option key={r} value={r}>{r}</option>)}
                </select>
              </label>
              <label className="text-sm text-zinc-300">FPS
                <select value={fps} onChange={(e) => setFps(Number(e.target.value))} disabled={busy}
                  className="mt-2 w-full p-3 rounded-lg bg-zinc-950 border border-zinc-700 text-white">
                  {frameRates.map((r) => <option key={r} value={r}>{r} FPS</option>)}
                </select>
              </label>
            </div>
            <label className="block text-sm text-zinc-300">Sabit ekran yazısı (isteğe bağlı)
              <input type="text" value={textOverlay} onChange={(e) => setTextOverlay(e.target.value)} disabled={busy}
                placeholder="Örn. Bunu kimse beklemiyordu..." maxLength={140}
                className="mt-2 w-full p-3 rounded-lg bg-zinc-950 border border-zinc-700 text-white"/>
            </label>
            <p className="text-xs text-zinc-400">
              2K/4K ve 90/120 FPS işlemleri cihazına bağlıdır; yapay büyütme görüntüye gerçek ayrıntı katmaz.
              AI altyazı ve klip önerisi için önce yukarıdaki AI düğmesini çalıştır. Klip önerileri konuşma verisine dayanır; otomatik profesyonel kurgu değildir.
            </p>
            <button onClick={exportClip} disabled={!canExport || busy}
              className="w-full py-4 px-4 rounded-xl bg-amber-400 hover:bg-amber-300 text-black font-bold flex items-center justify-center gap-2 disabled:opacity-50">
              {busy ? <Loader2 className="animate-spin" size={19}/> : <Scissors size={19}/>}
              {busy ? 'MP4 hazırlanıyor… %' + progress : 'MP4 oluştur'}
            </button>
            {busy && <div className="h-2 rounded-full bg-zinc-700 overflow-hidden">
              <div className="bg-amber-400 h-full transition-all" style={{width: progress + '%'}}/>
            </div>}
          </div>
        )}
        {!!error && <div role="alert" className="flex gap-2 items-start text-sm text-red-300 p-4 rounded-xl border border-red-800 bg-red-950/30">
          <AlertTriangle size={18} className="shrink-0"/> {error}
        </div>}

        {batchResults.length > 0 && (
          <div className="rounded-2xl border border-amber-400/40 bg-zinc-900 p-4 sm:p-6 space-y-4">
            <h2 className="text-lg font-bold text-amber-400">Otomatik oluşturulan MP4 klipler</h2>
            {batchResults.map(item => (
              <div key={item.index} className="rounded-xl border border-zinc-700 p-3 space-y-2">
                <p className="text-sm text-zinc-300">Klip {item.index} · {displayTime(item.start)} – {displayTime(item.end)} · {(item.bytes/1048576).toFixed(1)} MB</p>
                <video src={item.url} controls playsInline preload="metadata" className="w-full max-h-60 rounded-xl bg-black object-contain" />
                <a href={item.url} download={'ravnex_clip_' + item.index + '.mp4'}
                  className="bg-amber-400 text-black font-bold flex items-center justify-center gap-2 rounded-xl p-3">
                  <Download size={18}/> Klip {item.index} indir
                </a>
              </div>
            ))}
          </div>
        )}
        {resultUrl && (
          <div className="rounded-2xl border border-emerald-700 bg-zinc-900 p-4 sm:p-6 space-y-4">
            <div className="flex items-center gap-2 text-emerald-400 font-semibold"><CheckCircle2 size={20}/> MP4 hazır · {(resultBytes / 1048576).toFixed(1)} MB</div>
            <video src={resultUrl} controls playsInline className="w-full max-h-96 rounded-xl bg-black object-contain"/>
            <a href={resultUrl} download={'ravnex_' + resolution.toLowerCase() + '_' + fps + 'fps.mp4'}
              className="bg-emerald-500 hover:bg-emerald-400 text-black font-bold flex items-center justify-center gap-2 rounded-xl p-4">
              <Download size={20}/> Videoyu indir
            </a>
          </div>
        )}
      </div>
    </div>
  );
}
