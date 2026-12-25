package com.nova.downloader.adapters

import com.nova.downloader.analyzer.PageFetcher
import com.nova.downloader.analyzer.PageSniffer
import com.nova.downloader.core.PlatformAdapter
import com.nova.downloader.core.Section
import com.nova.downloader.engine.CookieFile
import com.nova.downloader.engine.InfoCache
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
    @Provides @Singleton fun instagram(f: PageFetcher, s: PageSniffer) = InstagramReader(f, s)

    @Provides @Singleton @ElementsIntoSet
    fun images(f: PageFetcher, ig: InstagramReader): Set<PlatformAdapter> = setOf(
        PixivAdapter(f), DeviantArtAdapter(f), ArtStationAdapter(f), PinterestAdapter(f), InstagramAdapter(ig, Section.IMAGE), RedditAdapter(f), TumblrAdapter(f), FlickrAdapter(f), ImgurAdapter(f)
    )

    @Provides @Singleton @ElementsIntoSet
    fun videos(yt: YtDlp, cookies: CookieFile, infos: InfoCache, f: PageFetcher, ig: InstagramReader): Set<PlatformAdapter> = VideoSiteAdapter.all(yt, cookies, infos, f, ig).toSet()
}
