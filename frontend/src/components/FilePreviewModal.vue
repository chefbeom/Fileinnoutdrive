<script setup>
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useFileStore } from "@/stores/useFileStore.js";
import { useMediaPhotoStore } from "@/stores/useMediaPhotoStore.js";
import { downloadFileAsset, fetchFileVersions, restoreFileVersion } from "@/api/filesApi.js";
import { isEncryptedVaultFile, refreshEncryptedStreamUrl, resolveFilePlaybackUrl } from "@/utils/fileMediaUrl.js";
import { ModalBackHistoryManager, safeExitFullscreen, safePauseMedia } from "@/utils/modalBackHistory.js";
import {
  buildRotatedImageStyle,
  buildRotatedVideoStyle,
  exitDocumentFullscreen,
  getFullscreenElement,
  nextRotationDeg,
  requestElementFullscreen,
  tryUnlockScreenOrientation,
} from "@/utils/fullscreenRotation.js";
import { resumeThumbnailQueue, suspendThumbnailQueue } from "@/utils/fileThumbnailCache.js";
import { formatBytes } from "@/utils/formatBytes.js";
import { formatDate } from "@/utils/formatDate.js";

const props = defineProps({
  file: {
    type: Object,
    default: null,
  },
  files: {
    type: Array,
    default: () => [],
  },
  allowDownloadLinkShare: {
    type: Boolean,
    default: false,
  },
});

const emit = defineEmits(["close", "share-download-link", "select-file"]);

const canShareDownloadLink = computed(() => {
  const f = props.file;
  if (!props.allowDownloadLinkShare || !f || Boolean(f.lockedFile) || isEncryptedVaultFile(f)) {
    return false;
  }
  const isFolder = f.nodeType === "FOLDER" || f.type === "folder";
  const isVault = Boolean(f.isVaultSpace || String(f.spaceType || "").toUpperCase() === "VAULT");
  const isTrash = Boolean(f.isTrash || f.trashed);
  return !isFolder && !f.sharedWithMe && !isTrash && !f.hiddenFolder && !isVault;
});
const fileStore = useFileStore();
const mediaPhotoStore = useMediaPhotoStore();

const previewPlayerShellRef = ref(null);
const previewImageShellRef = ref(null);
const videoPreviewRef = ref(null);
const audioPreviewRef = ref(null);
const isVideoPlaying = ref(false);
const videoCurrentTime = ref(0);
const videoDuration = ref(0);
const isVideoMuted = ref(false);
const videoVolume = ref(1.0);
const lastPreviewNonZeroVolume = ref(1.0);
const isPreviewVolumeOpen = ref(false);
const isPreviewVolumeDragging = ref(false);
const videoPlaybackRate = ref(1.0);
const isVideoScrubbing = ref(false);
const videoScrubTime = ref(0);
const videoBufferedPercent = ref(0);
const isVideoFullscreen = ref(false);
const isImageFullscreen = ref(false);
const isIosNativeVideoFullscreen = ref(false);
const isFullscreenControlsVisible = ref(true);
const mediaRotationDeg = ref(0);
const previewVideoRotationStyle = computed(() =>
  isIosNativeVideoFullscreen.value ? {} : buildRotatedVideoStyle(mediaRotationDeg.value)
);
const previewImageRotationStyle = computed(() => buildRotatedImageStyle(mediaRotationDeg.value));
const isStageOverlayVisible = ref(false);
const isControlsTouchActive = ref(false);
const isControlsHovered = ref(false);
const isControlsSelectFocused = ref(false);
const FULLSCREEN_CONTROLS_HIDE_MS = 3000;
let previewFullscreenHideTimer = null;
let previewStageOverlayTimer = null;
let lastPreviewTouchTs = 0;
let hasVideoScrubChanged = false;
const videoSpeedOptions = [0.5, 0.75, 1.0, 1.25, 1.5, 2.0];
let isVideoPrioritySuspended = false;
let videoPriorityReleaseTimer = null;

const releaseVideoThumbnailPriority = () => {
  if (videoPriorityReleaseTimer) {
    clearTimeout(videoPriorityReleaseTimer);
    videoPriorityReleaseTimer = null;
  }
  if (isVideoPrioritySuspended) {
    isVideoPrioritySuspended = false;
    resumeThumbnailQueue();
  }
};

const holdVideoThumbnailPriority = () => {
  releaseVideoThumbnailPriority();
  isVideoPrioritySuspended = true;
  suspendThumbnailQueue();
  videoPriorityReleaseTimer = setTimeout(() => {
    releaseVideoThumbnailPriority();
  }, 1500);
};

const onBeforeCloseTeardown = () => {
  releaseVideoThumbnailPriority();
  safeExitFullscreen();
  if (videoPreviewRef.value) {
    safePauseMedia(videoPreviewRef.value);
  }
  if (audioPreviewRef.value) {
    safePauseMedia(audioPreviewRef.value);
  }
};

const historyManager = new ModalBackHistoryManager({
  modalId: "file-preview",
  onBeforeClose: onBeforeCloseTeardown,
  onClose: () => {
    emit("close");
  },
});

const handleClose = () => {
  historyManager.requestClose();
};

const navigableFiles = computed(() => {
  const list = (props.files || []).filter(
    (item) => item && item.id != null && item.type !== "folder" && item.nodeType !== "FOLDER" && !item.lockedFile
  );
  if (!props.file || props.file.id == null) {
    return list;
  }
  const hasCurrent = list.some((item) => String(item.id) === String(props.file.id));
  return hasCurrent ? list : [props.file, ...list];
});

const currentIndex = computed(() => {
  if (!props.file || props.file.id == null) return -1;
  return navigableFiles.value.findIndex((item) => String(item.id) === String(props.file.id));
});

const hasPrevFile = computed(() => currentIndex.value > 0);
const hasNextFile = computed(() => currentIndex.value >= 0 && currentIndex.value < navigableFiles.value.length - 1);

const selectFileAtIndex = (index) => {
  const target = navigableFiles.value[index];
  if (!target) return;
  if (videoPreviewRef.value) safePauseMedia(videoPreviewRef.value);
  if (audioPreviewRef.value) safePauseMedia(audioPreviewRef.value);
  emit("select-file", target);
};

const goPrevFile = () => {
  if (hasPrevFile.value) {
    selectFileAtIndex(currentIndex.value - 1);
  }
};

const goNextFile = () => {
  if (hasNextFile.value) {
    selectFileAtIndex(currentIndex.value + 1);
  }
};

const handleOpenInMediaTheater = () => {
  if (!props.file || isLockedFile.value) return;
  const target = props.file;
  const isVault = Boolean(target.isVaultSpace || String(target.spaceType || "").toUpperCase() === "VAULT");
  const videoItems = navigableFiles.value.filter((item) => {
    const ext = String(item?.extension || item?.fileFormat || "").toLowerCase();
    const ct = String(item?.contentType || item?.raw?.contentType || "").toLowerCase();
    return String(item.id) === String(target.id) || ct.startsWith("video/") || VIDEO_EXTENSIONS.has(ext);
  });
  onBeforeCloseTeardown();
  historyManager.handoffTo("media-theater", target.id);
  emit("close");
  mediaPhotoStore.openTheater(target, {
    playlistIds: videoItems.map((item) => String(item.id)),
    vaultScope: isVault,
    file: target,
    files: videoItems,
  });
};

const handleOpenInPhotoLightbox = () => {
  if (!props.file || isLockedFile.value) return;
  const target = props.file;
  const isVault = Boolean(target.isVaultSpace || String(target.spaceType || "").toUpperCase() === "VAULT");
  const imageItems = navigableFiles.value.filter((item) => {
    const ext = String(item?.extension || item?.fileFormat || "").toLowerCase();
    const ct = String(item?.contentType || item?.raw?.contentType || "").toLowerCase();
    return String(item.id) === String(target.id) || ct.startsWith("image/") || IMAGE_EXTENSIONS.has(ext);
  });
  onBeforeCloseTeardown();
  historyManager.handoffTo("photo-lightbox", target.id);
  emit("close");
  mediaPhotoStore.openPhotoLightbox(target, {
    poolIds: imageItems.map((item) => String(item.id)),
    vaultScope: isVault,
    file: target,
    files: imageItems,
  });
};
const textPreview = ref(null);
const textPreviewError = ref("");
const isTextPreviewLoading = ref(false);
const isDownloading = ref(false);
const fileVersions = ref([]);
const fileVersionsError = ref("");
const isFileVersionsLoading = ref(false);
const restoringVersionId = ref(null);

const IMAGE_EXTENSIONS = new Set([
  "jpg",
  "jpeg",
  "png",
  "gif",
  "svg",
  "webp",
  "bmp",
  "heic",
  "avif",
  "apng",
  "jfif",
  "tif",
  "tiff",
]);
const VIDEO_EXTENSIONS = new Set(["mp4", "webm", "mov", "mkv", "avi", "wmv", "m4v", "mpeg", "mpg", "ogv", "3gp"]);
const AUDIO_EXTENSIONS = new Set(["mp3", "wav", "aac", "flac", "ogg", "m4a"]);
const PDF_EXTENSIONS = new Set(["pdf"]);
const TEXT_EXTENSIONS = new Set([
  "txt",
  "md",
  "csv",
  "log",
  "json",
  "xml",
  "html",
  "htm",
  "css",
  "js",
  "ts",
  "java",
  "py",
  "sql",
  "yml",
  "yaml",
  "properties",
  "sh",
  "bat",
]);

const extension = computed(() => String(props.file?.extension || props.file?.fileFormat || "").toLowerCase());
const contentType = computed(() => String(props.file?.contentType || props.file?.raw?.contentType || "").toLowerCase());

const previewKind = computed(() => {
  if (contentType.value.startsWith("image/") || IMAGE_EXTENSIONS.has(extension.value)) return "image";
  if (contentType.value.startsWith("video/") || VIDEO_EXTENSIONS.has(extension.value)) return "video";
  if (AUDIO_EXTENSIONS.has(extension.value)) return "audio";
  if (PDF_EXTENSIONS.has(extension.value)) return "pdf";
  if (TEXT_EXTENSIONS.has(extension.value)) return "text";
  return "none";
});

const refreshedPreviewUrl = ref("");
const lockedPreviewUrl = ref("");
const hasRetriedStreamToken = ref(false);
const isMediaLoading = ref(false);
const mediaLoadError = ref("");
const mediaRetryCount = ref(0);
const isEncryptedFile = computed(() => isEncryptedVaultFile(props.file));
const previewUrl = computed(
  () => refreshedPreviewUrl.value || lockedPreviewUrl.value || resolveFilePlaybackUrl(props.file)
);
const previewMediaKey = computed(() => `${props.file?.id ?? ""}:${mediaRetryCount.value}:${refreshedPreviewUrl.value}`);
const isLockedFile = computed(() => Boolean(props.file?.lockedFile));
const canDownload = computed(() =>
  Boolean(!isLockedFile.value && (previewUrl.value || (props.file?.sharedWithMe && props.file?.downloadable)))
);
const canManageVersions = computed(() =>
  Boolean(
    props.file?.id &&
    props.file?.type !== "folder" &&
    !props.file?.sharedWithMe &&
    !isLockedFile.value &&
    !isEncryptedFile.value
  )
);

const onMediaReady = () => {
  isMediaLoading.value = false;
  mediaLoadError.value = "";
  const el = videoPreviewRef.value;
  if (el && Number.isFinite(el.duration) && el.duration > 0) {
    videoDuration.value = el.duration;
  }
  releaseVideoThumbnailPriority();
};

const handlePreviewAssetError = async (event) => {
  const mediaErrCode = Number(event?.target?.error?.code || 0);
  if (mediaErrCode === 1) {
    return;
  }
  releaseVideoThumbnailPriority();
  if (isEncryptedFile.value && !hasRetriedStreamToken.value && props.file) {
    hasRetriedStreamToken.value = true;
    try {
      const freshUrl = await refreshEncryptedStreamUrl(props.file);
      if (freshUrl) {
        refreshedPreviewUrl.value = freshUrl;
        mediaLoadError.value = "";
        isMediaLoading.value = true;
        return;
      }
    } catch {
      // Keep existing error state when token refresh fails
    }
  }
  isMediaLoading.value = false;
  mediaLoadError.value =
    previewKind.value === "video"
      ? "영상을 불러오지 못했습니다. 코덱 지원 또는 네트워크 연결을 확인해 주세요."
      : previewKind.value === "image"
        ? "이미지를 불러오지 못했습니다."
        : "미디어를 재생하지 못했습니다.";
};

const videoDisplayedTime = computed(() => (isVideoScrubbing.value ? videoScrubTime.value : videoCurrentTime.value));
const videoProgressPercent = computed(() => {
  if (videoDuration.value <= 0) return 0;
  return Math.max(0, Math.min(100, (videoDisplayedTime.value / videoDuration.value) * 100));
});
const previewDisplayedVolume = computed(() => (isVideoMuted.value ? 0 : videoVolume.value));
const previewVolumeIconClass = computed(() => {
  if (isVideoMuted.value || previewDisplayedVolume.value <= 0) {
    return "fa-solid fa-volume-xmark";
  }
  if (previewDisplayedVolume.value < 0.5) {
    return "fa-solid fa-volume-low";
  }
  return "fa-solid fa-volume-high";
});
const showPreviewCenterAction = computed(() => {
  if (isMediaLoading.value || isVideoScrubbing.value || mediaLoadError.value) {
    return false;
  }
  if (!isVideoPlaying.value) {
    return true;
  }
  return isStageOverlayVisible.value && !isIosNativeVideoFullscreen.value;
});

const formatVideoClock = (seconds) => {
  const total = Math.max(0, Math.floor(Number(seconds || 0)));
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  if (h > 0) {
    return `${h}:${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
  }
  return `${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
};

const onVideoLoadedMetadata = (event) => {
  const el = event?.target || videoPreviewRef.value;
  if (el) {
    el.volume = videoVolume.value;
    el.muted = isVideoMuted.value;
    if (Number.isFinite(el.duration) && el.duration > 0) {
      videoDuration.value = el.duration;
    }
  }
  onMediaReady();
};

const onVideoTimeUpdate = (event) => {
  const el = event?.target || videoPreviewRef.value;
  if (!el) return;
  if (
    isVideoFullscreen.value &&
    !isIosNativeVideoFullscreen.value &&
    !el.paused &&
    !el.ended &&
    !isVideoPlaying.value
  ) {
    isVideoPlaying.value = true;
    schedulePreviewFullscreenHide();
  }
  const raw = Number(el.currentTime || 0);
  if (!isVideoScrubbing.value && !el.seeking && Math.floor(raw) !== Math.floor(videoCurrentTime.value)) {
    videoCurrentTime.value = raw;
  }
  if (Number.isFinite(el.duration) && el.duration > 0 && el.duration !== videoDuration.value) {
    videoDuration.value = el.duration;
  }
};

const onVideoProgress = (event) => {
  const el = event?.target || videoPreviewRef.value;
  if (!el || !el.buffered || el.buffered.length === 0) return;
  const total = Number(el.duration || videoDuration.value || 0);
  if (total <= 0) return;
  try {
    const end = el.buffered.end(el.buffered.length - 1);
    const nextBuffered = Math.max(0, Math.min(100, Math.round((end / total) * 100)));
    if (nextBuffered !== videoBufferedPercent.value) {
      videoBufferedPercent.value = nextBuffered;
    }
  } catch {
    // ignore buffered range error
  }
};

const canAutoHidePreviewControls = () =>
  isVideoFullscreen.value &&
  !isIosNativeVideoFullscreen.value &&
  isVideoPlaying.value &&
  !isVideoScrubbing.value &&
  !isPreviewVolumeDragging.value &&
  !isControlsTouchActive.value &&
  !isControlsHovered.value &&
  !isControlsSelectFocused.value;

const clearPreviewFullscreenHideTimer = () => {
  if (previewFullscreenHideTimer) {
    clearTimeout(previewFullscreenHideTimer);
    previewFullscreenHideTimer = null;
  }
};

const clearPreviewStageOverlayTimer = () => {
  if (previewStageOverlayTimer) {
    clearTimeout(previewStageOverlayTimer);
    previewStageOverlayTimer = null;
  }
};

const hidePreviewStageOverlay = () => {
  clearPreviewStageOverlayTimer();
  isStageOverlayVisible.value = false;
};

const showPreviewStageOverlay = () => {
  isStageOverlayVisible.value = true;
  clearPreviewStageOverlayTimer();
  if (
    isVideoPlaying.value &&
    !isVideoScrubbing.value &&
    !isPreviewVolumeDragging.value &&
    !isControlsTouchActive.value &&
    !isControlsHovered.value &&
    !isControlsSelectFocused.value
  ) {
    previewStageOverlayTimer = setTimeout(() => {
      previewStageOverlayTimer = null;
      if (
        isVideoPlaying.value &&
        !isVideoScrubbing.value &&
        !isPreviewVolumeDragging.value &&
        !isControlsTouchActive.value &&
        !isControlsHovered.value &&
        !isControlsSelectFocused.value
      ) {
        isStageOverlayVisible.value = false;
      }
    }, FULLSCREEN_CONTROLS_HIDE_MS);
  }
};

const schedulePreviewFullscreenHide = () => {
  clearPreviewFullscreenHideTimer();
  if (!canAutoHidePreviewControls()) {
    return;
  }
  previewFullscreenHideTimer = setTimeout(() => {
    previewFullscreenHideTimer = null;
    if (canAutoHidePreviewControls()) {
      isFullscreenControlsVisible.value = false;
      hidePreviewStageOverlay();
    }
  }, FULLSCREEN_CONTROLS_HIDE_MS);
};

const revealPreviewFullscreenControls = () => {
  isFullscreenControlsVisible.value = true;
  schedulePreviewFullscreenHide();
};

const handlePreviewShellPointerMove = (event) => {
  if (!isVideoFullscreen.value || isIosNativeVideoFullscreen.value) return;
  if (event?.pointerType !== "mouse") return;
  revealPreviewFullscreenControls();
};

const onPreviewControlsTouchStart = () => {
  lastPreviewTouchTs = Date.now();
  isControlsTouchActive.value = true;
  clearPreviewFullscreenHideTimer();
  isFullscreenControlsVisible.value = true;
};

const onPreviewControlsTouchEnd = () => {
  lastPreviewTouchTs = Date.now();
  isControlsTouchActive.value = false;
  schedulePreviewFullscreenHide();
};

const onPreviewControlsPointerEnter = (event) => {
  if (event?.pointerType && event.pointerType !== "mouse") return;
  if (Date.now() - lastPreviewTouchTs < 500) return;
  isControlsHovered.value = true;
  clearPreviewFullscreenHideTimer();
  isFullscreenControlsVisible.value = true;
};

const onPreviewControlsPointerLeave = (event) => {
  if (event?.pointerType && event.pointerType !== "mouse") return;
  isControlsHovered.value = false;
  schedulePreviewFullscreenHide();
};

const onPreviewSelectFocus = () => {
  isControlsSelectFocused.value = true;
  clearPreviewFullscreenHideTimer();
  isFullscreenControlsVisible.value = true;
};

const onPreviewSelectBlur = () => {
  isControlsSelectFocused.value = false;
  schedulePreviewFullscreenHide();
};

const commitPreviewScrub = (rawValue) => {
  const maxTime = Number(videoPreviewRef.value?.duration || videoDuration.value || 0);
  const nextTime = Math.max(
    0,
    Math.min(maxTime > 0 ? maxTime : Infinity, Number(rawValue ?? videoScrubTime.value ?? 0))
  );
  isVideoScrubbing.value = false;
  hasVideoScrubChanged = false;
  videoScrubTime.value = nextTime;
  videoCurrentTime.value = nextTime;
  if (videoPreviewRef.value && Math.abs((videoPreviewRef.value.currentTime || 0) - nextTime) > 0.15) {
    videoPreviewRef.value.currentTime = nextTime;
  }
  revealPreviewFullscreenControls();
};

const onVideoScrubStart = () => {
  isVideoScrubbing.value = true;
  hasVideoScrubChanged = false;
  videoScrubTime.value = videoCurrentTime.value;
  clearPreviewFullscreenHideTimer();
  isFullscreenControlsVisible.value = true;
};

const onVideoScrubInput = (event) => {
  isVideoScrubbing.value = true;
  hasVideoScrubChanged = true;
  videoScrubTime.value = Number(event?.target?.value ?? 0);
  clearPreviewFullscreenHideTimer();
  isFullscreenControlsVisible.value = true;
};

const onVideoScrubEnd = (event) => {
  if (!isVideoScrubbing.value) {
    schedulePreviewFullscreenHide();
    return;
  }
  if (hasVideoScrubChanged) {
    commitPreviewScrub(videoScrubTime.value);
    return;
  }
  if (event?.target?.value != null && Math.abs(Number(event.target.value) - videoCurrentTime.value) > 0.25) {
    commitPreviewScrub(event.target.value);
    return;
  }
  isVideoScrubbing.value = false;
  schedulePreviewFullscreenHide();
};

const onVideoScrubCommit = (event) => {
  commitPreviewScrub(event?.target?.value ?? videoScrubTime.value);
};

const togglePreviewPlayPause = () => {
  const el = videoPreviewRef.value;
  if (!el) return;
  if (el.paused) {
    if (typeof el.play === "function") {
      const p = el.play();
      if (p && typeof p.catch === "function") {
        p.catch(() => {
          isVideoPlaying.value = false;
        });
      }
    }
  } else if (typeof el.pause === "function") {
    el.pause();
  }
};

const handlePreviewVideoClick = () => {
  if (isVideoFullscreen.value && !isIosNativeVideoFullscreen.value) {
    if (!isFullscreenControlsVisible.value) {
      revealPreviewFullscreenControls();
      if (isVideoPlaying.value) {
        showPreviewStageOverlay();
      }
    } else if (isVideoPlaying.value) {
      if (!isStageOverlayVisible.value) {
        showPreviewStageOverlay();
        revealPreviewFullscreenControls();
      } else {
        clearPreviewFullscreenHideTimer();
        isFullscreenControlsVisible.value = false;
        hidePreviewStageOverlay();
      }
    } else {
      isFullscreenControlsVisible.value = true;
      clearPreviewFullscreenHideTimer();
    }
    return;
  }

  if (isVideoPlaying.value) {
    if (isStageOverlayVisible.value) {
      hidePreviewStageOverlay();
    } else {
      showPreviewStageOverlay();
    }
  }
};

const handlePreviewCenterPlayPauseClick = () => {
  const wasPlaying = isVideoPlaying.value;
  togglePreviewPlayPause();
  if (!wasPlaying) {
    hidePreviewStageOverlay();
    revealPreviewFullscreenControls();
  } else {
    clearPreviewFullscreenHideTimer();
    isFullscreenControlsVisible.value = true;
  }
};

const seekPreviewBy = (deltaSeconds) => {
  const el = videoPreviewRef.value;
  if (!el) return;
  const maxTime = Number(el.duration || videoDuration.value || 0);
  const nextTime = Math.max(0, Math.min(maxTime || Infinity, (el.currentTime || 0) + deltaSeconds));
  el.currentTime = nextTime;
  videoScrubTime.value = nextTime;
  videoCurrentTime.value = nextTime;
  revealPreviewFullscreenControls();
};

const onPreviewVolumeEnter = (event) => {
  if (event?.pointerType === "touch" || Date.now() - lastPreviewTouchTs < 500) return;
  isPreviewVolumeOpen.value = true;
  clearPreviewFullscreenHideTimer();
};

const onPreviewVolumeLeave = (event) => {
  if (event?.pointerType === "touch") return;
  if (!isPreviewVolumeDragging.value) {
    isPreviewVolumeOpen.value = false;
    schedulePreviewFullscreenHide();
  }
};

const onPreviewVolumeFocusIn = () => {
  isPreviewVolumeOpen.value = true;
  clearPreviewFullscreenHideTimer();
};

const onPreviewVolumeFocusOut = (event) => {
  if (!event?.currentTarget?.contains?.(event?.relatedTarget) && !isPreviewVolumeDragging.value) {
    isPreviewVolumeOpen.value = false;
    schedulePreviewFullscreenHide();
  }
};

const onPreviewVolumeDragStart = () => {
  isPreviewVolumeDragging.value = true;
  isPreviewVolumeOpen.value = true;
  clearPreviewFullscreenHideTimer();
};

const onPreviewVolumeDragEnd = () => {
  isPreviewVolumeDragging.value = false;
  schedulePreviewFullscreenHide();
};

const setPreviewVolume = (rawVal) => {
  const v = Math.max(0, Math.min(1, Number(rawVal ?? 0)));
  videoVolume.value = v;
  const el = videoPreviewRef.value;
  if (v > 0) {
    lastPreviewNonZeroVolume.value = v;
    isVideoMuted.value = false;
    if (el) {
      el.volume = v;
      el.muted = false;
    }
  } else {
    isVideoMuted.value = true;
    if (el) {
      el.volume = 0;
      el.muted = true;
    }
  }
  revealPreviewFullscreenControls();
};

const togglePreviewMute = () => {
  const el = videoPreviewRef.value;
  if (isVideoMuted.value || videoVolume.value <= 0) {
    const restored = lastPreviewNonZeroVolume.value > 0 ? lastPreviewNonZeroVolume.value : 1.0;
    videoVolume.value = restored;
    isVideoMuted.value = false;
    if (el) {
      el.muted = false;
      el.volume = restored;
    }
  } else {
    lastPreviewNonZeroVolume.value = videoVolume.value;
    isVideoMuted.value = true;
    if (el) {
      el.muted = true;
    }
  }
  revealPreviewFullscreenControls();
};

const setPreviewSpeed = (rate) => {
  videoPlaybackRate.value = rate;
  isControlsSelectFocused.value = false;
  if (videoPreviewRef.value) {
    videoPreviewRef.value.playbackRate = rate;
  }
  revealPreviewFullscreenControls();
};

const syncPreviewFullscreen = () => {
  if (typeof document === "undefined") {
    isVideoFullscreen.value = false;
    isImageFullscreen.value = false;
    isIosNativeVideoFullscreen.value = false;
    clearPreviewFullscreenHideTimer();
    hidePreviewStageOverlay();
    isFullscreenControlsVisible.value = true;
    return;
  }
  const fsEl = getFullscreenElement();
  const iosNative = Boolean(videoPreviewRef.value?.webkitDisplayingFullscreen);
  isIosNativeVideoFullscreen.value = iosNative;
  isImageFullscreen.value = Boolean(fsEl && previewImageShellRef.value && fsEl === previewImageShellRef.value);
  isVideoFullscreen.value = Boolean(
    (fsEl && (!previewImageShellRef.value || fsEl !== previewImageShellRef.value)) || iosNative
  );
  tryUnlockScreenOrientation();
  if (isVideoFullscreen.value && !iosNative) {
    revealPreviewFullscreenControls();
  } else {
    clearPreviewFullscreenHideTimer();
    hidePreviewStageOverlay();
    isControlsTouchActive.value = false;
    isControlsHovered.value = false;
    isControlsSelectFocused.value = false;
    isPreviewVolumeDragging.value = false;
    isFullscreenControlsVisible.value = true;
  }
};

const rotatePreviewMedia = () => {
  mediaRotationDeg.value = nextRotationDeg(mediaRotationDeg.value);
  revealPreviewFullscreenControls();
};

const togglePreviewImageFullscreen = () => {
  const shellEl = previewImageShellRef.value;
  if (!shellEl) return;
  if (getFullscreenElement()) {
    void exitDocumentFullscreen().then(() => syncPreviewFullscreen());
    return;
  }
  void requestElementFullscreen(shellEl).then(() => syncPreviewFullscreen());
};

const togglePreviewFullscreen = () => {
  const shellEl = previewPlayerShellRef.value;
  const videoEl = videoPreviewRef.value;
  if (!shellEl && !videoEl) return;
  if (getFullscreenElement()) {
    void exitDocumentFullscreen().then(() => syncPreviewFullscreen());
    return;
  }
  const fullscreenTarget = shellEl || videoEl;
  void requestElementFullscreen(fullscreenTarget, videoEl).then(() => syncPreviewFullscreen());
};

const retryMediaLoad = async () => {
  if (!props.file) return;
  mediaLoadError.value = "";
  isMediaLoading.value = true;
  if (isEncryptedFile.value) {
    hasRetriedStreamToken.value = true;
    try {
      const freshUrl = await refreshEncryptedStreamUrl(props.file);
      if (freshUrl) {
        refreshedPreviewUrl.value = freshUrl;
      }
    } catch {
      // Fall through to key bump retry
    }
  }
  mediaRetryCount.value += 1;
};

const resolveProtectedShareOptions = () => {
  if (!props.file?.sharedWithMe || !props.file?.passwordProtected) {
    return {};
  }
  const sharePassword = window.prompt(
    "\uACF5\uC720 \uBE44\uBC00\uBC88\uD638\uB97C \uC785\uB825\uD574 \uC8FC\uC138\uC694."
  );
  if (sharePassword === null) {
    throw new Error("\uACF5\uC720 \uBE44\uBC00\uBC88\uD638\uAC00 \uD544\uC694\uD569\uB2C8\uB2E4.");
  }
  return { sharePassword };
};
const handleDownload = async () => {
  if (!canDownload.value || isDownloading.value) return;

  try {
    isDownloading.value = true;
    await downloadFileAsset(props.file, "file", resolveProtectedShareOptions());
  } catch (error) {
    window.alert(
      error?.message || "\uD30C\uC77C\uC744 \uB2E4\uC6B4\uB85C\uB4DC\uD558\uC9C0 \uBABB\uD588\uC2B5\uB2C8\uB2E4."
    );
  } finally {
    isDownloading.value = false;
  }
};
const statusChips = computed(() => {
  const chips = [];

  if (props.file?.sharedWithMe) {
    chips.push({ key: "shared-with-me", label: "공유받음", icon: "in", tone: "shared-in" });
  }

  if (props.file?.sharedFile && !props.file?.sharedWithMe) {
    chips.push({ key: "shared-file", label: "공유 중", icon: "out", tone: "shared-out" });
  }

  if (isLockedFile.value) {
    chips.push({ key: "locked", label: "잠금", icon: "lock", tone: "locked" });
  }

  if (isEncryptedFile.value) {
    chips.push({ key: "encrypted", label: "암호화됨", icon: "lock", tone: "encrypted" });
  }

  if (!chips.length) {
    chips.push({ key: "normal", label: "일반", icon: "dot", tone: "normal" });
  }

  return chips;
});

const locationLabel = computed(() => {
  if (!props.file) {
    return "홈";
  }

  if (props.file.sharedWithMe) {
    return "공유 문서함";
  }

  const parentPath =
    props.file.parentId != null ? fileStore.getFolderPath(props.file.parentId).map((folder) => folder.name) : [];

  return ["홈", ...parentPath].join(" / ");
});

let previousBodyOverflow = null;
const lockBodyScroll = () => {
  if (typeof document === "undefined" || previousBodyOverflow !== null) return;
  previousBodyOverflow = document.body.style.overflow || "";
  document.body.style.overflow = "hidden";
};
const unlockBodyScroll = () => {
  if (typeof document === "undefined" || previousBodyOverflow === null) return;
  document.body.style.overflow = previousBodyOverflow;
  previousBodyOverflow = null;
};

let stageTouchStartX = 0;
let stageTouchStartY = 0;
let stageTouchMulti = false;

const onStageTouchStart = (event) => {
  if ((event?.touches?.length || 0) > 1) {
    stageTouchMulti = true;
    return;
  }
  stageTouchMulti = false;
  if (event?.touches?.length === 1) {
    stageTouchStartX = event.touches[0].clientX;
    stageTouchStartY = event.touches[0].clientY;
  }
};

const onStageTouchEnd = (event) => {
  if (stageTouchMulti || navigableFiles.value.length <= 1) {
    if ((event?.touches?.length || 0) === 0) stageTouchMulti = false;
    return;
  }
  if (event?.changedTouches?.length === 1 && previewKind.value !== "pdf" && previewKind.value !== "video") {
    const deltaX = event.changedTouches[0].clientX - stageTouchStartX;
    const deltaY = event.changedTouches[0].clientY - stageTouchStartY;
    if (Math.abs(deltaX) > 52 && Math.abs(deltaX) > Math.abs(deltaY) * 1.4) {
      if (deltaX > 0) {
        goPrevFile();
      } else {
        goNextFile();
      }
    }
  }
};

const handlePreviewKeydown = (event) => {
  if (!props.file) return;
  const tag = String(event.target?.tagName || "").toLowerCase();
  if (tag === "input" || tag === "textarea" || tag === "select") {
    return;
  }
  if (event.key === "Escape") {
    event.preventDefault();
    handleClose();
  } else if (event.key === "ArrowLeft" && hasPrevFile.value) {
    event.preventDefault();
    goPrevFile();
  } else if (event.key === "ArrowRight" && hasNextFile.value) {
    event.preventDefault();
    goNextFile();
  } else if (event.key === "r" || event.key === "R") {
    if (previewKind.value === "video" || previewKind.value === "image") {
      event.preventDefault();
      rotatePreviewMedia();
    }
  } else if (event.key === "f" || event.key === "F") {
    if (previewKind.value === "video") {
      event.preventDefault();
      togglePreviewFullscreen();
    } else if (previewKind.value === "image") {
      event.preventDefault();
      togglePreviewImageFullscreen();
    }
  }
};

const loadFileVersions = async () => {
  if (!canManageVersions.value) {
    fileVersions.value = [];
    fileVersionsError.value = "";
    isFileVersionsLoading.value = false;
    return;
  }

  isFileVersionsLoading.value = true;
  fileVersionsError.value = "";
  try {
    fileVersions.value = await fetchFileVersions(props.file.id);
  } catch (error) {
    fileVersionsError.value =
      error?.response?.data?.message ||
      error?.message ||
      "\uD30C\uC77C \uBC84\uC804\uC744 \uBD88\uB7EC\uC624\uC9C0 \uBABB\uD588\uC2B5\uB2C8\uB2E4.";
  } finally {
    isFileVersionsLoading.value = false;
  }
};

const handleRestoreVersion = async (version) => {
  if (!canManageVersions.value || !version?.idx || restoringVersionId.value) {
    return;
  }
  if (
    !window.confirm(
      "\uC774 \uBC84\uC804\uC73C\uB85C \uD30C\uC77C\uC744 \uBCF5\uC6D0\uD558\uC2DC\uACA0\uC2B5\uB2C8\uAE4C?"
    )
  ) {
    return;
  }

  restoringVersionId.value = version.idx;
  try {
    await restoreFileVersion(props.file.id, version.idx);
    await fileStore.refreshAll();
    await loadFileVersions();
  } catch (error) {
    window.alert(
      error?.response?.data?.message ||
        error?.message ||
        "\uD30C\uC77C \uBC84\uC804\uC744 \uBCF5\uC6D0\uD558\uC9C0 \uBABB\uD588\uC2B5\uB2C8\uB2E4."
    );
  } finally {
    restoringVersionId.value = null;
  }
};
const loadTextPreview = async () => {
  if (!props.file?.id || previewKind.value !== "text") {
    textPreview.value = null;
    textPreviewError.value = "";
    isTextPreviewLoading.value = false;
    return;
  }

  if (isLockedFile.value) {
    textPreview.value = null;
    textPreviewError.value = "이 파일은 잠겨있습니다.";
    isTextPreviewLoading.value = false;
    return;
  }

  isTextPreviewLoading.value = true;
  textPreviewError.value = "";

  try {
    textPreview.value = await fileStore.fetchTextPreviewFor(props.file, resolveProtectedShareOptions());
  } catch (error) {
    textPreviewError.value =
      error?.response?.data?.message || error?.message || "텍스트 미리보기를 불러오지 못했습니다.";
  } finally {
    isTextPreviewLoading.value = false;
  }
};

watch(
  () => props.file,
  (file, prevFile) => {
    const nextId = file?.id ?? null;
    const prevId = prevFile?.id ?? null;
    const isDifferentFile = nextId !== prevId;

    if (isDifferentFile) {
      if (videoPreviewRef.value) safePauseMedia(videoPreviewRef.value);
      if (audioPreviewRef.value) safePauseMedia(audioPreviewRef.value);
      refreshedPreviewUrl.value = "";
      lockedPreviewUrl.value = file ? resolveFilePlaybackUrl(file) : "";
      hasRetriedStreamToken.value = false;
      mediaLoadError.value = "";
      mediaRetryCount.value = 0;
      isVideoPlaying.value = false;
      videoCurrentTime.value = 0;
      videoDuration.value = Number(file?.durationSeconds || 0) || 0;
      isVideoScrubbing.value = false;
      hasVideoScrubChanged = false;
      videoScrubTime.value = 0;
      videoBufferedPercent.value = 0;
      isVideoFullscreen.value = false;
      isImageFullscreen.value = false;
      isIosNativeVideoFullscreen.value = false;
      mediaRotationDeg.value = 0;
      clearPreviewFullscreenHideTimer();
      hidePreviewStageOverlay();
      isControlsTouchActive.value = false;
      isControlsHovered.value = false;
      isControlsSelectFocused.value = false;
      isPreviewVolumeDragging.value = false;
      isPreviewVolumeOpen.value = false;
      isFullscreenControlsVisible.value = true;
      isVideoMuted.value = false;
      videoVolume.value = 1.0;
      lastPreviewNonZeroVolume.value = 1.0;
      videoPlaybackRate.value = 1.0;
    } else if (file && !lockedPreviewUrl.value) {
      lockedPreviewUrl.value = resolveFilePlaybackUrl(file);
    }

    window.removeEventListener("keydown", handlePreviewKeydown);
    if (file) {
      lockBodyScroll();
      if (isDifferentFile) {
        isMediaLoading.value =
          (previewKind.value === "video" || previewKind.value === "image") &&
          !isLockedFile.value &&
          Boolean(previewUrl.value);
        if (previewKind.value === "video" && !isLockedFile.value) {
          holdVideoThumbnailPriority();
        } else {
          releaseVideoThumbnailPriority();
        }
        fileStore.recordFileAccess?.(file);
        loadTextPreview();
        loadFileVersions();
      }
      window.addEventListener("keydown", handlePreviewKeydown);
      if (prevId && nextId) {
        if (isDifferentFile) {
          historyManager.updateItem(nextId);
        }
      } else {
        historyManager.open(nextId);
      }
    } else {
      isMediaLoading.value = false;
      mediaLoadError.value = "";
      lockedPreviewUrl.value = "";
      isVideoPlaying.value = false;
      videoCurrentTime.value = 0;
      videoDuration.value = Number(file?.durationSeconds || 0) || 0;
      isVideoScrubbing.value = false;
      hasVideoScrubChanged = false;
      videoScrubTime.value = 0;
      videoBufferedPercent.value = 0;
      isVideoFullscreen.value = false;
      isImageFullscreen.value = false;
      isIosNativeVideoFullscreen.value = false;
      mediaRotationDeg.value = 0;
      clearPreviewFullscreenHideTimer();
      hidePreviewStageOverlay();
      isControlsTouchActive.value = false;
      isControlsHovered.value = false;
      isControlsSelectFocused.value = false;
      isPreviewVolumeDragging.value = false;
      isPreviewVolumeOpen.value = false;
      isFullscreenControlsVisible.value = true;
      releaseVideoThumbnailPriority();
      unlockBodyScroll();
      historyManager.destroy();
      loadTextPreview();
      loadFileVersions();
    }
  },
  { immediate: true }
);

if (typeof document !== "undefined") {
  document.addEventListener("fullscreenchange", syncPreviewFullscreen);
  document.addEventListener("webkitfullscreenchange", syncPreviewFullscreen);
}

onBeforeUnmount(() => {
  window.removeEventListener("keydown", handlePreviewKeydown);
  if (typeof document !== "undefined") {
    document.removeEventListener("fullscreenchange", syncPreviewFullscreen);
    document.removeEventListener("webkitfullscreenchange", syncPreviewFullscreen);
  }
  clearPreviewFullscreenHideTimer();
  clearPreviewStageOverlayTimer();
  onBeforeCloseTeardown();
  unlockBodyScroll();
  historyManager.destroy();
});
</script>

<template>
  <Teleport to="body">
    <div
      v-if="file"
      class="fixed inset-0 z-[270] flex items-center justify-center bg-slate-900/75 p-0 sm:px-4 sm:py-3 isolate"
      @click.self="handleClose"
    >
      <div
        class="flex h-full w-full max-w-6xl flex-col overflow-hidden bg-white shadow-2xl dark:bg-slate-900 sm:h-[min(92dvh,780px)] sm:rounded-3xl lg:flex-row"
      >
        <!-- Mobile Top Bar (non-overlapping with media stage) -->
        <header
          class="flex shrink-0 items-center justify-between gap-2 border-b border-slate-800 bg-slate-950 px-3 py-2 text-white [transform:translateZ(0)] isolate lg:hidden"
        >
          <div class="flex min-w-0 flex-1 items-center gap-2">
            <button
              type="button"
              class="inline-flex h-8 shrink-0 items-center gap-1 rounded-lg border border-slate-700 bg-slate-800/90 px-2.5 text-xs font-bold text-white transition active:scale-95"
              title="뒤로가기"
              aria-label="뒤로가기"
              @click="handleClose"
            >
              <i class="fa-solid fa-arrow-left text-xs"></i>
              <span>뒤로</span>
            </button>
            <span
              v-if="navigableFiles.length > 1 && currentIndex >= 0"
              class="shrink-0 rounded-md bg-slate-800 px-1.5 py-0.5 text-[10px] font-bold text-slate-300"
            >
              {{ currentIndex + 1 }} / {{ navigableFiles.length }}
            </span>
            <p class="truncate text-xs font-extrabold text-white">{{ file.name }}</p>
          </div>
          <div class="flex shrink-0 items-center gap-1">
            <button
              v-if="navigableFiles.length > 1"
              type="button"
              data-testid="preview-prev-mobile"
              class="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-slate-700 bg-slate-800 text-xs text-white transition disabled:opacity-35"
              :disabled="!hasPrevFile"
              aria-label="이전 파일"
              @click="goPrevFile"
            >
              <i class="fa-solid fa-chevron-left"></i>
            </button>
            <button
              v-if="navigableFiles.length > 1"
              type="button"
              data-testid="preview-next-mobile"
              class="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-slate-700 bg-slate-800 text-xs text-white transition disabled:opacity-35"
              :disabled="!hasNextFile"
              aria-label="다음 파일"
              @click="goNextFile"
            >
              <i class="fa-solid fa-chevron-right"></i>
            </button>
            <button
              type="button"
              class="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-slate-700 bg-slate-800 text-white transition active:scale-95"
              title="닫기"
              aria-label="닫기"
              @click="handleClose"
            >
              <svg class="h-4 w-4" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M6 18 18 6M6 6l12 12" />
              </svg>
            </button>
          </div>
        </header>

        <div class="flex min-h-0 flex-1 flex-col overflow-y-auto lg:flex-row lg:overflow-hidden">
          <section
            class="relative flex min-h-[240px] shrink-0 flex-col items-center justify-center bg-slate-950 p-3 sm:min-h-[340px] sm:p-4 lg:h-full lg:min-h-0 lg:flex-1 isolate"
            @touchstart.passive="onStageTouchStart"
            @touchend.passive="onStageTouchEnd"
          >
            <!-- Desktop Index Counter Badge -->
            <div
              v-if="navigableFiles.length > 1 && currentIndex >= 0"
              class="absolute left-4 top-4 z-20 hidden rounded-full border border-white/15 bg-slate-900/90 px-2.5 py-1 text-[11px] font-bold text-slate-200 lg:inline-flex"
            >
              {{ currentIndex + 1 }} / {{ navigableFiles.length }}
            </div>

            <!-- Desktop Prev/Next Stage Buttons -->
            <button
              v-if="hasPrevFile"
              type="button"
              data-testid="preview-prev-desktop"
              class="absolute left-3 top-1/2 z-20 hidden h-10 w-10 -translate-y-1/2 items-center justify-center rounded-full border border-white/15 bg-slate-900/90 text-white shadow-lg transition hover:bg-blue-600 lg:inline-flex"
              title="이전 파일 (←)"
              aria-label="이전 파일"
              @click.stop="goPrevFile"
            >
              <i class="fa-solid fa-chevron-left text-sm"></i>
            </button>
            <button
              v-if="hasNextFile"
              type="button"
              data-testid="preview-next-desktop"
              class="absolute right-3 top-1/2 z-20 hidden h-10 w-10 -translate-y-1/2 items-center justify-center rounded-full border border-white/15 bg-slate-900/90 text-white shadow-lg transition hover:bg-blue-600 lg:inline-flex"
              title="다음 파일 (→)"
              aria-label="다음 파일"
              @click.stop="goNextFile"
            >
              <i class="fa-solid fa-chevron-right text-sm"></i>
            </button>

            <div
              v-if="isLockedFile"
              class="flex h-full w-full flex-col items-center justify-center gap-3 rounded-3xl border border-amber-400/30 bg-amber-100/5 px-6 text-center text-amber-100"
            >
              <div class="flex h-16 w-16 items-center justify-center rounded-full bg-amber-400/20">
                <svg class="h-8 w-8" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                  <path
                    stroke-linecap="round"
                    stroke-linejoin="round"
                    stroke-width="2"
                    d="M12 11c1.657 0 3-1.343 3-3S13.657 5 12 5s-3 1.343-3 3 1.343 3 3 3Zm-6 9v-3a6 6 0 0 1 12 0v3"
                  />
                </svg>
              </div>
              <p class="text-lg font-semibold">이 파일은 잠겨있습니다.</p>
              <p class="text-sm text-amber-200/80">조회, 다운로드, 공유 등 관련 기능이 제한됩니다.</p>
            </div>

            <div
              v-else-if="mediaLoadError"
              data-testid="preview-media-error"
              class="flex max-w-md flex-col items-center justify-center rounded-3xl border border-amber-400/30 bg-slate-900/90 px-6 py-8 text-center text-slate-100 shadow-2xl"
            >
              <i class="fa-solid fa-triangle-exclamation text-2xl text-amber-300"></i>
              <p class="mt-3 text-xs leading-5 text-slate-300">{{ mediaLoadError }}</p>
              <div class="mt-4 flex flex-wrap items-center justify-center gap-2">
                <button
                  type="button"
                  data-testid="preview-retry-btn"
                  class="inline-flex items-center gap-1.5 rounded-xl bg-blue-600 px-3.5 py-2 text-xs font-bold text-white transition hover:bg-blue-500"
                  @click="retryMediaLoad"
                >
                  <i class="fa-solid fa-rotate-right"></i>
                  <span>다시 시도</span>
                </button>
                <button
                  v-if="canDownload"
                  type="button"
                  class="inline-flex items-center gap-1.5 rounded-xl border border-slate-700 bg-slate-800 px-3.5 py-2 text-xs font-bold text-slate-200 transition hover:bg-slate-700"
                  @click="handleDownload"
                >
                  <i class="fa-solid fa-download"></i>
                  <span>다운로드</span>
                </button>
              </div>
            </div>

            <div
              v-else-if="previewKind === 'image' && previewUrl"
              ref="previewImageShellRef"
              data-testid="preview-image-shell"
              class="player-fullscreen-shell relative flex flex-col items-center justify-center"
              :class="
                isImageFullscreen ? 'h-full w-full overflow-hidden bg-black gap-0' : 'w-full gap-2 lg:h-full lg:min-h-0'
              "
            >
              <div
                data-testid="preview-image-stage"
                class="rotatable-media-stage relative flex w-full items-center justify-center overflow-hidden"
                :class="
                  isImageFullscreen ? 'h-full min-h-0 flex-1' : 'h-[44vh] sm:h-[50vh] lg:h-full lg:min-h-0 lg:flex-1'
                "
              >
                <img
                  :key="previewMediaKey"
                  :src="previewUrl"
                  :alt="file.name"
                  class="rotatable-media-content max-h-full max-w-full rounded-2xl object-contain cursor-pointer"
                  :style="previewImageRotationStyle"
                  @dblclick="togglePreviewImageFullscreen"
                  @load="onMediaReady"
                  @error="handlePreviewAssetError"
                />
              </div>

              <div
                data-testid="preview-image-controls"
                class="flex shrink-0 items-center justify-center gap-1.5 rounded-2xl border border-slate-800 bg-slate-900/95 px-2.5 py-1.5 text-xs text-slate-100"
                :class="isImageFullscreen ? 'fullscreen-controls-dock w-fit shadow-2xl' : ''"
              >
                <button
                  type="button"
                  data-testid="preview-image-rotate-btn"
                  class="inline-flex min-h-[34px] items-center justify-center gap-1 rounded-xl border px-2.5 py-1.5 font-bold transition-colors"
                  :class="
                    mediaRotationDeg !== 0
                      ? 'border-blue-500/50 bg-blue-500/20 text-blue-300'
                      : 'border-slate-700 bg-slate-800 text-slate-200 hover:bg-slate-700'
                  "
                  title="화면 90도 회전 (R)"
                  aria-label="화면 회전"
                  @click="rotatePreviewMedia"
                >
                  <i class="fa-solid fa-rotate-right"></i>
                  <span v-if="mediaRotationDeg !== 0" class="font-mono text-[11px]">{{ mediaRotationDeg }}°</span>
                </button>
                <button
                  type="button"
                  data-testid="preview-image-fullscreen-btn"
                  class="inline-flex min-h-[34px] items-center justify-center gap-1 rounded-xl border border-slate-700 bg-slate-800 px-2.5 py-1.5 font-bold text-slate-200 transition-colors hover:bg-slate-700"
                  title="전체화면 (F)"
                  aria-label="전체화면"
                  @click="togglePreviewImageFullscreen"
                >
                  <i :class="isImageFullscreen ? 'fa-solid fa-compress' : 'fa-solid fa-expand'"></i>
                </button>
              </div>
            </div>

            <div
              v-else-if="previewKind === 'video' && previewUrl"
              ref="previewPlayerShellRef"
              data-testid="preview-player-shell"
              class="player-fullscreen-shell flex flex-col items-center gap-2"
              :class="
                isVideoFullscreen
                  ? 'relative h-full w-full justify-center overflow-hidden bg-black gap-0'
                  : 'w-full lg:h-full lg:min-h-0'
              "
              @pointermove="handlePreviewShellPointerMove"
            >
              <div
                data-testid="preview-video-stage"
                class="rotatable-media-stage relative flex w-full items-center justify-center overflow-hidden rounded-2xl bg-black isolate"
                :class="[
                  isVideoFullscreen
                    ? 'h-full min-h-0 flex-1 rounded-none'
                    : 'h-[36vh] sm:h-[44vh] lg:h-full lg:min-h-0 lg:flex-1',
                  mediaRotationDeg === 0 && '[transform:translateZ(0)]',
                ]"
              >
                <video
                  ref="videoPreviewRef"
                  :key="previewMediaKey"
                  :src="previewUrl"
                  :controls="isIosNativeVideoFullscreen"
                  playsinline
                  webkit-playsinline
                  preload="metadata"
                  class="rotatable-media-content h-full w-full rounded-2xl bg-black object-contain cursor-pointer"
                  :class="mediaRotationDeg === 0 ? '[transform:translateZ(0)]' : ''"
                  :style="previewVideoRotationStyle"
                  @click="handlePreviewVideoClick"
                  @dblclick="togglePreviewFullscreen"
                  @loadedmetadata="onVideoLoadedMetadata"
                  @durationchange="onVideoLoadedMetadata"
                  @loadeddata="onMediaReady"
                  @canplay="onMediaReady"
                  @progress="onVideoProgress"
                  @playing="
                    isVideoPlaying = true;
                    onMediaReady();
                    hidePreviewStageOverlay();
                    schedulePreviewFullscreenHide();
                  "
                  @play="
                    isVideoPlaying = true;
                    onMediaReady();
                    hidePreviewStageOverlay();
                    schedulePreviewFullscreenHide();
                  "
                  @pause="
                    isVideoPlaying = false;
                    hidePreviewStageOverlay();
                    clearPreviewFullscreenHideTimer();
                    isFullscreenControlsVisible = true;
                  "
                  @ended="
                    isVideoPlaying = false;
                    hidePreviewStageOverlay();
                    clearPreviewFullscreenHideTimer();
                    isFullscreenControlsVisible = true;
                  "
                  @timeupdate="onVideoTimeUpdate"
                  @webkitbeginfullscreen="
                    isIosNativeVideoFullscreen = true;
                    isVideoFullscreen = true;
                    clearPreviewFullscreenHideTimer();
                    hidePreviewStageOverlay();
                    isFullscreenControlsVisible = true;
                  "
                  @webkitendfullscreen="
                    isIosNativeVideoFullscreen = false;
                    syncPreviewFullscreen();
                  "
                  @error="handlePreviewAssetError"
                ></video>

                <div
                  v-if="showPreviewCenterAction"
                  class="pointer-events-none absolute inset-0 z-10 flex items-center justify-center"
                >
                  <button
                    type="button"
                    :data-testid="isVideoPlaying ? 'preview-center-pause' : 'preview-center-play'"
                    :aria-label="isVideoPlaying ? '영상 일시정지' : '영상 재생'"
                    class="pointer-events-auto flex h-14 w-14 items-center justify-center rounded-full bg-blue-600/95 text-white shadow-2xl ring-2 ring-white/25 transition-colors hover:bg-blue-500 active:scale-95"
                    @click.stop="handlePreviewCenterPlayPauseClick"
                  >
                    <i :class="isVideoPlaying ? 'fa-solid fa-pause text-xl' : 'fa-solid fa-play ml-0.5 text-xl'"></i>
                  </button>
                </div>
              </div>

              <!-- Persistent Always-Visible Touch Video Controls Dock (auto-hides in fullscreen after 3s) -->
              <div
                data-testid="preview-video-controls"
                :data-controls-hidden="
                  isVideoFullscreen && !isIosNativeVideoFullscreen && !isFullscreenControlsVisible ? 'true' : 'false'
                "
                class="flex shrink-0 flex-col gap-1.5 rounded-2xl border border-slate-800 bg-slate-900/95 px-2.5 sm:px-3 py-2 text-xs text-slate-100 isolate"
                :class="
                  isVideoFullscreen && !isIosNativeVideoFullscreen
                    ? [
                        'fullscreen-controls-dock w-[calc(100%-1rem)] sm:w-[calc(100%-1.5rem)] max-w-6xl shadow-2xl',
                        !isFullscreenControlsVisible && 'fullscreen-controls-dock--hidden',
                      ]
                    : 'w-full'
                "
                @touchstart.stop="onPreviewControlsTouchStart"
                @touchend.stop="onPreviewControlsTouchEnd"
                @touchcancel.stop="onPreviewControlsTouchEnd"
                @pointerenter="onPreviewControlsPointerEnter"
                @pointerleave="onPreviewControlsPointerLeave"
              >
                <div class="flex items-center gap-2.5">
                  <div class="relative flex h-9 flex-1 items-center">
                    <div class="pointer-events-none relative h-2 w-full overflow-hidden rounded-full bg-slate-700/80">
                      <div
                        class="absolute inset-y-0 left-0 bg-slate-500/60"
                        :style="{ width: `${videoBufferedPercent}%` }"
                      ></div>
                      <div
                        class="absolute inset-y-0 left-0 bg-blue-500"
                        :style="{ width: `${videoProgressPercent}%` }"
                      ></div>
                    </div>
                    <input
                      type="range"
                      data-testid="preview-seek-bar"
                      aria-label="영상 탐색"
                      min="0"
                      :max="videoDuration || 1"
                      step="0.5"
                      :value="videoDisplayedTime"
                      :disabled="videoDuration <= 0"
                      class="persistent-video-range absolute inset-0 h-full w-full cursor-pointer"
                      @pointerdown="onVideoScrubStart"
                      @pointerup="onVideoScrubEnd"
                      @pointercancel="onVideoScrubEnd"
                      @touchend="onVideoScrubEnd"
                      @input="onVideoScrubInput"
                      @change="onVideoScrubCommit"
                    />
                  </div>
                  <span class="shrink-0 whitespace-nowrap font-mono tabular-nums text-[11px] font-bold text-slate-300">
                    {{ formatVideoClock(videoDisplayedTime) }} / {{ formatVideoClock(videoDuration) }}
                  </span>
                </div>

                <div class="flex flex-wrap items-center justify-between gap-1.5">
                  <div class="flex shrink-0 items-center gap-1 sm:gap-1.5">
                    <button
                      type="button"
                      data-testid="preview-play-pause-btn"
                      class="inline-flex min-h-[38px] min-w-[76px] sm:min-w-[82px] items-center justify-center gap-1.5 rounded-xl bg-blue-600 px-2.5 sm:px-3 py-1.5 font-extrabold text-white transition-colors hover:bg-blue-500"
                      @click="togglePreviewPlayPause"
                    >
                      <i :class="isVideoPlaying ? 'fa-solid fa-pause' : 'fa-solid fa-play'"></i>
                      <span>{{ isVideoPlaying ? "일시정지" : "재생" }}</span>
                    </button>
                    <button
                      type="button"
                      class="inline-flex min-h-[38px] items-center gap-1 rounded-xl bg-slate-800 px-2 sm:px-2.5 py-1.5 font-bold text-slate-200 transition-colors hover:bg-slate-700"
                      @click="seekPreviewBy(-10)"
                    >
                      <i class="fa-solid fa-rotate-left"></i>
                      <span>-10초</span>
                    </button>
                    <button
                      type="button"
                      class="inline-flex min-h-[38px] items-center gap-1 rounded-xl bg-slate-800 px-2 sm:px-2.5 py-1.5 font-bold text-slate-200 transition-colors hover:bg-slate-700"
                      @click="seekPreviewBy(10)"
                    >
                      <span>+10초</span>
                      <i class="fa-solid fa-rotate-right"></i>
                    </button>
                  </div>

                  <div class="flex shrink-0 items-center gap-1 sm:gap-1.5">
                    <div
                      data-testid="preview-volume-control"
                      class="group relative flex items-center"
                      @pointerenter="onPreviewVolumeEnter"
                      @pointerleave="onPreviewVolumeLeave"
                      @mouseenter="onPreviewVolumeEnter"
                      @mouseleave="onPreviewVolumeLeave"
                      @focusin="onPreviewVolumeFocusIn"
                      @focusout="onPreviewVolumeFocusOut"
                    >
                      <div
                        data-testid="preview-volume-slider-wrap"
                        :data-open="isPreviewVolumeOpen ? 'true' : 'false'"
                        class="flex items-center overflow-hidden transition-all duration-200"
                        :class="
                          isPreviewVolumeOpen ? 'mr-1.5 w-20 opacity-100 sm:w-24' : 'w-0 opacity-0 pointer-events-none'
                        "
                      >
                        <div
                          class="flex h-[38px] w-full items-center rounded-xl border border-slate-700 bg-slate-800 px-2"
                        >
                          <input
                            type="range"
                            data-testid="preview-volume-slider"
                            aria-label="음량 조절"
                            min="0"
                            max="1"
                            step="0.05"
                            :value="previewDisplayedVolume"
                            class="volume-video-range h-4 w-full cursor-pointer"
                            @pointerdown="onPreviewVolumeDragStart"
                            @pointerup="onPreviewVolumeDragEnd"
                            @pointercancel="onPreviewVolumeDragEnd"
                            @input="setPreviewVolume($event.target.value)"
                            @change="
                              setPreviewVolume($event.target.value);
                              onPreviewVolumeDragEnd();
                            "
                          />
                        </div>
                      </div>

                      <button
                        type="button"
                        data-testid="preview-mute-btn"
                        class="inline-flex min-h-[38px] items-center justify-center rounded-xl border px-2.5 py-1.5 font-bold transition-colors"
                        :class="
                          isVideoMuted || previewDisplayedVolume <= 0
                            ? 'border-rose-500/50 bg-rose-500/20 text-rose-300'
                            : 'border-slate-700 bg-slate-800 text-slate-200 hover:bg-slate-700'
                        "
                        aria-label="음소거"
                        @click="togglePreviewMute"
                      >
                        <i :class="previewVolumeIconClass"></i>
                      </button>
                    </div>

                    <div
                      class="flex min-h-[38px] items-center gap-1 rounded-xl border border-slate-700 bg-slate-800 px-2 py-1"
                    >
                      <select
                        :value="videoPlaybackRate"
                        class="bg-transparent text-xs font-extrabold text-white focus:outline-none"
                        @focus="onPreviewSelectFocus"
                        @blur="onPreviewSelectBlur"
                        @change="setPreviewSpeed(Number($event.target.value))"
                      >
                        <option
                          v-for="rate in videoSpeedOptions"
                          :key="rate"
                          :value="rate"
                          class="bg-slate-900 text-white"
                        >
                          {{ rate }}x
                        </option>
                      </select>
                    </div>

                    <button
                      type="button"
                      data-testid="preview-rotate-btn"
                      class="inline-flex min-h-[38px] items-center justify-center gap-1 rounded-xl border px-2.5 py-1.5 font-bold transition-colors"
                      :class="
                        mediaRotationDeg !== 0
                          ? 'border-blue-500/50 bg-blue-500/20 text-blue-300'
                          : 'border-slate-700 bg-slate-800 text-slate-200 hover:bg-slate-700'
                      "
                      title="화면 90도 회전 (R)"
                      aria-label="화면 회전"
                      @click="rotatePreviewMedia"
                    >
                      <i class="fa-solid fa-rotate-right"></i>
                      <span v-if="mediaRotationDeg !== 0" class="font-mono text-[11px]">{{ mediaRotationDeg }}°</span>
                    </button>

                    <button
                      type="button"
                      data-testid="preview-fullscreen-btn"
                      class="inline-flex min-h-[38px] items-center justify-center rounded-xl border border-slate-700 bg-slate-800 px-2.5 py-1.5 font-bold text-slate-200 transition-colors hover:bg-slate-700"
                      aria-label="전체화면"
                      @click="togglePreviewFullscreen"
                    >
                      <i :class="isVideoFullscreen ? 'fa-solid fa-compress' : 'fa-solid fa-expand'"></i>
                    </button>
                  </div>
                </div>
              </div>
            </div>

            <audio
              v-else-if="previewKind === 'audio' && previewUrl"
              ref="audioPreviewRef"
              :key="previewMediaKey"
              :src="previewUrl"
              controls
              class="w-full max-w-xl px-2"
              @error="handlePreviewAssetError"
            ></audio>
            <iframe
              v-else-if="previewKind === 'pdf' && previewUrl"
              :src="previewUrl"
              class="h-[46vh] sm:h-[55vh] w-full rounded-2xl bg-white lg:h-full"
              title="PDF 미리보기"
            ></iframe>

            <div
              v-else-if="previewKind === 'text'"
              class="flex h-[44vh] sm:h-[52vh] w-full flex-col overflow-hidden rounded-2xl border border-slate-800 bg-slate-950 lg:h-full"
            >
              <div v-if="isTextPreviewLoading" class="flex h-full items-center justify-center text-sm text-slate-300">
                텍스트 미리보기를 불러오는 중입니다.
              </div>
              <div
                v-else-if="textPreviewError"
                class="flex h-full items-center justify-center px-6 text-center text-sm text-rose-300"
              >
                {{ textPreviewError }}
              </div>
              <div v-else class="flex h-full min-h-0 flex-col">
                <div class="border-b border-slate-800 px-4 py-2.5 text-xs text-slate-400">
                  {{ textPreview?.truncated ? "미리보기용으로 일부만 표시합니다." : "전체 텍스트를 표시합니다." }}
                </div>
                <pre
                  class="min-h-0 flex-1 overflow-auto px-4 py-3.5 text-xs sm:text-sm font-mono leading-5 sm:leading-6 text-slate-100 overscroll-contain"
                  >{{ textPreview?.content || "" }}</pre
                >
              </div>
            </div>

            <div
              v-else
              class="rounded-3xl border border-dashed border-slate-700 px-8 py-14 text-center text-sm text-slate-300"
            >
              현재 형식은 바로 미리보기를 지원하지 않습니다.
            </div>

            <!-- Subtle Loading Indicator -->
            <div
              v-if="isMediaLoading && !mediaLoadError && (previewKind === 'video' || previewKind === 'image')"
              class="pointer-events-none absolute right-4 top-4 z-10 inline-flex items-center gap-1.5 rounded-full bg-slate-900/95 px-2.5 py-1 text-[11px] font-semibold text-slate-200"
            >
              <i class="fa-solid fa-spinner fa-spin text-blue-400"></i>
              <span>불러오는 중</span>
            </div>

            <!-- Mobile Quick Bridge Bar -->
            <div
              v-if="!isLockedFile && (previewKind === 'video' || previewKind === 'image')"
              class="mt-2.5 flex w-full justify-center lg:hidden"
            >
              <button
                v-if="previewKind === 'video'"
                type="button"
                class="inline-flex items-center gap-1.5 rounded-full border border-purple-400/40 bg-purple-950/90 px-4 py-1.5 text-xs font-extrabold text-purple-200 shadow-lg transition hover:bg-purple-900"
                @click="handleOpenInMediaTheater"
              >
                <i class="fa-solid fa-clapperboard"></i>
                <span>미디어 플레이어로 전체화면 감상</span>
              </button>
              <button
                v-else-if="previewKind === 'image'"
                type="button"
                class="inline-flex items-center gap-1.5 rounded-full border border-emerald-400/40 bg-emerald-950/90 px-4 py-1.5 text-xs font-extrabold text-emerald-200 shadow-lg transition hover:bg-emerald-900"
                @click="handleOpenInPhotoLightbox"
              >
                <i class="fa-solid fa-images"></i>
                <span>사진첩 라이트박스로 보기</span>
              </button>
            </div>
          </section>

          <aside
            class="flex w-full flex-col border-t border-gray-200 bg-white dark:border-slate-800 dark:bg-slate-900 lg:w-[360px] lg:border-l lg:border-t-0"
          >
            <div
              class="flex items-start justify-between gap-3 border-b border-gray-200 px-5 py-4 dark:border-slate-800 sm:px-6 sm:py-5"
            >
              <div class="min-w-0">
                <p class="text-xs font-semibold uppercase tracking-[0.18em] text-gray-400 dark:text-slate-400">
                  파일 정보
                </p>
                <h3 class="mt-2 truncate text-lg font-bold text-gray-900 dark:text-white sm:text-xl">
                  {{ file.name }}
                </h3>
                <p class="mt-2 text-sm text-gray-500 dark:text-slate-400">{{ locationLabel }}</p>
                <div class="mt-3 flex flex-wrap gap-2">
                  <span
                    v-for="chip in statusChips"
                    :key="chip.key"
                    class="status-pill"
                    :class="`status-pill--${chip.tone}`"
                  >
                    <span class="status-pill__icon" :class="`status-pill__icon--${chip.icon}`"></span>
                    {{ chip.label }}
                  </span>
                </div>
              </div>

              <button
                type="button"
                class="hidden rounded-full p-2 text-gray-400 transition hover:bg-slate-100 hover:text-gray-600 active:scale-95 lg:inline-flex"
                title="닫기"
                aria-label="닫기"
                @click="handleClose"
              >
                <svg class="h-5 w-5" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                  <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M6 18 18 6M6 6l12 12" />
                </svg>
              </button>
            </div>

            <div class="flex-1 space-y-5 px-5 py-4 sm:px-6 sm:py-5 lg:overflow-y-auto">
              <div class="grid grid-cols-2 gap-3 lg:grid-cols-1">
                <div class="rounded-2xl bg-slate-50 px-4 py-3.5">
                  <p class="text-xs font-semibold uppercase tracking-wide text-gray-400">형식</p>
                  <p class="mt-1.5 text-sm font-bold text-gray-900">{{ (extension || "-").toUpperCase() }}</p>
                </div>
                <div class="rounded-2xl bg-slate-50 px-4 py-3.5">
                  <p class="text-xs font-semibold uppercase tracking-wide text-gray-400">크기</p>
                  <p class="mt-1.5 text-sm font-bold text-gray-900">{{ formatBytes(file.sizeBytes) }}</p>
                </div>
              </div>

              <div class="rounded-2xl border border-gray-200 px-4 py-4">
                <dl class="space-y-3 text-sm text-gray-600">
                  <div class="flex items-center justify-between gap-4">
                    <dt>업로드 시각</dt>
                    <dd class="text-right font-semibold text-gray-900">{{ formatDate(file.uploadDate) }}</dd>
                  </div>
                  <div class="flex items-center justify-between gap-4">
                    <dt>수정 시각</dt>
                    <dd class="text-right font-semibold text-gray-900">{{ formatDate(file.updatedAt) }}</dd>
                  </div>
                  <div class="flex items-center justify-between gap-4">
                    <dt>위치</dt>
                    <dd class="text-right font-semibold text-gray-900">{{ locationLabel }}</dd>
                  </div>
                  <div v-if="file.sharedWithMe" class="flex items-center justify-between gap-4">
                    <dt>공유한 사람</dt>
                    <dd class="text-right font-semibold text-gray-900">
                      {{ file.ownerName || file.ownerEmail || "-" }}
                    </dd>
                  </div>
                  <div v-if="file.sharedWithMe" class="flex items-center justify-between gap-4">
                    <dt>공유 시각</dt>
                    <dd class="text-right font-semibold text-gray-900">{{ formatDate(file.sharedAt) }}</dd>
                  </div>
                  <div class="flex items-start justify-between gap-4">
                    <dt>상태</dt>
                    <dd>
                      <div class="flex flex-wrap justify-end gap-2">
                        <span
                          v-for="chip in statusChips"
                          :key="`panel-${chip.key}`"
                          class="status-pill"
                          :class="`status-pill--${chip.tone}`"
                        >
                          <span class="status-pill__icon" :class="`status-pill__icon--${chip.icon}`"></span>
                          {{ chip.label }}
                        </span>
                      </div>
                    </dd>
                  </div>
                </dl>
              </div>
              <div v-if="canManageVersions" class="file-version-panel rounded-2xl border border-gray-200 px-4 py-4">
                <div class="flex items-center justify-between gap-3">
                  <div>
                    <p class="text-sm font-semibold text-gray-900">{{ "\uD30C\uC77C \uBC84\uC804" }}</p>
                    <p class="mt-1 text-xs text-gray-500">
                      {{ "\uAD50\uCCB4 \uC804 \uD30C\uC77C\uC744 \uBCF5\uC6D0\uD560 \uC218 \uC788\uC2B5\uB2C8\uB2E4." }}
                    </p>
                  </div>
                  <button
                    type="button"
                    class="rounded-full border border-gray-200 px-3 py-1.5 text-xs font-semibold text-gray-600 transition hover:bg-gray-50"
                    :disabled="isFileVersionsLoading"
                    @click="loadFileVersions"
                  >
                    {{ "\uC0C8\uB85C\uACE0\uCE68" }}
                  </button>
                </div>
                <div
                  v-if="isFileVersionsLoading"
                  class="mt-3 rounded-2xl bg-slate-50 px-4 py-5 text-center text-sm text-gray-500"
                >
                  {{ "\uBC84\uC804\uC744 \uBD88\uB7EC\uC624\uB294 \uC911\uC785\uB2C8\uB2E4." }}
                </div>
                <div v-else-if="fileVersionsError" class="mt-3 rounded-2xl bg-rose-50 px-4 py-3 text-sm text-rose-600">
                  {{ fileVersionsError }}
                </div>
                <div
                  v-else-if="fileVersions.length === 0"
                  class="mt-3 rounded-2xl bg-slate-50 px-4 py-5 text-center text-sm text-gray-500"
                >
                  {{ "\uC800\uC7A5\uB41C \uC774\uC804 \uBC84\uC804\uC774 \uC5C6\uC2B5\uB2C8\uB2E4." }}
                </div>
                <div v-else class="mt-3 space-y-2">
                  <div v-for="version in fileVersions" :key="version.idx" class="rounded-2xl bg-slate-50 px-3 py-3">
                    <div class="flex items-center justify-between gap-3">
                      <div class="min-w-0">
                        <p class="truncate text-sm font-semibold text-gray-900">
                          v{{ version.versionNumber }} · {{ version.fileOriginName }}
                        </p>
                        <p class="mt-1 text-xs text-gray-500">
                          {{ formatDate(version.createdAt) }} · {{ formatBytes(version.fileSize) }}
                        </p>
                      </div>
                      <button
                        type="button"
                        class="shrink-0 rounded-full bg-slate-900 px-3 py-1.5 text-xs font-semibold text-white transition hover:bg-slate-700 disabled:cursor-not-allowed disabled:bg-slate-300 dark:bg-blue-600 dark:hover:bg-blue-500 dark:disabled:bg-slate-700 dark:disabled:text-slate-400"
                        :disabled="restoringVersionId === version.idx"
                        @click="handleRestoreVersion(version)"
                      >
                        {{ restoringVersionId === version.idx ? "\uBCF5\uC6D0 \uC911" : "\uBCF5\uC6D0" }}
                      </button>
                    </div>
                  </div>
                </div>
              </div>
            </div>

            <div
              class="sticky bottom-0 space-y-2 border-t border-gray-200 bg-white px-5 py-4 dark:border-slate-800 dark:bg-slate-900 sm:px-6 sm:py-5"
            >
              <button
                v-if="previewKind === 'video' && !isLockedFile"
                type="button"
                class="inline-flex w-full items-center justify-center gap-2 rounded-2xl border border-purple-500/30 bg-purple-500/10 px-4 py-2.5 text-xs font-extrabold text-purple-600 transition hover:bg-purple-500/20 dark:text-purple-300"
                @click="handleOpenInMediaTheater"
              >
                <i class="fa-solid fa-clapperboard"></i>
                <span>미디어 시어터 플레이어로 열기 (이어보기·배속·자막)</span>
              </button>

              <button
                v-else-if="previewKind === 'image' && !isLockedFile"
                type="button"
                class="inline-flex w-full items-center justify-center gap-2 rounded-2xl border border-emerald-500/30 bg-emerald-500/10 px-4 py-2.5 text-xs font-extrabold text-emerald-600 transition hover:bg-emerald-500/20 dark:text-emerald-300"
                @click="handleOpenInPhotoLightbox"
              >
                <i class="fa-solid fa-images"></i>
                <span>사진첩 라이트박스로 열기 (확대·회전·슬라이드쇼)</span>
              </button>

              <button
                v-if="canShareDownloadLink"
                type="button"
                class="inline-flex w-full items-center justify-center gap-2 rounded-2xl border border-sky-500/35 bg-sky-500/10 px-4 py-2.5 text-xs font-extrabold text-sky-600 transition hover:bg-sky-500/20 dark:text-sky-300"
                @click="emit('share-download-link', file)"
              >
                <i class="fa-solid fa-link"></i>
                <span>다운로드 링크 공유</span>
              </button>

              <button
                v-if="!canDownload"
                type="button"
                class="inline-flex w-full items-center justify-center rounded-2xl bg-slate-200 px-4 py-3 text-sm font-semibold text-slate-500 dark:bg-slate-800 dark:text-slate-400"
                disabled
              >
                {{ isLockedFile ? "잠긴 파일은 다운로드할 수 없습니다." : "다운로드 불가" }}
              </button>
              <button
                v-else
                type="button"
                class="inline-flex w-full items-center justify-center rounded-2xl bg-blue-600 px-4 py-3 text-sm font-semibold text-white transition hover:bg-blue-700 disabled:cursor-not-allowed disabled:bg-blue-300"
                :disabled="isDownloading"
                @click="handleDownload"
              >
                {{ isDownloading ? "다운로드 중..." : "다운로드" }}
              </button>
            </div>
          </aside>
        </div>
      </div>
    </div>
  </Teleport>
</template>
<style scoped>
.status-pill {
  display: inline-flex;
  align-items: center;
  gap: 0.38rem;
  border-radius: 999px;
  border: 1px solid transparent;
  padding: 0.38rem 0.72rem;
  font-size: 0.72rem;
  font-weight: 800;
  letter-spacing: -0.01em;
}

.status-pill__icon {
  position: relative;
  display: inline-flex;
  height: 0.95rem;
  width: 0.95rem;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  border-radius: 999px;
}

.status-pill__icon--dot::before {
  content: "";
  height: 0.32rem;
  width: 0.32rem;
  border-radius: 999px;
  background: currentColor;
}

.status-pill__icon--lock::before {
  content: "";
  width: 0.36rem;
  height: 0.26rem;
  border: 1.6px solid currentColor;
  border-radius: 0.08rem;
  transform: translateY(0.09rem);
}

.status-pill__icon--lock::after {
  content: "";
  position: absolute;
  top: 0.11rem;
  width: 0.38rem;
  height: 0.34rem;
  border: 1.6px solid currentColor;
  border-bottom: 0;
  border-radius: 999px 999px 0 0;
}

.status-pill__icon--in::before,
.status-pill__icon--out::before {
  content: "";
  position: absolute;
  width: 0.42rem;
  height: 0.42rem;
  border-top: 1.8px solid currentColor;
  border-right: 1.8px solid currentColor;
}

.status-pill__icon--in::before {
  transform: rotate(135deg) translate(-0.02rem, -0.02rem);
}

.status-pill__icon--out::before {
  transform: rotate(-45deg) translate(-0.02rem, -0.02rem);
}

.status-pill--shared-in {
  border-color: #bae6fd;
  background: linear-gradient(135deg, #ecfeff 0%, #eff6ff 100%);
  color: #0f766e;
}

.status-pill--shared-in .status-pill__icon {
  background: rgba(6, 182, 212, 0.14);
}

.status-pill--shared-out {
  border-color: #bbf7d0;
  background: linear-gradient(135deg, #f0fdf4 0%, #ecfdf5 100%);
  color: #166534;
}

.status-pill--shared-out .status-pill__icon {
  background: rgba(34, 197, 94, 0.14);
}

.status-pill--locked {
  border-color: #fde68a;
  background: linear-gradient(135deg, #fff7ed 0%, #fef3c7 100%);
  color: #b45309;
}

.status-pill--locked .status-pill__icon {
  background: rgba(245, 158, 11, 0.16);
}

.status-pill--normal {
  border-color: #e2e8f0;
  background: linear-gradient(135deg, #f8fafc 0%, #f1f5f9 100%);
  color: #475569;
}

.status-pill--normal .status-pill__icon {
  background: rgba(100, 116, 139, 0.12);
}

.status-pill--encrypted {
  border-color: #c7d2fe;
  background: linear-gradient(135deg, #eef2ff 0%, #e0e7ff 100%);
  color: #3730a3;
}

.status-pill--encrypted .status-pill__icon {
  background: rgba(79, 70, 229, 0.14);
}

:global(.dark) .status-pill--shared-in {
  border-color: rgba(34, 211, 238, 0.32);
  background: rgba(8, 145, 178, 0.18);
  color: #67e8f9;
}

:global(.dark) .status-pill--shared-out {
  border-color: rgba(52, 211, 153, 0.32);
  background: rgba(5, 150, 105, 0.18);
  color: #6ee7b7;
}

:global(.dark) .status-pill--locked {
  border-color: rgba(251, 191, 36, 0.34);
  background: rgba(217, 119, 6, 0.18);
  color: #fcd34d;
}

:global(.dark) .status-pill--normal {
  border-color: var(--border-color);
  background: var(--bg-input);
  color: var(--text-secondary);
}

:global(.dark) .status-pill--encrypted {
  border-color: rgba(129, 140, 248, 0.35);
  background: rgba(79, 70, 229, 0.22);
  color: #a5b4fc;
}

.persistent-video-range {
  -webkit-appearance: none;
  appearance: none;
  background: transparent;
  margin: 0;
  touch-action: none;
}

.persistent-video-range::-webkit-slider-runnable-track {
  height: 0.5rem;
  background: transparent;
}

.persistent-video-range::-webkit-slider-thumb {
  -webkit-appearance: none;
  appearance: none;
  height: 1.15rem;
  width: 1.15rem;
  margin-top: -0.325rem;
  border-radius: 9999px;
  border: 2px solid #ffffff;
  background: #3b82f6;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.45);
}

.persistent-video-range::-moz-range-track {
  height: 0.5rem;
  background: transparent;
}

.persistent-video-range::-moz-range-thumb {
  height: 1.15rem;
  width: 1.15rem;
  border-radius: 9999px;
  border: 2px solid #ffffff;
  background: #3b82f6;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.45);
}

video:not([controls])::-webkit-media-controls-overlay-play-button {
  display: none !important;
  -webkit-appearance: none;
}

.player-fullscreen-shell:fullscreen,
.player-fullscreen-shell:-webkit-full-screen {
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
  background: #000000;
}

.rotatable-media-stage {
  container-type: size;
}

.rotatable-media-content {
  transition: transform 0.2s ease;
}

.fullscreen-controls-dock {
  position: absolute;
  left: 0;
  right: 0;
  bottom: calc(0.5rem + env(safe-area-inset-bottom, 0px));
  z-index: 20;
  margin: 0 auto;
  transform: translate3d(0, 0, 0);
  opacity: 1;
  visibility: visible;
  will-change: transform, opacity;
  transition:
    transform 0.32s cubic-bezier(0.22, 1, 0.36, 1),
    opacity 0.26s ease,
    visibility 0s linear 0s;
}

.fullscreen-controls-dock--hidden {
  transform: translate3d(0, calc(100% + 2.5rem), 0);
  opacity: 0;
  visibility: hidden;
  pointer-events: none;
  transition:
    transform 0.32s cubic-bezier(0.4, 0, 1, 1),
    opacity 0.24s ease,
    visibility 0s linear 0.32s;
}

.volume-video-range {
  -webkit-appearance: none;
  appearance: none;
  background: transparent;
  margin: 0;
  touch-action: none;
}

.volume-video-range::-webkit-slider-runnable-track {
  height: 0.35rem;
  border-radius: 9999px;
  background: rgba(148, 163, 184, 0.35);
}

.volume-video-range::-webkit-slider-thumb {
  -webkit-appearance: none;
  appearance: none;
  height: 0.85rem;
  width: 0.85rem;
  margin-top: -0.25rem;
  border-radius: 9999px;
  border: 2px solid #ffffff;
  background: #3b82f6;
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.45);
}

.volume-video-range::-moz-range-track {
  height: 0.35rem;
  border-radius: 9999px;
  background: rgba(148, 163, 184, 0.35);
}

.volume-video-range::-moz-range-thumb {
  height: 0.85rem;
  width: 0.85rem;
  border-radius: 9999px;
  border: 2px solid #ffffff;
  background: #3b82f6;
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.45);
}
</style>
