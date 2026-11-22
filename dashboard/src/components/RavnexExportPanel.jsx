import React, { useState } from 'react';
import { Download, Loader2, Film, Info } from 'lucide-react';

export default function RavnexExportPanel({ jobId, clipCount, apiFetch }) {
  const [clipIndex, setClipIndex] = useState(0);
  const [resolution, setResolution] = useState('1080p');
  const [fps, setFps] = useState(30);
  const [interpolate, setInterpolate] = useState(false);
  const [working, setWorking] = useState(false);
  const [error, setError] = useState('');

  const download = async () => {
    setWorking(true);
    setError('');
    try {
      const res = await apiFetch('/api/ravnex/export', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          job_id: jobId,
          clip_index: clipIndex,
          resolution,
          fps,
          interpolate,
        }),
      });
      if (!res.ok) {
        let message = res.statusText || 'Export could not complete';
        try { message = String((await res.json()).detail || message); }
        catch (_) { /* unparseable API error */ }
        throw new Error(message);
      }
      const blob = await res.blob();
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = 'ezgi_clip_' + (clipIndex + 1) + '_' + resolution + '_' + fps + 'fps.mp4';
      document.body.appendChild(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(url), 2000);
    } catch (e) {
      setError(e?.message || 'Export failed.');
    } finally {
      setWorking(false);
    }
  };

  return (
    <section className="p-3 sm:p-4 rounded-xl border border-paper3 bg-paper3/40 space-y-3" aria-label="RAVNEX advanced export">
      <div className="flex items-center gap-2">
        <Film size={18} className="text-brass" />
        <strong className="text-sm text-ink">Profesyonel MP4 dışa aktar</strong>
      </div>
      <div className="grid grid-cols-2 sm:grid-cols-3 gap-2">
        <label className="text-xs text-muted space-y-1">
          <span>Klip</span>
          <select className="w-full rounded-lg border border-paper3 bg-paper p-2 text-ink"
            value={clipIndex} onChange={(e) => setClipIndex(Number(e.target.value))}>
            {Array.from({ length: clipCount }, (_, i) =>
              <option value={i} key={i}>Klip {i + 1}</option>)}
          </select>
        </label>
        <label className="text-xs text-muted space-y-1">
          <span>Çözünürlük</span>
          <select className="w-full rounded-lg border border-paper3 bg-paper p-2 text-ink"
            value={resolution} onChange={(e) => setResolution(e.target.value)}>
            <option value="1080p">1080 × 1920</option>
            <option value="2k">2K · 1440 × 2560</option>
            <option value="4k">4K · 2160 × 3840</option>
          </select>
        </label>
        <label className="text-xs text-muted space-y-1">
          <span>Kare hızı</span>
          <select className="w-full rounded-lg border border-paper3 bg-paper p-2 text-ink"
            value={fps} onChange={(e) => setFps(Number(e.target.value))}>
            {[24, 30, 45, 60, 90, 120].map((value) =>
              <option key={value} value={value}>{value} FPS</option>)}
          </select>
        </label>
      </div>
      <label className="flex items-start gap-2 text-xs text-muted">
        <input type="checkbox" className="mt-0.5" checked={interpolate}
          onChange={(e) => setInterpolate(e.target.checked)} />
        <span>Yüksek FPS için hareket ara kareleri hesapla (yavaş olabilir; hareket hataları oluşturabilir).</span>
      </label>
      <div className="flex gap-2 items-start text-xs text-muted">
        <Info size={13} className="shrink-0 mt-0.5" />
        <span>1080p, 2K, 4K gerçek dosya boyutlarıdır. Kaynak düşük çözünürlüklüyse ayrıntı yapay olarak artmaz. Süre, seçilen klibin gerçek süresidir.</span>
      </div>
      {error && <p className="text-xs text-danger" role="alert">{error}</p>}
      <button type="button" className="btn-primary w-full justify-center"
        disabled={working || !jobId || clipCount < 1} onClick={download}>
        {working ? <><Loader2 size={16} className="animate-spin" /> MP4 hazırlanıyor…</>
          : <><Download size={16} /> MP4 oluştur ve indir</>}
      </button>
    </section>
  );
}
