# RetroYT privacy and external services

This document describes the code in this fork. RetroYT is maintained in [DR4G4NS/RetroYT](https://github.com/DR4G4NS/RetroYT); privacy questions can be raised there without posting credentials, account identifiers or private media. The project does not operate a metadata proxy or analytics backend.

## Local data

Library information, playlists, favorites, listening history, settings and downloaded files are stored on the device. Media permissions allow local browsing/playback and the selected editing operations. Downloads are published to shared storage and may be accessible to other apps with the applicable permissions. App backups can include ordinary settings/playlists and user images; choose their destination with care.

## Optional metadata

MusicBrainz receives artist/album search terms, the app User-Agent and the network information ordinarily exposed by HTTP, such as IP address. Cover Art Archive and its Internet Archive storage receive selected cover identifiers and artwork requests. Deezer receives artist searches for the existing artist-image feature. Metadata/artwork may be cached locally. The Images download policy controls the new metadata lookups; no Last.fm request is sent without a personal API key.

If you configure Last.fm BYOK, Last.fm receives your API key and requested artist/album names. It is not a password or Last.fm account login. The key is encrypted on the device using Android Keystore, is excluded from app backups/exports and is removable in Settings → Images. Removal stops Last.fm requests and use of cached Last.fm results. Public metadata cache entries can remain until cache eviction or Android's Clear cache action; clearing app data removes the stored key and app-local data. It does not delete music in shared storage.

## Streaming, lyrics and connected accounts

Existing streaming searches, media playback, recommendations, artwork and downloads contact YouTube/YouTube Music and associated media hosts through NewPipe. These providers receive requested identifiers/searches and ordinary network information. LRCLIB can receive track, artist, album and duration queries for lyrics. The optional ReVanced GmsCore bridge accesses a selected account with consent for playlists, lyrics, recommendations and explicit favorite changes. Passwords remain with that provider; account tokens are retained in memory and the provider-owned cache. The selected account name is stored privately outside backups. Disconnecting does not delete playlists already imported or the account from the device. See [account details](CUENTAS_STREAMING.md).

Wi-Fi Jam can share the selected participant profile, queue and playback state with peers on the local network while a session is active. Cast in the normal variant contacts Google Cast devices/services. The normal build includes Google SDKs governed by their own terms; the fdroid flavor omits these integrations.

External services have their own privacy, data licenses and usage conditions. A public API or a software license does not grant ownership of service data or media. There is no claim that external requests are anonymous. Provider behavior and app functionality can change; update this document when the corresponding code changes.
