import Foundation
import Photos
import UIKit

/// Streams iOS Photo Library albums, paginated thumbnails, full-res Photos/Videos, and Live Photo `.MOV` pairs directly via PhotoKit.
public final class PhotoLibraryService: @unchecked Sendable {
    public static let shared = PhotoLibraryService()

    private let imageManager = PHImageManager.default()
    private let resourceManager = PHAssetResourceManager.default()
    private let isoFormatter: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f
    }()

    public init() {}

    public func authorizationStatus() -> PHAuthorizationStatus {
        PHPhotoLibrary.authorizationStatus(for: .readWrite)
    }

    public func requestAuthorization() async -> PHAuthorizationStatus {
        await withCheckedContinuation { continuation in
            PHPhotoLibrary.requestAuthorization(for: .readWrite) { status in
                continuation.resume(returning: status)
            }
        }
    }

    public func listAlbums() -> [AlbumDTO] {
        let status = authorizationStatus()
        guard status == .authorized || status == .limited else {
            return []
        }

        var results: [AlbumDTO] = []

        // Curated Smart Albums matching Apple Photos
        let smartSpecs: [(PHAssetCollectionSubtype, String, String)] = [
            (.smartAlbumUserLibrary, "Recents", "recents"),
            (.smartAlbumFavorites, "Favorites", "favorites"),
            (.smartAlbumLivePhotos, "Live Photos", "livePhotos"),
            (.smartAlbumVideos, "Videos", "videos"),
            (.smartAlbumScreenshots, "Screenshots", "screenshots"),
            (.smartAlbumSelfPortraits, "Selfies", "selfies"),
        ]

        for (subtype, fallbackTitle, tag) in smartSpecs {
            let collections = PHAssetCollection.fetchAssetCollections(with: .smartAlbum, subtype: subtype, options: nil)
            collections.enumerateObjects { collection, _, _ in
                let fetchOpts = PHFetchOptions()
                fetchOpts.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
                let assets = PHAsset.fetchAssets(in: collection, options: fetchOpts)
                if assets.count > 0 || tag == "recents" {
                    results.append(
                        AlbumDTO(
                            id: collection.localIdentifier,
                            title: collection.localizedTitle ?? fallbackTitle,
                            count: assets.count,
                            coverAssetId: assets.firstObject?.localIdentifier,
                            subtype: tag
                        )
                    )
                }
            }
        }

        // User-created albums
        let userAlbums = PHAssetCollection.fetchAssetCollections(with: .album, subtype: .albumRegular, options: nil)
        userAlbums.enumerateObjects { collection, _, _ in
            let fetchOpts = PHFetchOptions()
            fetchOpts.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
            let assets = PHAsset.fetchAssets(in: collection, options: fetchOpts)
            guard assets.count > 0 else { return }
            results.append(
                AlbumDTO(
                    id: collection.localIdentifier,
                    title: collection.localizedTitle ?? "Album",
                    count: assets.count,
                    coverAssetId: assets.firstObject?.localIdentifier,
                    subtype: "user"
                )
            )
        }

        return results
    }

    public func fetchAssets(albumId: String, offset: Int, limit: Int) -> AssetsPageResponse {
        let collections = PHAssetCollection.fetchAssetCollections(withLocalIdentifiers: [albumId], options: nil)
        let fetchOpts = PHFetchOptions()
        fetchOpts.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]

        let fetched: PHFetchResult<PHAsset>
        if let collection = collections.firstObject {
            fetched = PHAsset.fetchAssets(in: collection, options: fetchOpts)
        } else {
            fetched = PHAsset.fetchAssets(with: fetchOpts)
        }

        let total = fetched.count
        let clampedOffset = max(0, min(offset, total))
        let clampedLimit = max(1, min(limit, 120))
        let upper = min(total, clampedOffset + clampedLimit)

        var items: [PhotoAssetDTO] = []
        items.reserveCapacity(max(0, upper - clampedOffset))

        for index in clampedOffset..<upper {
            let asset = fetched.object(at: index)
            let resources = PHAssetResource.assetResources(for: asset)
            let primary = resources.first(where: { $0.type == .photo || $0.type == .video || $0.type == .fullSizePhoto || $0.type == .fullSizeVideo })
                ?? resources.first
            let filename = primary?.originalFilename ?? (asset.mediaType == .video ? "video.mov" : "photo.heic")
            let fileSize = (primary?.value(forKey: "fileSize") as? NSNumber)?.int64Value ?? 0
            let created = asset.creationDate.map { isoFormatter.string(from: $0) } ?? isoFormatter.string(from: Date())
            let hasLive = asset.mediaSubtypes.contains(.photoLive)
                && resources.contains(where: { $0.type == .pairedVideo || $0.type == .fullSizePairedVideo })

            items.append(
                PhotoAssetDTO(
                    id: asset.localIdentifier,
                    filename: filename,
                    mediaType: asset.mediaType == .video ? "video" : "photo",
                    width: asset.pixelWidth,
                    height: asset.pixelHeight,
                    duration: asset.duration,
                    createdAt: created,
                    isFavorite: asset.isFavorite,
                    hasLivePhoto: hasLive,
                    fileSize: fileSize
                )
            )
        }

        return AssetsPageResponse(
            albumId: albumId,
            total: total,
            offset: clampedOffset,
            limit: clampedLimit,
            assets: items
        )
    }

    public func renderThumbnailJPEG(assetId: String, targetSize: CGFloat = 360) async -> Data? {
        let fetched = PHAsset.fetchAssets(withLocalIdentifiers: [assetId], options: nil)
        guard let asset = fetched.firstObject else { return nil }

        let options = PHImageRequestOptions()
        options.deliveryMode = .highQualityFormat
        options.resizeMode = .fast
        options.isNetworkAccessAllowed = true
        options.isSynchronous = false

        let pixelSize = CGSize(width: targetSize, height: targetSize)
        return await withCheckedContinuation { continuation in
            var resumed = false
            imageManager.requestImage(
                for: asset,
                targetSize: pixelSize,
                contentMode: .aspectFill,
                options: options
            ) { image, info in
                if resumed { return }
                let degraded = (info?[PHImageResultIsDegradedKey] as? Bool) ?? false
                if degraded { return }
                resumed = true
                let data = image?.jpegData(compressionQuality: 0.78)
                continuation.resume(returning: data)
            }
        }
    }

    public struct ResourceMeta {
        public let resource: PHAssetResource
        public let filename: String
        public let mimeType: String
        public let fileSize: Int64
    }

    public func resolveResource(assetId: String, component: String) -> ResourceMeta? {
        let fetched = PHAsset.fetchAssets(withLocalIdentifiers: [assetId], options: nil)
        guard let asset = fetched.firstObject else { return nil }
        let resources = PHAssetResource.assetResources(for: asset)

        let chosen: PHAssetResource?
        if component == "pairedVideo" {
            chosen = resources.first(where: { $0.type == .fullSizePairedVideo })
                ?? resources.first(where: { $0.type == .pairedVideo })
        } else {
            chosen = resources.first(where: { $0.type == .fullSizePhoto || $0.type == .fullSizeVideo })
                ?? resources.first(where: { $0.type == .photo || $0.type == .video })
                ?? resources.first
        }

        guard let resource = chosen else { return nil }
        let fileSize = (resource.value(forKey: "fileSize") as? NSNumber)?.int64Value ?? 0
        let ext = (resource.originalFilename as NSString).pathExtension.lowercased()
        let mime: String
        switch ext {
        case "heic": mime = "image/heic"
        case "heif": mime = "image/heif"
        case "jpg", "jpeg": mime = "image/jpeg"
        case "png": mime = "image/png"
        case "mov": mime = "video/quicktime"
        case "mp4", "m4v": mime = "video/mp4"
        default: mime = component == "pairedVideo" ? "video/quicktime" : "application/octet-stream"
        }

        return ResourceMeta(
            resource: resource,
            filename: resource.originalFilename,
            mimeType: mime,
            fileSize: fileSize
        )
    }

    /// Streams raw asset resource bytes incrementally via callback so large 4K videos never spike RAM.
    public func streamResource(
        _ meta: ResourceMeta,
        onChunk: @escaping (Data) -> Void,
        onComplete: @escaping (Error?) -> Void
    ) {
        let opts = PHAssetResourceRequestOptions()
        opts.isNetworkAccessAllowed = true
        resourceManager.requestData(
            for: meta.resource,
            options: opts,
            dataReceivedHandler: onChunk,
            completionHandler: onComplete
        )
    }
}
