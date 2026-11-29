package com.ravnex.clip.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * V4 Turkish In-App Help Center & Quick-Start Onboarding Wizard (Section 9):
 *  - Plain Turkish step-by-step workflow for first-time users without technical jargon.
 *  - Official verified API key console links (Groq, Google AI Studio, NVIDIA Build, OpenRouter).
 *  - Clear explanation of ASR vs LLM, free quota protection, HTTP 400/401/402/404/429 fixes,
 *    multi-format aspect ratios, Fixed vs Dynamic subtitle sizing, Smart Crop V4, backup & upgrade.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HelpCenterDialog(
    onDismiss: () -> Unit,
    onOpenAccounts: () -> Unit
) {
    val context = LocalContext.current
    var section by remember { mutableIntStateOf(0) }

    fun openOfficialUrl(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(RavnexColors.Background)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Yardım Merkezi & Başlangıç Rehberi", color = RavnexColors.TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text("RAVNEX Clip V4.5 · Adım adım kullanım, ücretsiz API, 12 dil ve sorun giderme", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                }
                OutlinedButton(onClick = onDismiss) { Text("Kapat", color = RavnexColors.TextSecondary) }
            }

            ChoiceChipRow(
                items = listOf(0, 1, 2, 3),
                selected = section,
                label = {
                    when (it) {
                        0 -> "İlk Video Sihirbazı"
                        1 -> "Ücretsiz API Kurulumu"
                        2 -> "Format, Altyazı & Kadraj"
                        else -> "Hata & Yedekleme"
                    }
                },
                onSelect = { section = it }
            )

            when (section) {
                0 -> {
                    SectionCard(
                        title = "5 Adımda İlk Profesyonel Videonuz",
                        subtitle = "Teknik bilgi gerekmez — Otomatik Pro modu sizin yerinize en güvenli ayarları seçer."
                    ) {
                        Text(
                            "1. Kaynak Video Seçin:\n" +
                                "   Stüdyo sekmesinde 'Galeriden Kaynak Video Seç' butonuna dokunun. Uzun videonun tamamı analiz edilir.\n\n" +
                                "2. Format & Platform Seçin:\n" +
                                "   Shorts/Reels/TikTok için 9:16, YouTube yatay için 16:9, Instagram Akış için 4:5 veya 1:1 seçin. İsterseniz 'Çoklu Oran' ile aynı klipten tek iş içinde birden fazla oran üretin.\n\n" +
                                "3. Klip Adedi ve Süre Belirleyin:\n" +
                                "   Örn. 3 Klip · 10–60 sn (veya Otomatik İdeal Süre). Uygulama cümle sonlarına göre doğal değişken uzunlukta klipler çıkarır.\n\n" +
                                "4. İsteğe Bağlı Ücretsiz AI Anahtarı Ekleyin:\n" +
                                "   Otomatik Türkçe altyazı ve akıllı konu seçimi için Hesaplar sekmesinden ücretsiz Groq ve/veya Google Gemini anahtarı ekleyin. Anahtar yoksa yerel ses+sahne analizi ve SRT/VTT içe aktarım çalışır.\n\n" +
                                "5. Üret, Önizle, Kaydet & Paylaş:\n" +
                                "   Klipler sekmesinde gerçek oranda önizleyin, Galeriye kaydedin, SRT/VTT veya ZIP paketi dışa aktarın, CapCut/Alight Motion veya sosyal medya uygulamalarına gönderin.",
                            color = RavnexColors.TextPrimary,
                            fontSize = 12.sp
                        )
                    }

                    Button(
                        onClick = {
                            onDismiss()
                            onOpenAccounts()
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                    ) {
                        Text("Hesaplar Sekmesini Aç (Ücretsiz AI Anahtarı Ekle)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }

                1 -> {
                    SectionCard(
                        title = "ASR ve LLM Farkı Nedir?",
                        subtitle = "İki farklı görev için en iyi ücretsiz katmanlar"
                    ) {
                        Text(
                            "• ASR (Konuşmayı Yazıya Çevirme / Altyazı):\n" +
                                "  Videodaki Türkçe konuşmayı kelime zamanlarıyla yazıya döker. En hızlı ve kararlı ücretsiz seçenek: Groq Whisper. Yedek: Google Gemini Audio.\n\n" +
                                "• LLM (Anlamlı Klip Seçimi & SEO):\n" +
                                "  Tüm zaman çizelgesini inceleyip en güçlü kanca, bilgi ve hikaye anlarını seçer; başlık ve hashtag önerir. Ücretsiz seçenekler: Google Gemini, Groq, NVIDIA NIM, OpenRouter (:free).\n\n" +
                                "• Önemli Not (Web Abonelikleri):\n" +
                                "  ChatGPT Plus, Claude Pro ve Google AI Pro web/uygulama abonelikleri otomatik geliştirici API anahtarına dönüşmez. Bu abonelikler Hesaplar sekmesindeki 'Manuel Abonelik Köprüsü' ile ek ücret ödemeden kullanılabilir.\n\n" +
                                "• Güvenlik Uyarısı:\n" +
                                "  API anahtarlarınızı YALNIZCA bu uygulamanın şifreli Hesaplar ekranına yapıştırın; asla sohbet uygulamalarına, ekran görüntülerine veya üçüncü taraf sitelere paylaşmayın.",
                            color = RavnexColors.TextPrimary,
                            fontSize = 12.sp
                        )
                    }

                    SectionCard(
                        title = "Resmi Ücretsiz API Anahtarı Alma Bağlantıları",
                        subtitle = "Dokunarak resmi sayfayı açın, anahtar oluşturun ve Hesaplar sekmesine yapıştırıp '4 Aşamalı Test' çalıştırın."
                    ) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { openOfficialUrl("https://console.groq.com/keys") }) {
                                Text("Groq (Türkçe Whisper ✓)", fontSize = 11.sp, color = RavnexColors.Success)
                            }
                            OutlinedButton(onClick = { openOfficialUrl("https://aistudio.google.com/apikey") }) {
                                Text("Google AI Studio (Gemini ✓)", fontSize = 11.sp, color = RavnexColors.Success)
                            }
                            OutlinedButton(onClick = { openOfficialUrl("https://build.nvidia.com/settings/api-keys") }) {
                                Text("NVIDIA Build NIM", fontSize = 11.sp, color = RavnexColors.Purple)
                            }
                            OutlinedButton(onClick = { openOfficialUrl("https://openrouter.ai/keys") }) {
                                Text("OpenRouter (:free)", fontSize = 11.sp, color = RavnexColors.Purple)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "• Ücretsiz Mod varsayılan AÇIKTIR: OpenAI, Claude, DeepSeek ve Moonshot gibi ücretli API'ler açık izniniz olmadan asla çağrılmaz.\n" +
                                "• OpenRouter ücretsiz modda yalnızca pricing=0 / :free modelleri kullanır.",
                            color = RavnexColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }

                2 -> {
                    SectionCard(
                        title = "Çoklu Video Oranları & Platform Rehberi",
                        subtitle = "Her oran gerçek çift piksel boyutlarla ve esnetmeden üretilir."
                    ) {
                        Text(
                            "• 9:16 (1080×1920): YouTube Shorts, Instagram Reels, TikTok tam ekran.\n" +
                                "• 16:9 (1920×1080): Standart YouTube yatay, X, sunum.\n" +
                                "• 1:1 (1080×1080): Kare gönderi, X, YouTube Shorts (3 dk'ya kadar).\n" +
                                "• 4:5 (1080×1350): Instagram ve Facebook akış gönderisi.\n" +
                                "• 4:3 (1440×1080) & 3:4 (1080×1440): Klasik yatay ve portre.\n" +
                                "• 21:9 (2520×1080): Sinematik geniş (gerçek 7:3). Cihaz kodlayıcı sınırına takılırsa oran bozulmadan en yakın güvenli boyut teklif edilir.\n" +
                                "• Orijinal & Özel: Kaynak en-boy/yönünü korur veya çift piksel özel boyut verir.",
                            color = RavnexColors.TextPrimary,
                            fontSize = 12.sp
                        )
                    }

                    SectionCard(
                        title = "Altyazı V4 (Sabit Boyut) & Akıllı Kadraj V4",
                        subtitle = "V3 geri bildirimleriyle geliştirilen temel kalite özellikleri"
                    ) {
                        Text(
                            "• Sabit Boyut Modu (Varsayılan): Kısa kelimelerde ani büyüme, uzun cümlelerde küçülme YAPMAZ. Uzun cümleler gerçek kelime zamanlarına göre doğal parçalara bölünür; tüm klipte aynı okunaklı font boyutu korunur.\n" +
                                "• 26 Hazır Stil + SRT/VTT: Animasyonu tamamen kapatabilir, önizlemede gördüğünüz birebir yerleşimi MP4 çıktısında alabilirsiniz.\n" +
                                "• Akıllı Kadraj V4: Yüz ve baş çevresinde geniş kesilmez pay bırakır. Yatay kaynak yatay çıktıda gereksiz kırpılmaz; 3+ kişide güvenli geniş (Bulanık Arka Plan), 2 konuşmacıda orana uygun Bölünmüş Ekran uygulanır.\n" +
                                "• Kalite & FPS: 1080p ve 24/30/45/60 FPS zorunlu temeldir. 2K/4K/90/120 FPS ve H.265 cihaz donanımına bağlı opsiyoneldir; kaynaktan yüksek FPS yapay ara kare üretmez.",
                            color = RavnexColors.TextPrimary,
                            fontSize = 12.sp
                        )
                    }
                }

                else -> {
                    SectionCard(
                        title = "API Hata Kodları ve Çözümleri",
                        subtitle = "4 Aşamalı Bağlantı Testi gerçek kök nedeni açıkça gösterir"
                    ) {
                        Text(
                            "• HTTP 401 / 403: Anahtar hatalı, iptal edilmiş veya eksik kopyalanmış → Resmi konsoldan yeni anahtar alıp tekrar kaydedin.\n" +
                                "• HTTP 402: Sağlayıcı hesabında kredi/bakiye yok (DeepSeek / Mistral) → Ücretsiz Groq veya Gemini kullanın.\n" +
                                "• HTTP 400 (Claude): Anthropic hesabında kredi bakiyesi eksik.\n" +
                                "• HTTP 404: Eski/kaldırılmış model adı → Uygulama canlı katalogdan güncel modeli otomatik bulur.\n" +
                                "• HTTP 429: Dakikalık veya günlük ücretsiz kota doldu → Kısa süre bekleyin veya yedek ücretsiz sağlayıcı ekleyin.\n" +
                                "• ASR Başarısız Olursa: Uygulama bunu sessizce başarı saymaz; 'Tekrar Dene', 'SRT İçe Aktar' veya 'Altyazısız Devam' seçeneklerini sunar.",
                            color = RavnexColors.TextPrimary,
                            fontSize = 12.sp
                        )
                    }

                    SectionCard(
                        title = "Yedekleme, Güncelleme & İmza Güvenliği",
                        subtitle = "Verilerinizi sürüm geçişlerinde güvenle koruyun"
                    ) {
                        Text(
                            "• Temiz kurulum öncesinde: Kliplerinizi Galeriye kaydedin ve Ayarlar > Yedekle (JSON) ile iş geçmişinizi ve özel altyazı stillerini dışa aktarın.\n" +
                                "• Standart JSON yedeği güvenlik gereği API anahtarlarını İÇERMEZ.\n" +
                                "• İsterseniz Ayarlar > Şifreli Anahtar Kasası (PBKDF2 + AES-256-GCM) ile en az 10 karakterli kendi parolanızla şifrelenmiş yedek alabilirsiniz.\n" +
                                "• Kalıcı dağıtım sertifikası (RAVNEX_KEYSTORE_*) ayarlandıktan sonra gelecek tüm güncellemeler veri kayıpsız doğrudan üstüne kurulur.",
                            color = RavnexColors.TextPrimary,
                            fontSize = 12.sp
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}
