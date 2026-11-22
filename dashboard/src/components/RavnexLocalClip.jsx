import React, { useEffect, useMemo, useRef, useState } from 'react';
import { ALL_FORMATS, BlobSource, BufferTarget, Conversion, Input, Mp4OutputFormat, Output, Quality } from 'mediabunny';
import { Download, Scissors, Upload, AlertTriangle, CheckCircle2, Loader2 } from 'lucide-react';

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
  const [busy, setBusy] = useState(false);
  const [progress, setProgress] = useState(0);
  const [error, setError] = useState('');
  const [resultUrl, setResultUrl] = useState('');
  const [resultBytes, setResultBytes] = useState(0);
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
    setFile(null);
    setDuration(0);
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
      const width = await track.getDisplayWidth();
      const height = await track.getDisplayHeight();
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

  const exportClip = async () => {
    if (runningRef.current || !canExport) return;
    resetResult();
    runningRef.current = true;
    setBusy(true);
    setProgress(0);
    let converter;
    try {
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
      const options = {
        width, height, fit: 'cover', frameRate: Number(fps),
        codec: 'avc', quality: new Quality('high'),
        keyFrameInterval: 2,
      };
      if (caption) {
        let canvas;
        let ctx;
        options.process = (sample) => {
          if (!canvas) {
            canvas = new OffscreenCanvas(width, height);
            ctx = canvas.getContext('2d', { alpha: false });
            if (!ctx) throw new Error('Video çizimi bu tarayıcıda desteklenmiyor.');
          }
          ctx.clearRect(0, 0, width, height);
          sample.draw(ctx, 0, 0);
          ctx.save();
          ctx.textAlign = 'center';
          ctx.textBaseline = 'middle';
          ctx.font = '900 ' + Math.max(36, Math.floor(width * 0.067)) + 'px system-ui, sans-serif';
          ctx.lineWidth = Math.max(5, width * 0.009);
          ctx.strokeStyle = 'rgba(0,0,0,0.92)';
          ctx.fillStyle = '#fff';
          const words = caption.split(/\s+/);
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
        trim: { start: Number(start), end: Number(end) },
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
      converter.onProgress = (fraction) => setProgress(Math.max(0, Math.min(100, Math.round(fraction * 100))));
      await converter.execute();
      const bytes = output.target.buffer;
      if (!bytes || bytes.byteLength < 1024) throw new Error('MP4 oluşturulamadı.');
      const url = URL.createObjectURL(new Blob([bytes], { type: 'video/mp4' }));
      outputUrlRef.current = url;
      setResultUrl(url);
      setResultBytes(bytes.byteLength);
      setProgress(100);
    } catch (e) {
      setError((e?.message || String(e)).slice(0,500));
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
              Bu mod otomatik AI altyazı veya sahne seçimi yapmaz.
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
