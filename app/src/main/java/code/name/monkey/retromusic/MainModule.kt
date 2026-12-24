package code.name.monkey.retromusic

import androidx.room.Room
import code.name.monkey.retromusic.auto.AutoMusicProvider
import code.name.monkey.retromusic.cast.RetroWebServer
import code.name.monkey.retromusic.db.MIGRATION_23_24
import code.name.monkey.retromusic.db.MIGRATION_24_25
import code.name.monkey.retromusic.wrapped.WrappedRepository
import code.name.monkey.retromusic.wrapped.LocalListeningRecorder
import code.name.monkey.retromusic.wrapped.WrappedViewModel
import code.name.monkey.retromusic.db.RetroDatabase
import code.name.monkey.retromusic.fragments.LibraryViewModel
import code.name.monkey.retromusic.fragments.albums.AlbumDetailsViewModel
import code.name.monkey.retromusic.fragments.artists.ArtistDetailsViewModel
import code.name.monkey.retromusic.fragments.genres.GenreDetailsViewModel
import code.name.monkey.retromusic.fragments.playlists.PlaylistDetailsViewModel
import code.name.monkey.retromusic.model.Genre
import code.name.monkey.retromusic.network.provideDefaultCache
import code.name.monkey.retromusic.network.provideOkHttp
import code.name.monkey.retromusic.repository.*
import code.name.monkey.retromusic.streaming.*
import code.name.monkey.retromusic.streaming.account.GmsCoreCompanion
import code.name.monkey.retromusic.streaming.account.StreamingFavoriteWorkScheduler
import code.name.monkey.retromusic.streaming.downloads.StreamingDownloadsRepository
import code.name.monkey.retromusic.streaming.downloads.StreamingLocalFavoriteBridge
import code.name.monkey.retromusic.streaming.lyrics.LrcLibStreamingLyricsRepository
import code.name.monkey.retromusic.streaming.lyrics.OfflineStreamingLyricsRepository
import code.name.monkey.retromusic.streaming.lyrics.StreamingLocalLyricsRepository
import code.name.monkey.retromusic.streaming.lyrics.StreamingLyricsRepository
import code.name.monkey.retromusic.streaming.lyrics.StreamingLyricsViewModel
import code.name.monkey.retromusic.streaming.lyrics.YouTubeStreamingLyricsRepository
import code.name.monkey.retromusic.metadata.*
import code.name.monkey.retromusic.util.PreferenceUtil
import java.io.File
import code.name.monkey.retromusic.streaming.StreamingRepository
import code.name.monkey.retromusic.streaming.StreamingViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.viewmodel.dsl.viewModel
import org.koin.dsl.bind
import org.koin.dsl.module

val networkModule = module {
    viewModel { LastFmSettingsViewModel(get()) }

    factory {
        provideDefaultCache()
    }
    factory {
        provideOkHttp(get(), get())
    }
    single<LastFmKeyAccess> { LastFmKeyStore(androidContext()) }
    single { MetadataHttp(userAgent = "RetroYT/${BuildConfig.VERSION_NAME} (https://github.com/DR4G4NS/RetroYT)") }
    single { MusicMetadataRepository(get(), get(), File(androidContext().cacheDir, "music-metadata-v1"),
        networkAllowed = { PreferenceUtil.isAllowedToDownloadMetadata(androidContext()) }) }
}

private val roomModule = module {

    single {
        Room.databaseBuilder(androidContext(), RetroDatabase::class.java, "playlist.db")
            .addMigrations(MIGRATION_23_24, MIGRATION_24_25)
            .build()
    }

    factory {
        get<RetroDatabase>().playlistDao()
    }

    factory {
        get<RetroDatabase>().playCountDao()
    }

    factory { get<RetroDatabase>().historyDao() }
    single { get<RetroDatabase>().listeningDao() }
    single { WrappedRepository(get(), get(), get()) }
    factory { LocalListeningRecorder(get()) }

    single {
        RealRoomRepository(get(), get(), get())
    } bind RoomRepository::class
}
private val autoModule = module {
    single {
        AutoMusicProvider(
            androidContext(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get()
        )
    }
}
private val mainModule = module {
    single {
        androidContext().contentResolver
    }
    single {
        RetroWebServer(get())
    }
}
private val dataModule = module {
    single { code.name.monkey.retromusic.streaming.jam.JamRepository(androidContext()) }
    single { StreamingSettings(androidContext()) }
    single { RetroEqualizer(androidContext()) }
    single { StreamingPlaybackCache(androidContext()) }
    single { StreamingFavoriteWorkScheduler(androidContext(), get()) }
    single { StreamingLibraryRepository(File(androidContext().filesDir, "streaming-library-v1.json"),
        get<GmsCoreCompanion>(), get<StreamingFavoriteWorkScheduler>(),
        listeningDao = get(), automaticFavoriteSync = { get<StreamingSettings>().automaticFavoriteSync.value }) }
    single { StreamingDownloadsRepository(androidContext(), get(), get()) }
    single { StreamingLocalFavoriteBridge(androidContext(), get(), get()) }
    single<StreamingLocalLyricsRepository> { OfflineStreamingLyricsRepository(androidContext(), get()) }
    single { GmsCoreCompanion(androidContext(), get<StreamingFavoriteWorkScheduler>()) }
    single<StreamingLyricsRepository> {
        YouTubeStreamingLyricsRepository(LrcLibStreamingLyricsRepository(), get<GmsCoreCompanion>()::lyrics)
    }
    single<StreamingRepository> { StreamingRepositoryFactory.create(androidContext(), get()) }
    single {
        RealRepository(
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get<StreamingLocalFavoriteBridge>(),
        )
    } bind Repository::class

    single {
        RealSongRepository(get())
    } bind SongRepository::class

    single {
        RealGenreRepository(get(), get())
    } bind GenreRepository::class

    single {
        RealAlbumRepository(get())
    } bind AlbumRepository::class

    single {
        RealArtistRepository(get(), get())
    } bind ArtistRepository::class

    single {
        RealPlaylistRepository(get())
    } bind PlaylistRepository::class

    single {
        RealTopPlayedRepository(get(), get(), get(), get())
    } bind TopPlayedRepository::class

    single {
        RealLastAddedRepository(
            get(),
            get(),
            get()
        )
    } bind LastAddedRepository::class

    single {
        RealSearchRepository(
            get(),
            get(),
            get(),
            get(),
            get()
        )
    }
    single {
        RealLocalDataRepository(get())
    } bind LocalDataRepository::class
}

private val viewModules = module {
    viewModel { WrappedViewModel(get()) }
    viewModel { StreamingViewModel(get(), get(), get()) }
    viewModel { StreamingLyricsViewModel(get(), get()) }
    viewModel { StreamingSessionViewModel(androidContext(), get()) }
    viewModel { code.name.monkey.retromusic.streaming.StreamingFavoritesViewModel(get()) }
    viewModel { code.name.monkey.retromusic.streaming.jam.JamDiscoveryViewModel(androidContext()) }
    viewModel { code.name.monkey.retromusic.streaming.jam.JamSearchViewModel(get()) }

    viewModel {
        LibraryViewModel(get())
    }

    viewModel { (albumId: Long) ->
        AlbumDetailsViewModel(
            get(),
            albumId
        )
    }

    viewModel { (artistId: Long?, artistName: String?) ->
        ArtistDetailsViewModel(
            get(),
            artistId,
            artistName
        )
    }

    viewModel { (playlistId: Long) ->
        PlaylistDetailsViewModel(
            get(),
            playlistId
        )
    }

    viewModel { (genre: Genre) ->
        GenreDetailsViewModel(
            get(),
            genre
        )
    }
}

val appModules = listOf(mainModule, dataModule, autoModule, viewModules, networkModule, roomModule)
