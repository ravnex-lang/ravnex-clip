package com.ravnex.clip.ui

import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.ravnex.clip.R
import com.ravnex.clip.ai.AIOrchestrator
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.ai.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Accounts screen: per-provider API key entry, REAL connection test (live /models call), model list, removal. */
class AccountsFragment : Fragment() {

    private lateinit var keys: ApiKeyStore
    private lateinit var orchestrator: AIOrchestrator

    private val instructions = mapOf(
        Provider.GEMINI to "aistudio.google.com adresinden API anahtarı alın",
        Provider.GROQ to "console.groq.com adresinden API anahtarı alın",
        Provider.OPENAI to "platform.openai.com adresinden API anahtarı alın",
        Provider.DEEPSEEK to "platform.deepseek.com adresinden API anahtarı alın",
        Provider.NVIDIA to "build.nvidia.com adresinden API anahtarı alın",
        Provider.OPENROUTER to "openrouter.ai/keys adresinden API anahtarı alın (ücretsiz modeller)",
        Provider.MISTRAL to "console.mistral.ai adresinden API anahtarı alın",
        Provider.MOONSHOT to "platform.moonshot.ai adresinden API anahtarı alın",
    )

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        keys = ApiKeyStore(ctx)
        orchestrator = AIOrchestrator(keys)
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        root.addView(TextView(ctx).apply {
            text = getString(R.string.accounts_title); textSize = 22f
            setTextColor(ctx.getColor(R.color.text_primary)); setPadding(0, 0, 0, 24)
        })
        Provider.values().forEach { root.addView(card(it)) }
        return ScrollView(ctx).apply { setBackgroundColor(ctx.getColor(R.color.background_dark)); addView(root) }
    }

    private fun card(p: Provider): View {
        val ctx = requireContext()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24)
            setBackgroundColor(ctx.getColor(R.color.surface_dark))
            layoutParams = LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 24 }
        }
        val status = TextView(ctx).apply { textSize = 12f }
        fun setStatus(textRes: String, color: Int) { status.text = textRes; status.setTextColor(ctx.getColor(color)) }
        if (keys.get(p) != null) setStatus("Anahtar kayıtlı — test edilmedi", R.color.warning_yellow)
        else setStatus(getString(R.string.account_disconnected), R.color.text_hint)

        card.addView(TextView(ctx).apply { text = p.displayName; textSize = 16f; setTextColor(ctx.getColor(R.color.text_primary)) })
        card.addView(status)
        card.addView(TextView(ctx).apply {
            text = instructions[p] ?: ""; textSize = 12f
            setTextColor(ctx.getColor(R.color.text_secondary)); setPadding(0, 8, 0, 8)
        })
        val input = EditText(ctx).apply {
            hint = "API Anahtarı"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(keys.get(p) ?: ""); setTextColor(ctx.getColor(R.color.text_primary))
            setHintTextColor(ctx.getColor(R.color.text_hint))
        }
        card.addView(input)
        val models = TextView(ctx).apply { textSize = 11f; setTextColor(ctx.getColor(R.color.text_secondary)) }

        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 12, 0, 0) }
        row.addView(Button(ctx).apply {
            text = getString(R.string.btn_save)
            setOnClickListener {
                val k = input.text.toString().trim()
                if (k.isEmpty()) { toast("Önce API anahtarı girin"); return@setOnClickListener }
                keys.set(p, k); setStatus("Anahtar kayıtlı — test edilmedi", R.color.warning_yellow)
                toast("Kaydedildi. Bağlantıyı test edin.")
            }
        })
        row.addView(Button(ctx).apply {
            text = getString(R.string.account_test)
            setOnClickListener {
                val k = input.text.toString().trim()
                if (k.isEmpty()) { toast("Önce API anahtarı girin"); return@setOnClickListener }
                isEnabled = false; setStatus(getString(R.string.account_testing), R.color.text_secondary)
                viewLifecycleOwner.lifecycleScope.launch {
                    // Live call to the provider's model listing endpoint; no simulated success.
                    val result = withContext(Dispatchers.IO) { runCatching { orchestrator.test(p, k) } }
                    isEnabled = true
                    result.onSuccess { list ->
                        if (list.isNotEmpty()) {
                            setStatus("${getString(R.string.account_connected)} — ${list.size} model", R.color.success_green)
                            models.text = getString(R.string.account_models) + ": " + list.take(15).joinToString(", ")
                        } else {
                            setStatus("Bağlantı kuruldu ancak kullanılabilir model yok", R.color.error_red); models.text = ""
                        }
                    }.onFailure { e ->
                        setStatus("Bağlantı başarısız: ${e.message ?: e.javaClass.simpleName}", R.color.error_red); models.text = ""
                    }
                }
            }
        })
        row.addView(Button(ctx).apply {
            text = getString(R.string.account_remove)
            setOnClickListener {
                keys.remove(p); input.setText(""); models.text = ""
                setStatus(getString(R.string.account_disconnected), R.color.text_hint); toast("Bağlantı kaldırıldı")
            }
        })
        card.addView(row); card.addView(models)
        return card
    }

    private fun toast(msg: String) = Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
}

/** Host activity so the Java MainActivity can open the accounts screen with a plain Intent. */
class AccountsActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().replace(android.R.id.content, AccountsFragment()).commit()
        }
    }
}
