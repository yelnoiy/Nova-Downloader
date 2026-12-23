package com.nova.downloader.adapters

import com.nova.downloader.analyzer.PageFetcher
import com.nova.downloader.core.PlatformAdapter
import com.nova.downloader.engine.CookieFile
import com.nova.downloader.engine.YtDlp
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.ElementsIntoSet
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AdaptersModule {
    @Provides @Singleton @ElementsIntoSet
    fun images(f: PageFetcher): Set<PlatformAdapter> = setOf(
        PixivAdapter(f), DeviantArtAdapter(f), ArtStationAdapter(f), PinterestAdapter(f), InstagramImageAdapter(f), RedditAdapter(f), TumblrAdapter(f), FlickrAdapter(f), ImgurAdapter(f)
    )

    @Provides @Singleton @ElementsIntoSet
    fun videos(yt: YtDlp, cookies: CookieFile): Set<PlatformAdapter> = VideoSiteAdapter.all(yt, cookies).toSet()
}
