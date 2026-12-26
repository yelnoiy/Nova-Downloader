package com.nova.downloader

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.nova.downloader.core.Urls
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Paylaş menüsündeki "Toplu listeye ekle": bağlantıyı kaydeder ve kullanıcıyı bulunduğu uygulamada bırakır. */
@AndroidEntryPoint
class AddToBulkActivity : ComponentActivity() {
    @Inject lateinit var bulk: BulkList

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val urls = Urls.extractAll(intent.getStringExtra(Intent.EXTRA_TEXT))
        if (openPlaylist(urls)) return
        lifecycleScope.launch {
            val text = if (urls.isEmpty()) "Paylaşılan metinde bağlantı yok." else if (bulk.add(urls) == 0) if (bulk.items.value.size >= BulkList.LIMIT) "Zembil: toplu liste dolu" else "Zembil: bu bağlantı zaten listede" else "Zembil: toplu listede ${bulk.items.value.size} bağlantı var"
            Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
