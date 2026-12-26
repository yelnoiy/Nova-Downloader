package com.nova.downloader.engine

import android.content.Context
import androidx.room.Room
import com.nova.downloader.database.DownloadDao
import com.nova.downloader.database.NovaDatabase
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class EngineModule {
    @Binds abstract fun ytDlp(x: AndroidYtDlp): YtDlp
    @Binds abstract fun ffmpeg(x: AndroidYtDlp): FfmpegTool
    @Binds abstract fun converter(x: FfmpegConverter): Converter
    @Binds abstract fun publisher(x: AndroidPublisher): Publisher
    @Binds abstract fun launcher(x: WorkLauncher): QueueLauncher
    @Binds abstract fun connectivity(x: AndroidConnectivity): Connectivity
    @Binds abstract fun events(x: Notices): DownloadEvents

    companion object {
        @Provides @Singleton fun database(@ApplicationContext c: Context): NovaDatabase = Room.databaseBuilder(c, NovaDatabase::class.java, "nova.db").build()
        @Provides fun dao(db: NovaDatabase): DownloadDao = db.downloads()
        @Provides @Singleton fun dirs(@ApplicationContext c: Context) = WorkDirs(c.getExternalFilesDir(null) ?: c.filesDir)
    }
}
