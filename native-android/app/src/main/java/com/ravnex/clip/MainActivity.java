package com.ravnex.clip;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Independent RAVNEX CLIP Android client for the private self-hosted engine. */
public class MainActivity extends Activity {
    private static final int PICK_VIDEO = 101, SAVE_MEDIA = 102;
    private static final int BG = Color.rgb(13,15,20), SURFACE = Color.rgb(27,30,38);
    private static final int FG = Color.rgb(242,244,249), MUTED = Color.rgb(155,161,175);
    private static final int ACCENT = Color.rgb(226,49,72);
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Uri selectedVideo;
    private String selectedLabel = "Video seçilmedi", activeJobId;
    private String pendingDownload, pendingMime;
    private File pendingLocalFile;
    private LocalClipExporter localExporter;
    private final ArrayList<File> localClips = new ArrayList<>();
    private EditText serverInput, keyInput, urlInput, focusInput;
    private Spinner resolution, fps, duration, count, caption, captionPosition;
    private TextView status, selected, warning;
    private LinearLayout clips;
    private Button generate;
    private boolean busy;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activeJobId = getPreferences(0).getString("lastJobId", "");
        getWindow().setStatusBarColor(BG); getWindow().setNavigationBarColor(BG);
        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20),dp(28),dp(20),dp(28)); scroll.addView(root);
        TextView brand = text("RAVNEX",29,FG,true); root.addView(brand);
        TextView title = text("CLIP",37,ACCENT,true); root.addView(title);
        root.addView(text("Özel video üretim stüdyosu  •  Telefon + kendi motorun",13,MUTED,false));
        Button accounts = button("Hesaplar ve AI Bağlantıları", false); root.addView(accounts);
        accounts.setOnClickListener(v -> startActivity(new android.content.Intent(this, com.ravnex.clip.ui.AccountsActivity.class)));
        addSpace(root,18);
        root.addView(label("KAYNAK VİDEO"));
        Button browse = button("Galeriden MP4 / video seç", true); root.addView(browse);
        browse.setOnClickListener(v -> {Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE); i.setType("video/*"); startActivityForResult(i, PICK_VIDEO);});
        selected = text(selectedLabel,13,MUTED,false); root.addView(selected);
        Button quickLocal = button("TELEFONDA 9:16 KLİP OLUŞTUR",true); root.addView(quickLocal);
        quickLocal.setOnClickListener(v -> runLocal());
        root.addView(text("Sunucu gerekmez. Varsayılan: 1080p, 30 sn, 3 klip. AI altyazı ve yüz takibi bu modda yoktur.",12,MUTED,false));
        Button clearVideo=button("Seçimi kaldır / bağlantıya geç",false);root.addView(clearVideo);
        clearVideo.setOnClickListener(v->{selectedVideo=null;selectedLabel="Video seçilmedi";selected.setText(selectedLabel);});
        addSpace(root,10);
        urlInput = field("veya https://youtube.com/watch?v=...", false);
        urlInput.setSingleLine(true); root.addView(urlInput);
        root.addView(text("Bağlantılar yalnızca kullanma hakkınız bulunan videolar için. Her bağlantı indirilemeyebilir.",11,MUTED,false));
        addSpace(root,12);
        root.addView(label("ÇIKTI AYARLARI"));
        resolution = spinner(new String[]{"1080p","2K","4K"}); root.addView(pair("Çözünürlük",resolution));
        fps = spinner(new String[]{"24","30","45","60","90","120"}); fps.setSelection(1); root.addView(pair("FPS",fps));
        duration = spinner(new String[]{"10","15","30","45","60","90","120","180","240","300","600"}); duration.setSelection(2); root.addView(pair("Hedef süre (sn)",duration));
        count = spinner(new String[]{"1","2","3","4","5","6","8","10","12"}); count.setSelection(2); root.addView(pair("Klip adedi",count));
        caption = spinner(new String[]{"Kalın modern","Küçük modern","Sarı vurgu","Arka plan kutusu"}); root.addView(pair("Altyazı stili",caption));
        captionPosition = spinner(new String[]{"Altta","Ortada","Üstte"}); root.addView(pair("Altyazı konumu",captionPosition));
        focusInput = field("İsteğe bağlı manuel kadraj: 0.0 (sol) – 1.0 (sağ)",false);
        focusInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        root.addView(focusInput);
        addSpace(root,16);
        root.addView(text("Telefon modu, kaynak videonun kare hızını korur; üstteki FPS ayarı yalnızca AI sunucu moduna uygulanır.",12,MUTED,false));
        addSpace(root,18);
        root.addView(label("AI SUNUCUSU · İSTEĞE BAĞLI"));
        serverInput = field("https://sunucum.example veya http://192.168.1.10:8765",false);
        serverInput.setSingleLine(true);
        serverInput.setText(getPreferences(0).getString("endpoint", "")); root.addView(serverInput);
        keyInput = field("Kişisel API anahtarı",true);
        keyInput.setText(getPreferences(0).getString("apikey", "")); root.addView(keyInput);
        Button check = button("Bağlantıyı kaydet ve denetle", false); root.addView(check);
        check.setOnClickListener(v -> {saveSettings(); io.execute(() -> {
            try { JSONObject r = new JSONObject(fetch("GET","/health",null,null)); updateStatus(r.optBoolean("ok") ? "Sunucu hazır ✓" : "FFmpeg bulunamadı"); }
            catch(Exception e) { updateStatus("Bağlantı hatası: " + e.getMessage()); }
        });});
        addSpace(root,12);
        generate = button("AI KLİPLERİ OLUŞTUR (SUNUCU)",false); root.addView(generate);
        generate.setOnClickListener(v -> start());
        addSpace(root,12);
        status = text("Video seçin; telefonda klip üretimi sunucusuz çalışır.",14,FG,false); root.addView(status);
        Button resume = button("SON İŞLEMİ YENİDEN KONTROL ET", false); root.addView(resume);
        resume.setOnClickListener(v -> {
            String last = getPreferences(0).getString("lastJobId", "");
            if(last.isEmpty()){updateStatus("Kaydedilmiş işlem yok.");return;}
            if(busy){updateStatus("Mevcut işlem tamamlanmalı.");return;}
            busy=true;generate.setEnabled(false);
            clips.removeAllViews();
            io.execute(() -> {
                try{updateStatus("Son işlem yeniden kontrol ediliyor...");activeJobId=last;poll(last);}
                catch(Exception e){updateStatus("İşlem geri yüklenemedi: "+e.getMessage());}
                finally{busy=false;runOnUiThread(()->generate.setEnabled(true));}
            });
        });
        warning = text("",12,MUTED,false); root.addView(warning);
        addSpace(root,16);
        root.addView(label("ÜRETİLEN KLİPLER"));
        clips = new LinearLayout(this); clips.setOrientation(LinearLayout.VERTICAL); root.addView(clips);
        root.addView(text("Telefon modu: internet ve sunucu olmadan 9:16 MP4 klip. Akıllı sahne seçimi, yüz takibi ve otomatik altyazı için özel sunucu modu gerekir. Cihazın desteklemediği 2K/4K kodlama başarısız olabilir.",12,MUTED,false));
        setContentView(scroll);
        localExporter = new LocalClipExporter(this);
        if (getIntent().getBooleanExtra("ravnex_local_smoke", false)
                && (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            File fixture = new File(getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES), "ravnex-fixture.mp4");
            if (fixture.isFile()) {
                selectedVideo = Uri.fromFile(fixture);
                selectedLabel = fixture.getName();
                selected.setText(selectedLabel);
                main.postDelayed(() -> runLocal(), 500);
            }
        }
    }

    private int dp(int v){return (int)(getResources().getDisplayMetrics().density*v+.5f);}
    private TextView text(String t,int sp,int color,boolean bold){TextView x = new TextView(this);
        x.setText(t); x.setTextSize(sp); x.setTextColor(color); if(bold) x.setTypeface(null, Typeface.BOLD);
        x.setPadding(0,dp(5),0,dp(5)); return x;}
    private TextView label(String s){TextView t=text(s,12,ACCENT,true);t.setLetterSpacing(.12f);return t;}
    private void addSpace(LinearLayout parent,int height){ View v=new View(this);parent.addView(v,new LinearLayout.LayoutParams(1,dp(height)));}
    private GradientDrawable shape(int color){GradientDrawable bg=new GradientDrawable(); bg.setColor(color); bg.setCornerRadius(dp(13)); return bg;}
    private Button button(String text, boolean red){ Button b = new Button(this); b.setAllCaps(false);
        b.setText(text); b.setTextSize(14);b.setTextColor(FG);b.setBackground(shape(red?ACCENT:SURFACE));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(52));p.setMargins(0,dp(5),0,dp(5));b.setLayoutParams(p);return b;}
    private EditText field(String hint, boolean password){EditText x=new EditText(this);x.setSingleLine(true);
        x.setTextColor(FG);x.setHintTextColor(MUTED);x.setTextSize(13);x.setHint(hint);
        x.setPadding(dp(12),dp(10),dp(12),dp(10));x.setBackground(shape(SURFACE));
        if(password) x.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1,dp(52));p.setMargins(0,dp(5),0,dp(5));x.setLayoutParams(p);return x;}
    private Spinner spinner(String[] choices){Spinner s=new Spinner(this);ArrayAdapter<String> a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,choices);
        s.setAdapter(a);return s;}
    private LinearLayout pair(String name,Spinner spinner){LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
        row.setOrientation(LinearLayout.HORIZONTAL);row.setBackground(shape(SURFACE));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(51));p.setMargins(0,dp(4),0,dp(4));row.setLayoutParams(p);
        TextView t=text(name,13,FG,false);t.setPadding(dp(12),0,0,0);row.addView(t,new LinearLayout.LayoutParams(0,-2,1));
        row.addView(spinner,new LinearLayout.LayoutParams(dp(145),-2));return row;}
    private String base(){String value=serverInput.getText().toString().trim();
        while(value.endsWith("/"))value=value.substring(0,value.length()-1);
        if(!(value.startsWith("https://") || value.startsWith("http://")))throw new IllegalArgumentException("Sunucu URL http(s) ile başlamalı");
        return value;}
    private void saveSettings(){getPreferences(0).edit().putString("endpoint",serverInput.getText().toString().trim())
        .putString("apikey",keyInput.getText().toString()).apply();}
    private void updateStatus(String value){runOnUiThread(()->status.setText(value));}
    private JSONObject settings() throws Exception{JSONObject o=new JSONObject();
        o.put("resolution",resolution.getSelectedItem().toString());o.put("fps",Integer.parseInt(fps.getSelectedItem().toString()));
        o.put("duration",Integer.parseInt(duration.getSelectedItem().toString()));
        o.put("count",Integer.parseInt(count.getSelectedItem().toString()));
        o.put("caption_style",new String[]{"bold","small","yellow","box"}[caption.getSelectedItemPosition()]);
        o.put("caption_position",new String[]{"bottom","middle","top"}[captionPosition.getSelectedItemPosition()]);
        String f=focusInput.getText().toString().trim();if(!f.isEmpty()){double n=Double.parseDouble(f);
            if(n<0||n>1)throw new IllegalArgumentException("Kadraj 0–1 arasında olmalı");o.put("focus_x",n);}return o;}

    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){super.onActivityResult(requestCode,resultCode,data);
        if(resultCode!=RESULT_OK || data==null)return;
        if(requestCode==PICK_VIDEO){selectedVideo=data.getData();if(selectedVideo==null)return;
            selectedLabel="Seçilen video";
            try(Cursor c=getContentResolver().query(selectedVideo,null,null,null,null)){
                if(c!=null && c.moveToFirst()){int ix=c.getColumnIndex(OpenableColumns.DISPLAY_NAME);if(ix>=0)selectedLabel=c.getString(ix);}}
            catch(Exception ignored){}
            try{MediaMetadataRetriever m=new MediaMetadataRetriever();m.setDataSource(this,selectedVideo);
                String ms=m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                String w=m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                String h=m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                selectedLabel += "\n"+(Long.parseLong(ms)/1000)+" sn · "+w+"×"+h;
                m.release();}catch(Exception ignored){}
            selected.setText(selectedLabel);
            try { getContentResolver().takePersistableUriPermission(selectedVideo, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (SecurityException ignored) {}
        }else if(requestCode==SAVE_MEDIA){
            Uri target=data.getData();
            if(target==null) return;
            if(pendingLocalFile != null){
                File source = pendingLocalFile;
                pendingLocalFile = null;
                io.execute(()->{ updateStatus("Dosya kaydediliyor...");
                    try(InputStream in=new FileInputStream(source);
                        OutputStream out=getContentResolver().openOutputStream(target)){
                        if(out==null) throw new IOException("Hedef dosya açılamadı");
                        byte[] buffer=new byte[65536]; int n;
                        while((n=in.read(buffer))!=-1) out.write(buffer,0,n);
                        updateStatus("MP4/ZIP kaydedildi ✓");
                    }catch(Exception e){updateStatus("Kaydetme hatası: "+e.getMessage());}
                });
            }else if(pendingDownload!=null){
                String path=pendingDownload;
                io.execute(()->{updateStatus("Dosya indiriliyor...");
                    try{HttpURLConnection c=open("GET",path,null);
                        if(c.getResponseCode()!=200)throw new IOException("HTTP "+c.getResponseCode());
                        try(InputStream in=c.getInputStream();OutputStream out=getContentResolver().openOutputStream(target)){
                            if(out==null)throw new IOException("Dosya kaydedilemiyor");byte[] chunk=new byte[65536];int n;
                            while((n=in.read(chunk))!=-1)out.write(chunk,0,n);
                        }finally{c.disconnect();}updateStatus("Dosya telefona kaydedildi ✓");
                    }catch(Exception e){updateStatus("İndirme hatası: "+e.getMessage());}
                });
            }
        }
    }

    private void runLocal(){
        if(busy){updateStatus("Önce devam eden işlemi tamamlayın");return;}
        if(selectedVideo == null){updateStatus("Önce galeriden bir video seçin");return;}
        if(localExporter == null){updateStatus("Yerel motor yüklenmedi");return;}
        int seconds=Integer.parseInt(duration.getSelectedItem().toString());
        int requested=Integer.parseInt(count.getSelectedItem().toString());
        String quality=resolution.getSelectedItem().toString();
        busy=true;generate.setEnabled(false);clips.removeAllViews();
        warning.setText("Yerel mod sahne veya konuşma analizi yapmaz; videodan zamana göre parçalar seçer. Türkçe altyazı eklemez.");
        localExporter.start(selectedVideo, seconds, requested, quality, new LocalClipExporter.Callback(){
            @Override public void progress(String message){updateStatus(message);}
            @Override public void failed(String message){
                busy=false;updateStatus("Yerel işlem hatası: "+message);
                main.post(()->generate.setEnabled(true));
            }
            @Override public void completed(List<File> files){
                busy=false;localClips.clear();localClips.addAll(files);
                main.post(()->{
                    generate.setEnabled(true);
                    clips.removeAllViews();
                    updateStatus(files.size()+" yerel MP4 klip oluşturuldu ✓");
                    for(int i=0;i<files.size();i++){
                        File video=files.get(i);
                        clips.addView(text("Yerel Klip "+(i+1)+"  •  "+(video.length()/1024/1024)+" MB",14,FG,true));
                        Button save=button("KLİP "+(i+1)+" MP4 KAYDET",false);clips.addView(save);
                        save.setOnClickListener(v->saveLocal(video,"video/mp4"));
                    }
                    Button all=button("TÜM YEREL KLİPLERİ ZIP KAYDET",true);clips.addView(all);
                    all.setOnClickListener(v->io.execute(()->{
                        try{
                            File zip=new File(getCacheDir(),"ravnex-local-clips.zip");
                            try(ZipOutputStream out=new ZipOutputStream(new java.io.FileOutputStream(zip))){
                                byte[] chunk=new byte[65536];
                                for(File input:files){
                                    out.putNextEntry(new ZipEntry(input.getName()));
                                    try(InputStream in=new FileInputStream(input)){int n;while((n=in.read(chunk))!=-1)out.write(chunk,0,n);}
                                    out.closeEntry();
                                }
                            }
                            main.post(()->saveLocal(zip,"application/zip"));
                        }catch(Exception e){updateStatus("ZIP hatası: "+e.getMessage());}
                    }));
                });
            }
        });
    }
    private void saveLocal(File file,String mime){
        pendingDownload=null;
        pendingLocalFile=file;
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mime);
        intent.putExtra(Intent.EXTRA_TITLE,file.getName());
        startActivityForResult(intent,SAVE_MEDIA);
    }

    private void start(){if(busy)return;
        try{saveSettings();base();JSONObject options=settings();
            boolean useFile=selectedVideo!=null;String url=urlInput.getText().toString().trim();
            if(!useFile && url.isEmpty())throw new IllegalArgumentException("Galeriden video seçin veya bağlantı girin");
            busy=true;generate.setEnabled(false);clips.removeAllViews();warning.setText("");
            updateStatus("Video gönderiliyor...");
            io.execute(()->{
                try{String response=useFile?upload(options):fetch("POST","/jobs/url",new JSONObject().put("url",url).put("settings",options).toString(),"application/json");
                    JSONObject job=new JSONObject(response);activeJobId=job.getString("id");
                    getPreferences(0).edit().putString("lastJobId",activeJobId).apply();
                    poll(activeJobId);
                }catch(Exception e){updateStatus("Üretim hatası: "+e.getMessage());}
                finally{busy=false;main.post(()->generate.setEnabled(true));}
            });
        }catch(Exception e){updateStatus("Ayar hatası: "+e.getMessage());}}

    private HttpURLConnection open(String method,String path,String contentType)throws IOException{
        URL url=new URL(base()+path);HttpURLConnection c=(HttpURLConnection)url.openConnection();
        c.setRequestMethod(method);c.setConnectTimeout(15000);c.setReadTimeout(120000);
        c.setRequestProperty("X-Api-Key",keyInput.getText().toString());
        if(contentType!=null)c.setRequestProperty("Content-Type",contentType);
        return c;}
    private String read(HttpURLConnection c)throws IOException{
        int status=c.getResponseCode();InputStream stream=status>=400?c.getErrorStream():c.getInputStream();
        if(stream==null)throw new IOException("HTTP "+status);
        try(InputStream in=stream;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){out.write(b,0,n);if(out.size()>2_000_000)throw new IOException("Yanıt çok büyük");}
            String body=out.toString("UTF-8");if(status>=400)throw new IOException("HTTP "+status+": "+body);return body;
        }finally{c.disconnect();}}
    private String fetch(String method,String path,String body,String contentType)throws IOException{
        HttpURLConnection c=open(method,path,contentType);
        if(body!=null){c.setDoOutput(true);try(OutputStream out=c.getOutputStream()){
            out.write(body.getBytes(StandardCharsets.UTF_8));}}
        return read(c);
    }
    private String upload(JSONObject opts)throws Exception{
        String boundary="RavnexBoundary"+System.currentTimeMillis();
        HttpURLConnection c=open("POST","/jobs/file","multipart/form-data; boundary="+boundary);
        c.setDoOutput(true);c.setChunkedStreamingMode(1024*1024);
        String prefix="--"+boundary+"\r\nContent-Disposition: form-data; name=\"settings\"\r\n\r\n"+opts+"\r\n";
        String name="ravnex-input.mp4";
        String header="--"+boundary+"\r\nContent-Disposition: form-data; name=\"video\"; filename=\""+name+"\"\r\nContent-Type: video/mp4\r\n\r\n";
        try(OutputStream out=c.getOutputStream();InputStream in=getContentResolver().openInputStream(selectedVideo)){
            if(in==null)throw new IOException("Galeri dosyasına erişim yok");
            out.write(prefix.getBytes(StandardCharsets.UTF_8));out.write(header.getBytes(StandardCharsets.UTF_8));
            byte[] buffer=new byte[1024*1024];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);
            out.write(("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));
        }return read(c);
    }
    private void poll(String id)throws Exception{
        for(int attempts=0;attempts<2880;attempts++){
            JSONObject state=new JSONObject(fetch("GET","/jobs/"+id,null,null));
            String phase=state.optString("state","unknown");
            updateStatus("İşlem: "+phase+"  •  %"+state.optInt("progress",0));
            if("ready".equals(phase)){showClips(state);return;}
            if("error".equals(phase))throw new IOException(state.optString("error","Bilinmeyen hata"));
            Thread.sleep(2500);
        }throw new IOException("İş takip süresi aşıldı");
    }
    private void showClips(JSONObject result){main.post(()->{
        try{
            JSONArray arr=result.getJSONArray("clips");
            status.setText(arr.length()+" klip tamamlandı. MP4 indirilebilir ✓");
            JSONObject src=result.optJSONObject("source_info");
            if(src!=null){clips.addView(text("Kaynak: "+String.format(java.util.Locale.US,"%.0f",src.optDouble("duration"))+" sn  ·  "+src.optInt("width")+"×"+src.optInt("height")+"  ·  "+src.optDouble("fps")+" FPS",12,MUTED,false));}
            warning.setText(result.optJSONArray("warnings")!=null?result.optJSONArray("warnings").toString():"");
            for(int i=0;i<arr.length();i++){
                JSONObject clip=arr.getJSONObject(i);final int index=i;
                clips.addView(text("Klip "+(i+1)+"  ·  "+String.format(java.util.Locale.US,"%.1f",clip.optDouble("duration"))+" sn  ·  "+clip.optInt("width")+"×"+clip.optInt("height"),14,FG,true));
                Button download=button("MP4 indir  #"+(i+1),false);clips.addView(download);
                download.setOnClickListener(v->saveRequest("/jobs/"+activeJobId+"/clips/"+index,"video/mp4","ravnex-clip-"+(index+1)+".mp4"));
                JSONArray cues=clip.optJSONArray("captions");
                if(cues!=null && cues.length()>0){Button edit=button("Altyazıyı düzelt  #"+(i+1),false);clips.addView(edit);
                    edit.setOnClickListener(v->editCaptions(index,cues));}
            }
            Button all=button("TÜMÜNÜ ZIP İNDİR",true);clips.addView(all);
            all.setOnClickListener(v->saveRequest("/jobs/"+activeJobId+"/bundle","application/zip","ravnex-clips.zip"));
        }catch(Exception e){status.setText("Sonuç okuma hatası: "+e.getMessage());}
    });}
    private void editCaptions(int index,JSONArray cues){
        try{StringBuilder old=new StringBuilder();
            for(int k=0;k<cues.length();k++){if(k>0)old.append(' ');old.append(cues.getJSONObject(k).optString("text"));}
            EditText entry=new EditText(this);entry.setText(old.toString());entry.setTextSize(15);
            entry.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            entry.setMinLines(4);
            new AlertDialog.Builder(this).setTitle("Altyazı düzeltme").setMessage("Zamanlamayı korumak için kelime sayısını değiştirmeyin.")
                .setView(entry).setNegativeButton("Vazgeç",null).setPositiveButton("Düzelt ve yeniden işle",(dialog,which)->{
                    String changed=entry.getText().toString().trim();
                    String[] words=changed.split("\\s+");
                    if(words.length!=cues.length()){updateStatus("Kelime sayısı değişmemeli ("+cues.length()+" kelime)");return;}
                    io.execute(()->{
                        try{updateStatus("Altyazı düzeltiliyor, MP4 tekrar hazırlanıyor...");
                            JSONArray values=new JSONArray();for(String word:words)values.put(word);
                            JSONObject input=new JSONObject();input.put("words",values);
                            fetch("POST","/jobs/"+activeJobId+"/clips/"+index+"/captions",input.toString(),"application/json");
                            JSONObject refreshed=new JSONObject(fetch("GET","/jobs/"+activeJobId,null,null));
                            runOnUiThread(()->clips.removeAllViews());
                            showClips(refreshed);
                        }catch(Exception e){updateStatus("Düzeltme hatası: "+e.getMessage());}
                    });
                }).show();
        }catch(Exception e){updateStatus("Altyazı hatası: "+e.getMessage());}
    }
    private void saveRequest(String path,String mime,String filename){pendingDownload=path;pendingMime=mime;
        Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mime);i.putExtra(Intent.EXTRA_TITLE,filename);startActivityForResult(i,SAVE_MEDIA);}
    @Override protected void onDestroy(){
        if(localExporter != null && busy) localExporter.cancel();
        io.shutdownNow(); super.onDestroy();
    }
}