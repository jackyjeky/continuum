import { useCallback, useEffect, useMemo, useState } from "react";
import { AnimatePresence, motion } from "framer-motion";
import {
  Check,
  Download,
  Film,
  Heart,
  Image as ImageIcon,
  Play,
  RefreshCw,
  Smartphone,
  Sparkles,
  X,
} from "lucide-react";
import type {
  AlbumDTO,
  ConnectedDeviceStatus,
  PhotoAssetDTO,
} from "../types/continuum";
import { continuumApi, formatBytes } from "../lib/tauriBridge";

interface PhotosViewProps {
  connectedDevice: ConnectedDeviceStatus | null;
  serverPort: number;
  localProxyToken: string;
}

type MediaFilter = "all" | "photo" | "live" | "video";

export function PhotosView({
  connectedDevice,
  serverPort,
  localProxyToken,
}: PhotosViewProps) {
  const [albums, setAlbums] = useState<AlbumDTO[]>([]);
  const [selectedAlbumId, setSelectedAlbumId] = useState<string>("");
  const [assets, setAssets] = useState<PhotoAssetDTO[]>([]);
  const [totalAssets, setTotalAssets] = useState(0);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [filter, setFilter] = useState<MediaFilter>("all");
  const [selectMode, setSelectMode] = useState(false);
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [lightboxAsset, setLightboxAsset] = useState<PhotoAssetDTO | null>(null);
  const [playingLive, setPlayingLive] = useState(false);
  const [downloadingIds, setDownloadingIds] = useState<Set<string>>(new Set());
  const [notice, setNotice] = useState<string | null>(null);

  const mediaLive = Boolean(connectedDevice?.mediaServerActive && connectedDevice?.mediaPort);

  const proxyUrl = useCallback(
    (assetId: string, kind: "thumbnail" | "original", component = "primary") => {
      const encoded = encodeURIComponent(assetId);
      const token = encodeURIComponent(localProxyToken);
      if (kind === "thumbnail") {
        return `http://127.0.0.1:${serverPort}/api/v1/proxy/ios/thumbnail/${encoded}?size=420&token=${token}`;
      }
      return `http://127.0.0.1:${serverPort}/api/v1/proxy/ios/original/${encoded}?component=${component}&token=${token}`;
    },
    [serverPort, localProxyToken]
  );

  const loadAlbums = useCallback(async () => {
    if (!mediaLive) return;
    setLoading(true);
    setError(null);
    try {
      const resp = await continuumApi.getIosAlbums();
      setAlbums(resp.albums);
      if (resp.albums.length > 0 && !selectedAlbumId) {
        setSelectedAlbumId(resp.albums[0].id);
      }
    } catch (e) {
      setError(String(e));
    } finally {
      setLoading(false);
    }
  }, [mediaLive, selectedAlbumId]);

  const loadAssets = useCallback(
    async (albumId: string, append = false) => {
      if (!mediaLive || !albumId) return;
      setLoading(true);
      setError(null);
      try {
        const offset = append ? assets.length : 0;
        const page = await continuumApi.getIosAssets(albumId, offset, 60);
        setTotalAssets(page.total);
        setAssets((prev) => (append ? [...prev, ...page.assets] : page.assets));
      } catch (e) {
        setError(String(e));
      } finally {
        setLoading(false);
      }
    },
    [mediaLive, assets.length]
  );

  useEffect(() => {
    if (mediaLive) {
      void loadAlbums();
    } else {
      setAlbums([]);
      setAssets([]);
    }
  }, [mediaLive, loadAlbums]);

  useEffect(() => {
    if (mediaLive && selectedAlbumId) {
      void loadAssets(selectedAlbumId, false);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [mediaLive, selectedAlbumId]);

  const filteredAssets = useMemo(() => {
    return assets.filter((a) => {
      if (filter === "photo") return a.mediaType === "photo";
      if (filter === "live") return a.hasLivePhoto;
      if (filter === "video") return a.mediaType === "video";
      return true;
    });
  }, [assets, filter]);

  const toggleSelect = (id: string) => {
    setSelectedIds((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  };

  const handleDownloadOne = async (asset: PhotoAssetDTO, includeLive: boolean) => {
    setDownloadingIds((prev) => new Set(prev).add(asset.id));
    try {
      const res = await continuumApi.downloadIosAsset(asset, includeLive);
      setNotice(
        res.savedPaths.length === 2
          ? `Saved Live Photo bundle (${asset.filename} + .MOV)`
          : `Saved ${asset.filename}`
      );
      setTimeout(() => setNotice(null), 3000);
    } catch (e) {
      setError(String(e));
    } finally {
      setDownloadingIds((prev) => {
        const next = new Set(prev);
        next.delete(asset.id);
        return next;
      });
    }
  };

  const handleBatchDownload = async () => {
    const items = assets.filter((a) => selectedIds.has(a.id));
    if (items.length === 0) return;
    setNotice(`Downloading ${items.length} items…`);
    try {
      await continuumApi.downloadIosAssetsBatch(items, true);
      setNotice(`Saved ${items.length} items to Downloads`);
      setSelectedIds(new Set());
      setSelectMode(false);
    } catch (e) {
      setError(String(e));
    }
    setTimeout(() => setNotice(null), 3200);
  };

  return (
    <div className="space-y-5">
      <header className="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h2 className="font-display text-[30px] font-bold tracking-tight">Photos</h2>
          <p className="text-[14px] text-[var(--continuum-text-secondary)] mt-0.5">
            Direct PhotoKit stream over LAN — Photos, Videos &amp; Live Photos (no iCloud)
          </p>
        </div>

        <div className="flex items-center gap-2">
          {notice && (
            <span className="px-3 py-1.5 rounded-full text-[12px] font-medium bg-[#34C759]/12 dark:bg-[#30D158]/20 text-[#248A3D] dark:text-[#30D158]">
              {notice}
            </span>
          )}
          {mediaLive && (
            <>
              <button
                type="button"
                onClick={() => {
                  setSelectMode((v) => !v);
                  setSelectedIds(new Set());
                }}
                className="px-3.5 py-1.5 rounded-xl text-[13px] font-medium hairline-border bg-[var(--continuum-card)] hover:bg-[var(--continuum-surface-muted)] cursor-pointer"
              >
                {selectMode ? "Done" : "Select"}
              </button>
              {selectMode && selectedIds.size > 0 && (
                <button
                  type="button"
                  onClick={handleBatchDownload}
                  className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-xl text-[13px] font-medium bg-[#007AFF] dark:bg-[#0A84FF] text-white cursor-pointer"
                >
                  <Download className="w-3.5 h-3.5" />
                  Save {selectedIds.size}
                </button>
              )}
              <button
                type="button"
                onClick={() => void loadAlbums()}
                className="p-2 rounded-xl hairline-border bg-[var(--continuum-card)] hover:bg-[var(--continuum-surface-muted)] cursor-pointer"
                title="Refresh albums"
              >
                <RefreshCw className={`w-4 h-4 ${loading ? "animate-spin" : ""}`} />
              </button>
            </>
          )}
        </div>
      </header>

      {!mediaLive ? (
        <section className="apple-card rounded-3xl p-10 text-center flex flex-col items-center">
          <div className="w-16 h-16 rounded-2xl bg-[#007AFF]/10 dark:bg-[#0A84FF]/18 flex items-center justify-center text-[#007AFF] dark:text-[#0A84FF] mb-4">
            <Smartphone className="w-8 h-8" strokeWidth={1.6} />
          </div>
          <h3 className="font-display text-[20px] font-semibold">
            Open Continuum on your iPhone
          </h3>
          <p className="text-[13px] text-[var(--continuum-text-secondary)] max-w-md mt-2 leading-relaxed">
            Due to iOS sandbox rules, direct Photo Library streaming runs while Continuum is open in the foreground on your iPhone. Grant Photo Library access once, and every album—including <strong>Videos</strong> and <strong>Live Photos</strong>—appears here instantly without iCloud.
          </p>
          <div className="mt-5 flex flex-wrap justify-center gap-2 text-[11px] font-medium text-[var(--continuum-text-secondary)]">
            <span className="px-3 py-1 rounded-full hairline-border bg-[var(--continuum-surface-muted)]">
              No 2,000-photo limit
            </span>
            <span className="px-3 py-1 rounded-full hairline-border bg-[var(--continuum-surface-muted)]">
              Full .HEIC + .MOV Live Photos
            </span>
            <span className="px-3 py-1 rounded-full hairline-border bg-[var(--continuum-surface-muted)]">
              Zero cloud uploads
            </span>
          </div>
        </section>
      ) : (
        <>
          {/* Album Pills + Segmented Filter */}
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex items-center gap-2 overflow-x-auto pb-1">
              {albums.map((album) => {
                const active = album.id === selectedAlbumId;
                return (
                  <button
                    key={album.id}
                    type="button"
                    onClick={() => setSelectedAlbumId(album.id)}
                    className={`shrink-0 px-3.5 py-1.5 rounded-full text-[13px] font-medium transition cursor-pointer ${
                      active
                        ? "bg-[#007AFF] dark:bg-[#0A84FF] text-white shadow-sm"
                        : "hairline-border bg-[var(--continuum-card)] text-[var(--continuum-text)] hover:bg-[var(--continuum-surface-muted)]"
                    }`}
                  >
                    {album.title}{" "}
                    <span className={`tabular-nums text-[11px] ${active ? "text-white/80" : "text-[var(--continuum-text-secondary)]"}`}>
                      {album.count}
                    </span>
                  </button>
                );
              })}
            </div>

            <div className="inline-flex p-0.5 rounded-xl bg-[var(--continuum-surface-muted)] hairline-border">
              {(
                [
                  ["all", "All"],
                  ["photo", "Photos"],
                  ["live", "Live"],
                  ["video", "Videos"],
                ] as const
              ).map(([id, label]) => (
                <button
                  key={id}
                  type="button"
                  onClick={() => setFilter(id)}
                  className={`px-3 py-1 rounded-[9px] text-[12px] font-medium transition cursor-pointer ${
                    filter === id
                      ? "bg-[var(--continuum-card)] text-[var(--continuum-text)] shadow-sm"
                      : "text-[var(--continuum-text-secondary)] hover:text-[var(--continuum-text)]"
                  }`}
                >
                  {label}
                </button>
              ))}
            </div>
          </div>

          {error && (
            <div className="rounded-2xl px-4 py-3 text-[13px] bg-[#FF3B30]/10 text-[#FF3B30] dark:text-[#FF453A] hairline-border">
              {error}
            </div>
          )}

          {/* Thumbnail Grid */}
          {filteredAssets.length === 0 && !loading ? (
            <div className="apple-card rounded-3xl p-10 text-center text-[13px] text-[var(--continuum-text-secondary)]">
              <ImageIcon className="w-7 h-7 mx-auto mb-2 opacity-40" />
              No matching media in this album.
            </div>
          ) : (
            <div className="grid grid-cols-3 sm:grid-cols-4 md:grid-cols-5 lg:grid-cols-6 gap-2.5">
              {filteredAssets.map((asset) => {
                const isSelected = selectedIds.has(asset.id);
                return (
                  <button
                    key={asset.id}
                    type="button"
                    onClick={() => {
                      if (selectMode) toggleSelect(asset.id);
                      else {
                        setPlayingLive(false);
                        setLightboxAsset(asset);
                      }
                    }}
                    className={`group relative aspect-square rounded-2xl overflow-hidden bg-[var(--continuum-surface-muted)] hairline-border cursor-pointer focus:outline-none focus:ring-2 focus:ring-[#007AFF] ${
                      isSelected ? "ring-2 ring-[#007AFF] dark:ring-[#0A84FF]" : ""
                    }`}
                  >
                    <img
                      src={proxyUrl(asset.id, "thumbnail")}
                      alt={asset.filename}
                      loading="lazy"
                      className="w-full h-full object-cover transition-transform duration-300 group-hover:scale-[1.03]"
                    />
                    {/* Badges */}
                    <div className="absolute top-1.5 left-1.5 flex items-center gap-1">
                      {asset.hasLivePhoto && (
                        <span className="inline-flex items-center gap-0.5 px-1.5 py-0.5 rounded-full bg-black/55 backdrop-blur-md text-white text-[9px] font-semibold tracking-wider">
                          <Sparkles className="w-2.5 h-2.5" />
                          LIVE
                        </span>
                      )}
                    </div>
                    {asset.isFavorite && (
                      <Heart className="absolute top-1.5 right-1.5 w-3.5 h-3.5 text-white fill-white drop-shadow" />
                    )}
                    {asset.mediaType === "video" && (
                      <span className="absolute bottom-1.5 right-1.5 inline-flex items-center gap-1 px-1.5 py-0.5 rounded-md bg-black/60 backdrop-blur-md text-white text-[10px] font-medium tabular-nums">
                        <Film className="w-2.5 h-2.5" />
                        {Math.floor(asset.duration / 60)}:
                        {String(Math.floor(asset.duration % 60)).padStart(2, "0")}
                      </span>
                    )}
                    {selectMode && (
                      <span
                        className={`absolute bottom-1.5 left-1.5 w-5 h-5 rounded-full flex items-center justify-center ring-2 ring-white ${
                          isSelected ? "bg-[#007AFF]" : "bg-black/40"
                        }`}
                      >
                        {isSelected && <Check className="w-3 h-3 text-white" strokeWidth={3} />}
                      </span>
                    )}
                  </button>
                );
              })}
            </div>
          )}

          {assets.length < totalAssets && (
            <div className="text-center pt-2">
              <button
                type="button"
                onClick={() => void loadAssets(selectedAlbumId, true)}
                disabled={loading}
                className="px-5 py-2 rounded-xl text-[13px] font-medium hairline-border bg-[var(--continuum-card)] hover:bg-[var(--continuum-surface-muted)] cursor-pointer disabled:opacity-50"
              >
                Load More ({assets.length} / {totalAssets})
              </button>
            </div>
          )}
        </>
      )}

      {/* Lightbox Modal */}
      <AnimatePresence>
        {lightboxAsset && (
          <motion.div
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            exit={{ opacity: 0 }}
            className="fixed inset-0 z-50 flex items-center justify-center p-6 bg-black/75 backdrop-blur-xl"
            onClick={() => setLightboxAsset(null)}
          >
            <motion.div
              initial={{ scale: 0.94, opacity: 0 }}
              animate={{ scale: 1, opacity: 1 }}
              exit={{ scale: 0.95, opacity: 0 }}
              transition={{ type: "spring", stiffness: 360, damping: 32 }}
              className="relative max-w-4xl w-full rounded-3xl overflow-hidden bg-[#1C1C1E] text-white border border-white/15 shadow-2xl"
              onClick={(e) => e.stopPropagation()}
            >
              <div className="flex items-center justify-between px-5 py-3.5 border-b border-white/10">
                <div className="min-w-0">
                  <div className="text-[14px] font-semibold truncate">{lightboxAsset.filename}</div>
                  <div className="text-[11px] text-white/60 tabular-nums">
                    {lightboxAsset.width} × {lightboxAsset.height} · {formatBytes(lightboxAsset.fileSize)}
                    {lightboxAsset.hasLivePhoto ? " · Live Photo (.HEIC + .MOV)" : ""}
                  </div>
                </div>
                <button
                  type="button"
                  onClick={() => setLightboxAsset(null)}
                  className="p-1.5 rounded-full hover:bg-white/10 cursor-pointer"
                >
                  <X className="w-4 h-4" />
                </button>
              </div>

              <div className="relative bg-black flex items-center justify-center min-h-[380px] max-h-[68vh]">
                {lightboxAsset.mediaType === "video" || (lightboxAsset.hasLivePhoto && playingLive) ? (
                  <video
                    src={proxyUrl(
                      lightboxAsset.id,
                      "original",
                      lightboxAsset.hasLivePhoto ? "pairedVideo" : "primary"
                    )}
                    controls
                    autoPlay
                    loop={lightboxAsset.hasLivePhoto}
                    className="max-h-[68vh] w-auto object-contain"
                  />
                ) : (
                  <img
                    src={proxyUrl(lightboxAsset.id, "original", "primary")}
                    alt={lightboxAsset.filename}
                    className="max-h-[68vh] w-auto object-contain"
                  />
                )}
              </div>

              <div className="flex flex-wrap items-center justify-between gap-3 px-5 py-3.5 border-t border-white/10">
                <div>
                  {lightboxAsset.hasLivePhoto && (
                    <button
                      type="button"
                      onClick={() => setPlayingLive((v) => !v)}
                      className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-xl text-[12px] font-medium bg-white/12 hover:bg-white/20 cursor-pointer"
                    >
                      <Play className="w-3.5 h-3.5" />
                      {playingLive ? "Show Still Frame" : "Play Live Photo"}
                    </button>
                  )}
                </div>

                <div className="flex items-center gap-2">
                  <button
                    type="button"
                    disabled={downloadingIds.has(lightboxAsset.id)}
                    onClick={() => void handleDownloadOne(lightboxAsset, false)}
                    className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-xl text-[12px] font-medium bg-white/12 hover:bg-white/20 cursor-pointer disabled:opacity-50"
                  >
                    <Download className="w-3.5 h-3.5" />
                    Save Original
                  </button>
                  {lightboxAsset.hasLivePhoto && (
                    <button
                      type="button"
                      disabled={downloadingIds.has(lightboxAsset.id)}
                      onClick={() => void handleDownloadOne(lightboxAsset, true)}
                      className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-xl text-[12px] font-medium bg-[#0A84FF] hover:opacity-90 cursor-pointer disabled:opacity-50"
                    >
                      <Sparkles className="w-3.5 h-3.5" />
                      Save Live Photo Bundle
                    </button>
                  )}
                </div>
              </div>
            </motion.div>
          </motion.div>
        )}
      </AnimatePresence>
    </div>
  );
}
