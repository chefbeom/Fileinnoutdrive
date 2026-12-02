export const STORAGE_KEY_PREFIX = "fileinnout-media-photos-v1";
export const COMPLETION_THRESHOLD_PERCENT = 92;

export const DEFAULT_MEDIA_PHOTO_PREFERENCES = {
  mediaSourceMode: "manual", // 'manual' (지정한 파일/폴더만 표시) | 'all' (저장소 모든 동영상 자동 표시)
  photoSourceMode: "manual", // 'manual' (지정한 파일/폴더만 표시) | 'all' (저장소 모든 사진 자동 표시)
  defaultPlaybackRate: 1.0,
  enableContinueWatching: true,
  autoPlayNext: true,
  autoLoadSubtitles: true,
  mediaGridDensity: "normal", // 'compact' | 'normal' | 'large' | 'xlarge'
  mediaViewMode: "card", // 'card' | 'list'
  mediaShowThumbnails: true,
  mediaThumbAspect: "video", // 'video' (16:9) | 'classic' (4:3) | 'square' (1:1) | 'poster' (3:4)
  photoGridDensity: "normal", // 'compact' | 'normal' | 'large' | 'xlarge'
  photoThumbAspect: "square", // 'square' (1:1) | 'classic' (4:3) | 'video' (16:9) | 'poster' (3:4)
  photoThumbFit: "cover", // 'cover' | 'contain'
  photoDateBasis: "capture",
  slideshowIntervalSec: 5,
  hideSensitiveExifOnShare: true,
};

export const SUBTITLE_EXTENSIONS = new Set(["srt", "vtt"]);

export const extractBaseFileName = (fileName = "") => {
  const normalized = String(fileName || "").trim();
  const lastDot = normalized.lastIndexOf(".");
  if (lastDot <= 0) {
    return normalized;
  }
  return normalized.slice(0, lastDot);
};

export const formatDurationClock = (secondsInput) => {
  const totalSeconds = Math.max(0, Math.floor(Number(secondsInput) || 0));
  if (!totalSeconds) {
    return "00:00";
  }

  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const seconds = totalSeconds % 60;

  const pad = (val) => String(val).padStart(2, "0");
  if (hours > 0) {
    return `${hours}:${pad(minutes)}:${pad(seconds)}`;
  }
  return `${pad(minutes)}:${pad(seconds)}`;
};

export const formatDurationKorean = (secondsInput) => {
  const totalSeconds = Math.max(0, Math.floor(Number(secondsInput) || 0));
  if (!totalSeconds) {
    return "0초";
  }

  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const seconds = totalSeconds % 60;

  if (hours > 0) {
    return minutes > 0 ? `${hours}시간 ${minutes}분` : `${hours}시간`;
  }
  if (minutes > 0) {
    return seconds > 0 ? `${minutes}분 ${seconds}초` : `${minutes}분`;
  }
  return `${seconds}초`;
};

export const classifyResolutionLabel = (width, height) => {
  const maxDim = Math.max(Number(width) || 0, Number(height) || 0);
  const minDim = Math.min(Number(width) || 0, Number(height) || 0);
  if (maxDim >= 3840 || minDim >= 2160) return "4K";
  if (maxDim >= 2560 || minDim >= 1440) return "QHD";
  if (maxDim >= 1920 || minDim >= 1080) return "FHD";
  if (maxDim >= 1280 || minDim >= 720) return "HD";
  if (maxDim > 0) return "SD";
  return "";
};

export const convertSrtToVtt = (srtText = "") => {
  const normalized = String(srtText || "")
    .replace(/\r\n/g, "\n")
    .replace(/\r/g, "\n")
    .trim();

  const body = normalized.replace(/(\d{2}:\d{2}:\d{2}),(\d{3})/g, "$1.$2");

  return `WEBVTT\n\n${body}\n`;
};

export const inferCaptureDateFromFilename = (fileName = "") => {
  const text = String(fileName || "");
  const match =
    /(20\d{2})[-_.]?(0[1-9]|1[0-2])[-_.]?(0[1-9]|[12]\d|3[01])(?:[-_.\s]?([01]\d|2[0-3])[-_.:]?([0-5]\d)(?:[-_.:]?([0-5]\d))?)?/.exec(
      text
    );
  if (!match) {
    return null;
  }

  const [, year, month, day, hour = "12", minute = "00", second = "00"] = match;
  const isoCandidate = `${year}-${month}-${day}T${hour}:${minute}:${second}`;
  const parsed = new Date(isoCandidate);
  return Number.isNaN(parsed.getTime()) ? null : parsed.toISOString();
};

export const isLikelyScreenshotOrGraphic = (file) => {
  const name = String(file?.name || file?.fileOriginName || "").toLowerCase();
  const ext = String(file?.extension || file?.fileFormat || "").toLowerCase();
  if (["svg", "gif", "bmp", "ico"].includes(ext)) {
    return true;
  }
  return (
    name.includes("screenshot") ||
    name.includes("스크린샷") ||
    name.includes("화면 캡처") ||
    name.includes("캡처") ||
    name.startsWith("scr_") ||
    name.startsWith("capture")
  );
};

export const createEmptySeriesOverrides = () => ({
  manualSeries: [],
  cannotLink: [],
  autoClassifyEnabled: true,
});

export const MEDIA_AREA_GROUPING_MODES = new Set(["children-as-series", "children-plus-similarity"]);

export const normalizeMediaLibraryArea = (entry) => {
  if (!entry || typeof entry !== "object") return null;
  const folderId = String(entry.folderId ?? entry.id ?? "").trim();
  if (!folderId) return null;
  const groupingMode = MEDIA_AREA_GROUPING_MODES.has(entry.groupingMode) ? entry.groupingMode : "children-as-series";
  return {
    folderId,
    name: String(entry.name || "").trim(),
    pathLabel: String(entry.pathLabel || "").trim(),
    groupingMode,
    addedAt: entry.addedAt ? String(entry.addedAt) : new Date().toISOString(),
  };
};

export const createEmptyPersistedState = () => ({
  watchHistoryById: {},
  videoMetaById: {},
  photoMetaById: {},
  mediaIncludedFileIds: [],
  mediaIncludedFolderIds: [],
  mediaExcludedFileIds: [],
  mediaExcludedFolderIds: [],
  removedMediaSeries: [],
  mediaLibraryAreas: [],
  photoIncludedFileIds: [],
  photoIncludedFolderIds: [],
  photoExcludedFileIds: [],
  photoExcludedFolderIds: [],
  mediaFavoriteIds: [],
  mediaFavoriteSeriesIds: [],
  photoFavoriteIds: [],
  photoFavoriteAlbumIds: [],
  mediaCollections: [],
  photoAlbums: [],
  seriesOverrides: createEmptySeriesOverrides(),
  preferences: { ...DEFAULT_MEDIA_PHOTO_PREFERENCES },
});

export const DEFAULT_VAULT_MEDIA_PHOTO_PREFERENCES = {
  ...DEFAULT_MEDIA_PHOTO_PREFERENCES,
  mediaSourceMode: "all",
  photoSourceMode: "all",
};

export const createEmptyVaultPersistedState = () => ({
  ...createEmptyPersistedState(),
  preferences: { ...DEFAULT_VAULT_MEDIA_PHOTO_PREFERENCES },
});
