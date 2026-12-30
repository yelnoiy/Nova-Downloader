package com.nova.downloader

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.nova.downloader.core.SettingsRepository
import com.nova.downloader.core.Urls
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Paylaş menüsündeki "Toplu listeye ekle": bağlantıyı kaydeder ve kullanıcıyı bulunduğu uygulamada bırakır. */
@AndroidEntryPoint
class AddToBulkActivity : ComponentActivity() {
    @Inject lateinit var bulk: BulkList
    @Inject lateinit var settings: SettingsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val urls = Urls.extractAll(intent.getStringExtra(Intent.EXTRA_TEXT))
        if (openPlaylist(urls)) return
        lifecycleScope.launch {
            val word = if (urls.isEmpty()) Word("Paylaşılan metinde bağlantı yok.", true) else if (bulk.add(urls) == 0) if (bulk.items.value.size >= BulkList.LIMIT) Word("Zembil: toplu liste dolu", true) else Word("Zembil: bu bağlantı zaten listede") else Word("Zembil: toplu listede ${bulk.items.value.size} bağlantı var")
            if (word.problem || settings.settings.first().popups) Toast.makeText(applicationContext, word.text, Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
