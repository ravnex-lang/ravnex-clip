package com.ravnex.clip.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun AnalysisInfoPanel(
    detectedContentTypeLabel: String?,
    webcamDetected: Boolean,
    webcamConfidence: Float,
    contentConfidence: Float,
    analysisEngine: String?,
    asdBackendUsed: String?,
    analysisEvidenceSummary: String?,
    detectedSpeakerCount: Int,
    hasAnalysis: Boolean,
    manualRoiActive: Boolean = false,
    onOpenManualRoiPicker: (() -> Unit)? = null
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SectionCard(
            title = "Gerçek Analiz Bilgileri",
            subtitle = "Video yükleme ve otomatik analiz tamamlandıktan sonra pipeline tarafından ölçülen gerçek veriler. Sahte güvence yok."
        ) {
            if (!hasAnalysis) {
                Text(
                    text = "Henüz analiz yapılmadı. Bir video seçip otomatik modda üretim başlattıktan sonra bu panel doldurulur.",
                    color = RavnexColors.TextSecondary,
                    fontSize = 12.sp
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("İçerik Türü", color = RavnexColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.width(110.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = detectedContentTypeLabel ?: "Belirlenemedi",
                        color = RavnexColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Webcam", color = RavnexColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.width(110.dp))
                    Spacer(Modifier.width(8.dp))
                    val camText = when {
                        manualRoiActive -> "Manuel ROI Aktif ✓"
                        webcamDetected -> "Algılandı"
                        else -> "Algılanamadı"
                    }
                    val camColor = if (webcamDetected || manualRoiActive) RavnexColors.Success else RavnexColors.Warning
                    Text(text = camText, color = camColor, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    if (webcamDetected && !manualRoiActive && webcamConfidence > 0f) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "(güven: ${"%.2f".format(webcamConfidence.coerceIn(0f, 1f))})",
                            color = RavnexColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }
                if (onOpenManualRoiPicker != null) {
                    Spacer(Modifier.height(6.dp))
                    androidx.compose.material3.OutlinedButton(
                        onClick = onOpenManualRoiPicker,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (manualRoiActive) "Manuel Webcam / Oyun ROI Düzenle"
                            else "Webcam Algılanamadıysa Manuel ROI İşaretle",
                            fontSize = 11.sp,
                            color = RavnexColors.Accent
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Konuşmacı Sayısı", color = RavnexColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.width(110.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = detectedSpeakerCount.toString() + " kişi",
                        color = RavnexColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Analiz Motoru", color = RavnexColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.width(110.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = analysisEngine ?: "Yerel analiz motoru",
                        color = RavnexColors.TextPrimary,
                        fontSize = 12.sp
                    )
                }
                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Aktif Konuşmacı Modeli", color = RavnexColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.width(110.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = asdBackendUsed ?: "Henüz yüklenmedi / kullanılmadı",
                        color = RavnexColors.TextPrimary,
                        fontSize = 12.sp
                    )
                }
                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("İçerik Güveni", color = RavnexColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.width(110.dp))
                    Spacer(Modifier.width(8.dp))
                    val confText = if (contentConfidence > 0f) "${"%.2f".format(contentConfidence.coerceIn(0f, 1f))}" else "—"
                    Text(
                        text = confText,
                        color = RavnexColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "(0.00–1.00 arası gerçek sınıflandırma skoru, yüzde değil)",
                        color = RavnexColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Kanıt / Ölçüm Özeti", color = RavnexColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.width(110.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = analysisEvidenceSummary?.take(220).orEmpty().ifEmpty { "Yok" },
                        color = RavnexColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        SectionCard(
            title = "Nasıl Yorumlanır",
            subtitle = "Tüm değerler gerçek kaynak videodan ölçülmüştür. Hiçbir değer tahmini veya sahte değildir."
        ) {
            Column(
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "• Webcam 'Algılanamadı' ise oyun görüntüsü tam ekran işlenir; akıllı kadraj otomatik tek-kare (FIT/FACE_TRACK) düzenine döner.",
                    color = RavnexColors.TextSecondary,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "• İçerik Güveni 0.55'in altında ise sınıflandırma düşük güvenlidir; manuel içerik türü seçimi önerilir.",
                    color = RavnexColors.TextSecondary,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "• Aktif Konuşmacı Modeli yalnızca gerçek yüksek hızlı (~25 Hz) çok-yüzlü çekimlerde çalışan pencere sayısını bildirir; tek kişili veya seyrek kareli çekimlerde yerel AV eşleme kullanılır.",
                    color = RavnexColors.TextSecondary,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "• Klip kartındaki 'Yüz Kapsama' metriği, algılanan yüz kutusunun planlanan kadraj içinde kalma oranıdır; tek başına konuşmacı veya estetik kalite garantisi değildir.",
                    color = RavnexColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
        }
    }
}