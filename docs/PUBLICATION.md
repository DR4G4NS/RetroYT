# Publishing this fork on GitHub

RetroYT is an independent GPL fork. Preserve upstream copyrights, the GPL license, third-party texts/notices and the distinction between original and modified versions. Distribute binaries with access to their corresponding source and build instructions. The original player's support, store entries and identity are not this fork's distribution channels.

This change supplies a separate app ID, launcher/splash/notification artwork, repository/support links, accurate feature descriptions, an optional personal Last.fm key and a resolved dependency license inventory. Screenshots and previews with unverified third-party artwork and bundled contributor portrait files are removed from the current tree; original schematic preview vectors and generic credit icons replace them. Their historical existence is not erased; this PR does not rewrite Git history. Future screenshots should use original, public-domain or appropriately licensed demo media.

The launcher, splash and monochrome vectors have since been restored to the earlier Retro Music Player icon at the user's request. Their provenance is recorded in [ASSET_ATTRIBUTION.md](ASSET_ATTRIBUTION.md).

The app still includes its existing YouTube extraction, streaming/download code and GmsCore compatibility metadata. This change does not establish permission from YouTube or rights holders, nor determine whether those mechanisms constitute prohibited circumvention. Removing a shared metadata key and adding GPL notices cannot guarantee immunity from a legitimate copyright, trademark or circumvention complaint. Do not market unauthorized downloads, affiliation with providers or Premium entitlements. Review [GitHub's DMCA policy](https://docs.github.com/en/site-policy/content-removal-policies/dmca-takedown-policy) and applicable provider terms for the intended distribution/use.

Never upload signing files, API secrets, account tokens, personal backups or device logs. The removed inherited Last.fm key remains in old commits; it is a client API identifier, and this PR does not claim to revoke it. If a real private credential is found in history, its owner must revoke it before any history-cleanup plan.

The release runtime dependencies are documented in [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md). The included Google SDKs have proprietary service or SDK terms. Dependency license declarations and notices do not themselves certify every legal aspect of a binary distribution or authorize media use.
