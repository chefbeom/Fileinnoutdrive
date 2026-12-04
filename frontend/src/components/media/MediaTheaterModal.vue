<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { useRouter } from "vue-router";
import { useMediaPhotoStore, convertSrtToVtt, formatDurationClock } from "@/stores/useMediaPhotoStore.js";
import { downloadFileAsset } from "@/api/filesApi.js";
import {
  getCachedFileThumbnailUrl,
  loadFileThumbnailUrl,
  resumeThumbnailQueue,
  suspendThumbnailQueue,
} from "@/utils/fileThumbnailCache.js";
import {
  isEncryptedVaultFile,
  refreshEncryptedStreamUrl,
  resolveFilePlaybackUrl,
  resolveFileThumbnailFallbackUrl,
} from "@/utils/fileMediaUrl.js";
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
import {
  FULLSCREEN_CONTROLS_HIDE_MS,
  PLAYBACK_RATE_OPTIONS,
  isTheaterInputTarget,
  resolveTheaterErrorMessage,
} from "./mediaTheaterHelpers.js";

const props = defineProps({
  videoId: {
    type: [String, Number],
    default: null,
  },
  playlistIds: {
    type: Array,
    default: () => [],
  },
  collectionId: {
    type: String,
    default: null,
  },
});

const emit = defineEmits(["close", "open-share"]);

const router = useRouter();
const mediaPhotoStore = useMediaPhotoStore();

const theaterPlayerShellRef = ref(null);
const theaterImageShellRef = ref(null);
const videoRef = ref(null);
const subtitleInputRef = ref(null);
const isPlaying = ref(false);
const isAutoplayPending = ref(false);
const isBuffering = ref(false);
const currentTime = ref(0);
const duration = ref(0);
const isFullscreen = ref(false);
const isIosNativeFullscreen = ref(false);
const isFullscreenControlsVisible = ref(true);
const mediaRotationDeg = ref(0);
const videoRotationStyle = computed(() =>
  isIosNativeFullscreen.value ? {} : buildRotatedVideoStyle(mediaRotationDeg.value)
);
const imageRotationStyle = computed(() => buildRotatedImageStyle(mediaRotationDeg.value));
const isStageOverlayVisible = ref(false);
const isControlsTouchActive = ref(false);
const isControlsHovered = ref(false);
const isControlsSelectFocused = ref(false);
const isScrubbing = ref(false);
const scrubTime = ref(0);
const bufferedPercent = ref(0);
const playbackRate = ref(1.0);
const isRepeat = ref(false);
const isMuted = ref(false);
const volume = ref(1.0);
const lastNonZeroVolume = ref(1.0);
const isVolumeOpen = ref(false);
const isVolumeDragging = ref(false);
const playbackError = ref("");
const isDownloading = ref(false);
const showResumeToast = ref(false);
const resumedFromSeconds = ref(0);
const activePanelTab = ref("queue"); // 'queue' | 'info' | 'collections'
const isMobileSidebarOpen = ref(false);
const newCollectionName = ref("");
const customSubtitleTrackUrl = ref("");
const customSubtitleLabel = ref("");
const activeSubtitleId = ref("none");
const autoLoadedSubtitleTracks = ref([]);
const thumbnailMap = ref({});
const refreshedStreamUrl = ref("");
const lockedStreamUrl = ref("");
const hasRetriedStreamToken = ref(false);
const streamRetryCount = ref(0);
const pendingResumeTime = ref(null);

let progressThrottleTimer = null;
let resumeToastTimer = null;
let bufferingShowTimer = null;
let theaterFullscreenHideTimer = null;
let theaterStageOverlayTimer = null;
let lastTheaterTouchTs = 0;
let hasScrubChanged = false;
let isClosingToMiniPlayer = false;
let stageTouchStartX = 0;
let stageTouchStartY = 0;

const playbackRateOptions = PLAYBACK_RATE_OPTIONS;

const currentItem = computed(() => {
  if (props.videoId == null) return null;
  return mediaPhotoStore.getMediaItemById(props.videoId);
});

const isImageItem = computed(() => currentItem.value?.mediaKind === "image");

const streamUrl = computed(
  () => refreshedStreamUrl.value || lockedStreamUrl.value || resolveFilePlaybackUrl(currentItem.value)
);

const playlistItems = computed(() => {
  const ids = props.playlistIds?.length ? props.playlistIds : currentItem.value ? [String(currentItem.value.id)] : [];
  return ids.map((id) => mediaPhotoStore.getMediaItemById(id)).filter(Boolean);
});

const currentIndex = computed(() => {
  if (!currentItem.value) return -1;
  return playlistItems.value.findIndex((item) => String(item.id) === String(currentItem.value.id));
});

const hasPrevItem = computed(() => currentIndex.value > 0);
const hasNextItem = computed(() => currentIndex.value >= 0 && currentIndex.value < playlistItems.value.length - 1);
const nextItem = computed(() => (hasNextItem.value ? playlistItems.value[currentIndex.value + 1] : null));

const collections = computed(() => mediaPhotoStore.resolvedMediaCollections);

const isItemInCollection = (collection) => {
  if (!currentItem.value || !collection) return false;
  return (collection.itemIds || []).some((id) => String(id) === String(currentItem.value.id));
};

let isTheaterVideoPrioritySuspended = false;
let theaterPriorityReleaseTimer = null;

const releaseTheaterThumbnailPriority = () => {
  if (theaterPriorityReleaseTimer) {
    clearTimeout(theaterPriorityReleaseTimer);
    theaterPriorityReleaseTimer = null;
  }
  if (isTheaterVideoPrioritySuspended) {
    isTheaterVideoPrioritySuspended = false;
    resumeThumbnailQueue();
  }
};

const holdTheaterThumbnailPriority = () => {
  releaseTheaterThumbnailPriority();
  isTheaterVideoPrioritySuspended = true;
  suspendThumbnailQueue();
  theaterPriorityReleaseTimer = setTimeout(() => {
    releaseTheaterThumbnailPriority();
  }, 1500);
};

const loadQueueThumbnails = async () => {
  const startIdx = Math.max(0, currentIndex.value - 4);
  for (const item of playlistItems.value.slice(startIdx, startIdx + 16)) {
    const key = String(item.id);
    if (thumbnailMap.value[key]) continue;
    const cached = getCachedFileThumbnailUrl(item) || resolveFileThumbnailFallbackUrl(item);
    if (cached) {
      thumbnailMap.value = { ...thumbnailMap.value, [key]: cached };
      continue;
    }
    loadFileThumbnailUrl(item, { priority: "normal" })
      .then((url) => {
        if (url) {
          thumbnailMap.value = { ...thumbnailMap.value, [key]: url };
        }
      })
      .catch(() => {});
  }
};

const clearSubtitleBlobs = () => {
  if (customSubtitleTrackUrl.value) {
    URL.revokeObjectURL(customSubtitleTrackUrl.value);
    customSubtitleTrackUrl.value = "";
  }
  for (const track of autoLoadedSubtitleTracks.value) {
    if (track.blobUrl) {
      URL.revokeObjectURL(track.blobUrl);
    }
  }
  autoLoadedSubtitleTracks.value = [];
};

const loadMatchingSubtitles = async (video) => {
  clearSubtitleBlobs();
  activeSubtitleId.value = "none";

  if (!video || !Array.isArray(video.matchingSubtitles) || !video.matchingSubtitles.length) {
    return;
  }

  const loaded = [];
  for (const subFile of video.matchingSubtitles) {
    try {
      const preview = await mediaPhotoStore.ensureCatalogLoaded().then(() => null);
      void preview;
      const subUrl = resolveFilePlaybackUrl(subFile);
      if (!subUrl) continue;
      const resp = await fetch(subUrl);
      if (!resp.ok) continue;
      const rawText = await resp.text();
      const ext = String(subFile.extension || "").toLowerCase();
      const vttContent = ext === "srt" ? convertSrtToVtt(rawText) : rawText;
      const blob = new Blob([vttContent], { type: "text/vtt;charset=utf-8" });
      const blobUrl = URL.createObjectURL(blob);
      loaded.push({
        id: String(subFile.id),
        label: subFile.name || "자막",
        blobUrl,
      });
    } catch {
      // Ignore subtitle fetch error
    }
  }

  autoLoadedSubtitleTracks.value = loaded;
  if (loaded.length > 0 && mediaPhotoStore.preferences.autoLoadSubtitles) {
    activeSubtitleId.value = loaded[0].id;
  }
};

const handleLocalSubtitleSelect = async (event) => {
  const file = event?.target?.files?.[0];
  if (!file) return;
  try {
    const rawText = await file.text();
    const isSrt = file.name.toLowerCase().endsWith(".srt");
    const vttText = isSrt ? convertSrtToVtt(rawText) : rawText;
    if (customSubtitleTrackUrl.value) {
      URL.revokeObjectURL(customSubtitleTrackUrl.value);
    }
    const blob = new Blob([vttText], { type: "text/vtt;charset=utf-8" });
    customSubtitleTrackUrl.value = URL.createObjectURL(blob);
    customSubtitleLabel.value = file.name;
    activeSubtitleId.value = "custom";
  } catch {
    window.alert("자막 파일을 불러오지 못했습니다.");
  } finally {
    if (event?.target) {
      event.target.value = "";
    }
  }
};

const availableSubtitleTracks = computed(() => {
  const tracks = [...autoLoadedSubtitleTracks.value];
  if (customSubtitleTrackUrl.value) {
    tracks.push({
      id: "custom",
      label: `${customSubtitleLabel.value} (직접 선택)`,
      blobUrl: customSubtitleTrackUrl.value,
    });
  }
  return tracks;
});

const clearBufferingIndicator = () => {
  if (bufferingShowTimer) {
    clearTimeout(bufferingShowTimer);
    bufferingShowTimer = null;
  }
  isBuffering.value = false;
};

const scheduleBufferingIndicator = () => {
  if (playbackError.value || isBuffering.value || bufferingShowTimer) return;
  bufferingShowTimer = setTimeout(() => {
    bufferingShowTimer = null;
    if (!playbackError.value) {
      isBuffering.value = true;
    }
  }, 350);
};

const playSafely = (el) => {
  if (!el || typeof el.play !== "function") {
    isAutoplayPending.value = false;
    return;
  }
  try {
    const promise = el.play();
    if (promise && typeof promise.catch === "function") {
      promise.catch(() => {
        isPlaying.value = false;
        isAutoplayPending.value = false;
        clearBufferingIndicator();
      });
    } else {
      isAutoplayPending.value = false;
    }
  } catch {
    isPlaying.value = false;
    isAutoplayPending.value = false;
    clearBufferingIndicator();
  }
};

const tryApplyPendingResume = (el) => {
  if (!el || pendingResumeTime.value == null) return;
  const target = Number(pendingResumeTime.value);
  const vidDuration = Number(el.duration || duration.value || 0);
  if (!Number.isFinite(target) || target < 5 || (vidDuration > 0 && target >= vidDuration * 0.92)) {
    pendingResumeTime.value = null;
    return;
  }
  try {
    el.currentTime = target;
    currentTime.value = target;
    resumedFromSeconds.value = target;
    showResumeToast.value = true;
    if (resumeToastTimer) clearTimeout(resumeToastTimer);
    resumeToastTimer = setTimeout(() => {
      showResumeToast.value = false;
    }, 6500);
    if (Math.abs(Number(el.currentTime || 0) - target) <= 2) {
      pendingResumeTime.value = null;
    }
  } catch {
    // Will retry on canplay
  }
};

const onLoadedMetadata = () => {
  releaseTheaterThumbnailPriority();
  const el = videoRef.value;
  if (!el || !currentItem.value) return;

  const vidDuration = Number(el.duration || 0) || 0;
  const vidWidth = Number(el.videoWidth || 0) || 0;
  const vidHeight = Number(el.videoHeight || 0) || 0;

  duration.value = vidDuration;
  mediaPhotoStore.recordVideoMetadata(currentItem.value.id, {
    durationSeconds: vidDuration,
    width: vidWidth,
    height: vidHeight,
  });

  const desiredRate = Number(mediaPhotoStore.preferences.defaultPlaybackRate || 1.0);
  el.playbackRate = desiredRate;
  playbackRate.value = desiredRate;
  el.volume = volume.value;
  el.muted = isMuted.value;

  const savedPos = Number(currentItem.value.positionSeconds || 0);
  if (
    mediaPhotoStore.preferences.enableContinueWatching &&
    savedPos >= 5 &&
    (!vidDuration || savedPos < vidDuration * 0.92)
  ) {
    pendingResumeTime.value = savedPos;
    tryApplyPendingResume(el);
  } else {
    pendingResumeTime.value = null;
  }

  playSafely(el);
  void loadQueueThumbnails();
};

const onDurationChange = (event) => {
  const el = event?.target || videoRef.value;
  if (el && Number.isFinite(el.duration) && el.duration > 0) {
    duration.value = el.duration;
  }
};

const onCanPlay = () => {
  releaseTheaterThumbnailPriority();
  clearBufferingIndicator();
  if (videoRef.value) {
    if (Number.isFinite(videoRef.value.duration) && videoRef.value.duration > 0) {
      duration.value = videoRef.value.duration;
    }
    if (pendingResumeTime.value != null) {
      tryApplyPendingResume(videoRef.value);
    }
  }
};

const onWaiting = () => {
  scheduleBufferingIndicator();
};

const onPlaying = () => {
  clearBufferingIndicator();
  isPlaying.value = true;
  isAutoplayPending.value = false;
  playbackError.value = "";
  hideTheaterStageOverlay();
  scheduleTheaterFullscreenHide();
};

const onEmptied = () => {
  isPlaying.value = false;
};

const restartFromBeginning = () => {
  const el = videoRef.value;
  pendingResumeTime.value = null;
  showResumeToast.value = false;
  if (!el) return;
  el.currentTime = 0;
  currentTime.value = 0;
  if (currentItem.value) {
    mediaPhotoStore.recordWatchProgress(currentItem.value.id, 0, duration.value);
  }
  playSafely(el);
  void loadQueueThumbnails();
};

const effectiveDuration = computed(() =>
  Math.max(0, Number(duration.value || currentItem.value?.durationSeconds || 0) || 0)
);
const displayedTime = computed(() => (isScrubbing.value ? scrubTime.value : currentTime.value));
const progressPercent = computed(() => {
  if (effectiveDuration.value <= 0) return 0;
  return Math.max(0, Math.min(100, (displayedTime.value / effectiveDuration.value) * 100));
});
const displayedVolume = computed(() => (isMuted.value ? 0 : volume.value));
const volumeIconClass = computed(() => {
  if (isMuted.value || displayedVolume.value <= 0) {
    return "fa-solid fa-volume-xmark";
  }
  if (displayedVolume.value < 0.5) {
    return "fa-solid fa-volume-low";
  }
  return "fa-solid fa-volume-high";
});
const showTheaterCenterAction = computed(() => {
  if (isAutoplayPending.value || isBuffering.value || isScrubbing.value || playbackError.value) {
    return false;
  }
  if (!isPlaying.value) {
    return true;
  }
  return isStageOverlayVisible.value && !isIosNativeFullscreen.value;
});

const onTimeUpdate = (event) => {
  const el = event?.target || videoRef.value;
  if (!el || !currentItem.value) return;
  if (isFullscreen.value && !isIosNativeFullscreen.value && !el.paused && !el.ended && !isPlaying.value) {
    isPlaying.value = true;
    scheduleTheaterFullscreenHide();
  }
  const rawTime = Number(el.currentTime || 0);
  if (isBuffering.value && rawTime > currentTime.value) {
    clearBufferingIndicator();
  }
  if (!isScrubbing.value && !el.seeking && Math.floor(rawTime) !== Math.floor(currentTime.value)) {
    currentTime.value = rawTime;
  }
  if (el.duration && Number.isFinite(el.duration) && el.duration !== duration.value) {
    duration.value = el.duration;
  }

  if (!progressThrottleTimer) {
    progressThrottleTimer = setTimeout(() => {
      progressThrottleTimer = null;
      const targetEl = videoRef.value || el;
      if (currentItem.value && targetEl) {
        mediaPhotoStore.recordWatchProgress(
          currentItem.value.id,
          targetEl.currentTime,
          targetEl.duration || duration.value
        );
      }
    }, 15000);
  }
};

const onVideoProgress = (event) => {
  const el = event?.target || videoRef.value;
  if (!el || !el.buffered || el.buffered.length === 0) return;
  const total = Number(el.duration || effectiveDuration.value || 0);
  if (total <= 0) return;
  try {
    const end = el.buffered.end(el.buffered.length - 1);
    const nextBuffered = Math.max(0, Math.min(100, Math.round((end / total) * 100)));
    if (nextBuffered !== bufferedPercent.value) {
      bufferedPercent.value = nextBuffered;
    }
  } catch {
    // ignore invalid buffered range index
  }
};

const canAutoHideTheaterControls = () =>
  isFullscreen.value &&
  !isIosNativeFullscreen.value &&
  isPlaying.value &&
  !isScrubbing.value &&
  !isVolumeDragging.value &&
  !isControlsTouchActive.value &&
  !isControlsHovered.value &&
  !isControlsSelectFocused.value;

const clearTheaterFullscreenHideTimer = () => {
  if (theaterFullscreenHideTimer) {
    clearTimeout(theaterFullscreenHideTimer);
    theaterFullscreenHideTimer = null;
  }
};

const clearTheaterStageOverlayTimer = () => {
  if (theaterStageOverlayTimer) {
    clearTimeout(theaterStageOverlayTimer);
    theaterStageOverlayTimer = null;
  }
};

const hideTheaterStageOverlay = () => {
  clearTheaterStageOverlayTimer();
  isStageOverlayVisible.value = false;
};

const showTheaterStageOverlay = () => {
  isStageOverlayVisible.value = true;
  clearTheaterStageOverlayTimer();
  if (
    isPlaying.value &&
    !isScrubbing.value &&
    !isVolumeDragging.value &&
    !isControlsTouchActive.value &&
    !isControlsHovered.value &&
    !isControlsSelectFocused.value
  ) {
    theaterStageOverlayTimer = setTimeout(() => {
      theaterStageOverlayTimer = null;
      if (
        isPlaying.value &&
        !isScrubbing.value &&
        !isVolumeDragging.value &&
        !isControlsTouchActive.value &&
        !isControlsHovered.value &&
        !isControlsSelectFocused.value
      ) {
        isStageOverlayVisible.value = false;
      }
    }, FULLSCREEN_CONTROLS_HIDE_MS);
  }
};

const scheduleTheaterFullscreenHide = () => {
  clearTheaterFullscreenHideTimer();
  if (!canAutoHideTheaterControls()) {
    return;
  }
  theaterFullscreenHideTimer = setTimeout(() => {
    theaterFullscreenHideTimer = null;
    if (canAutoHideTheaterControls()) {
      isFullscreenControlsVisible.value = false;
      hideTheaterStageOverlay();
    }
  }, FULLSCREEN_CONTROLS_HIDE_MS);
};

const revealTheaterFullscreenControls = () => {
  isFullscreenControlsVisible.value = true;
  scheduleTheaterFullscreenHide();
};

const handleTheaterShellPointerMove = (event) => {
  if (!isFullscreen.value || isIosNativeFullscreen.value) return;
  if (event?.pointerType !== "mouse") return;
  revealTheaterFullscreenControls();
};

const onTheaterControlsTouchStart = () => {
  lastTheaterTouchTs = Date.now();
  isControlsTouchActive.value = true;
  clearTheaterFullscreenHideTimer();
  isFullscreenControlsVisible.value = true;
};

const onTheaterControlsTouchEnd = () => {
  lastTheaterTouchTs = Date.now();
  isControlsTouchActive.value = false;
  scheduleTheaterFullscreenHide();
};

const onTheaterControlsPointerEnter = (event) => {
  if (event?.pointerType && event.pointerType !== "mouse") return;
  if (Date.now() - lastTheaterTouchTs < 500) return;
  isControlsHovered.value = true;
  clearTheaterFullscreenHideTimer();
  isFullscreenControlsVisible.value = true;
};

const onTheaterControlsPointerLeave = (event) => {
  if (event?.pointerType && event.pointerType !== "mouse") return;
  isControlsHovered.value = false;
  scheduleTheaterFullscreenHide();
};

const onTheaterSelectFocus = () => {
  isControlsSelectFocused.value = true;
  clearTheaterFullscreenHideTimer();
  isFullscreenControlsVisible.value = true;
};

const onTheaterSelectBlur = () => {
  isControlsSelectFocused.value = false;
  scheduleTheaterFullscreenHide();
};

const handleTheaterVideoClick = () => {
  if (isFullscreen.value && !isIosNativeFullscreen.value) {
    if (!isFullscreenControlsVisible.value) {
      revealTheaterFullscreenControls();
      if (isPlaying.value) {
        showTheaterStageOverlay();
      }
    } else if (isPlaying.value) {
      if (!isStageOverlayVisible.value) {
        showTheaterStageOverlay();
        revealTheaterFullscreenControls();
      } else {
        clearTheaterFullscreenHideTimer();
        isFullscreenControlsVisible.value = false;
        hideTheaterStageOverlay();
      }
    } else {
      isFullscreenControlsVisible.value = true;
      clearTheaterFullscreenHideTimer();
    }
    return;
  }

  if (isPlaying.value) {
    if (isStageOverlayVisible.value) {
      hideTheaterStageOverlay();
    } else {
      showTheaterStageOverlay();
    }
  }
};

const handleTheaterCenterPlayPauseClick = () => {
  const wasPlaying = isPlaying.value;
  togglePlayPause();
  if (!wasPlaying) {
    hideTheaterStageOverlay();
    revealTheaterFullscreenControls();
  } else {
    clearTheaterFullscreenHideTimer();
    isFullscreenControlsVisible.value = true;
  }
};

const commitTheaterScrub = (rawValue) => {
  const maxTime = Number(videoRef.value?.duration || effectiveDuration.value || 0);
  const nextTime = Math.max(0, Math.min(maxTime > 0 ? maxTime : Infinity, Number(rawValue ?? scrubTime.value ?? 0)));
  isScrubbing.value = false;
  hasScrubChanged = false;
  scrubTime.value = nextTime;
  currentTime.value = nextTime;
  if (videoRef.value && Math.abs((videoRef.value.currentTime || 0) - nextTime) > 0.15) {
    videoRef.value.currentTime = nextTime;
  }
  revealTheaterFullscreenControls();
};

const onScrubStart = () => {
  isScrubbing.value = true;
  hasScrubChanged = false;
  scrubTime.value = currentTime.value;
  clearTheaterFullscreenHideTimer();
  isFullscreenControlsVisible.value = true;
};

const onScrubInput = (event) => {
  isScrubbing.value = true;
  hasScrubChanged = true;
  scrubTime.value = Number(event?.target?.value ?? 0);
  clearTheaterFullscreenHideTimer();
  isFullscreenControlsVisible.value = true;
};

const onScrubEnd = (event) => {
  if (!isScrubbing.value) {
    scheduleTheaterFullscreenHide();
    return;
  }
  if (hasScrubChanged) {
    commitTheaterScrub(scrubTime.value);
    return;
  }
  if (event?.target?.value != null && Math.abs(Number(event.target.value) - currentTime.value) > 0.25) {
    commitTheaterScrub(event.target.value);
    return;
  }
  isScrubbing.value = false;
  scheduleTheaterFullscreenHide();
};

const onScrubCommit = (event) => {
  commitTheaterScrub(event?.target?.value ?? scrubTime.value);
};

const syncNativeFullscreen = () => {
  if (typeof document === "undefined") {
    isFullscreen.value = false;
    isIosNativeFullscreen.value = false;
    clearTheaterFullscreenHideTimer();
    hideTheaterStageOverlay();
    isFullscreenControlsVisible.value = true;
    return;
  }
  const iosNative = Boolean(videoRef.value?.webkitDisplayingFullscreen);
  isIosNativeFullscreen.value = iosNative;
  isFullscreen.value = Boolean(getFullscreenElement() || iosNative);
  tryUnlockScreenOrientation();
  if (isFullscreen.value && !iosNative) {
    revealTheaterFullscreenControls();
  } else {
    clearTheaterFullscreenHideTimer();
    hideTheaterStageOverlay();
    isControlsTouchActive.value = false;
    isControlsHovered.value = false;
    isControlsSelectFocused.value = false;
    isVolumeDragging.value = false;
    isFullscreenControlsVisible.value = true;
  }
};

const rotateMediaRight = () => {
  mediaRotationDeg.value = nextRotationDeg(mediaRotationDeg.value);
  revealTheaterFullscreenControls();
};

const onPlay = () => {
  isPlaying.value = true;
  isAutoplayPending.value = false;
  clearBufferingIndicator();
  hideTheaterStageOverlay();
  scheduleTheaterFullscreenHide();
};

const onPause = () => {
  isPlaying.value = false;
  isAutoplayPending.value = false;
  clearBufferingIndicator();
  hideTheaterStageOverlay();
  clearTheaterFullscreenHideTimer();
  isFullscreenControlsVisible.value = true;
  if (currentItem.value && videoRef.value) {
    mediaPhotoStore.recordWatchProgress(
      currentItem.value.id,
      videoRef.value.currentTime,
      videoRef.value.duration || duration.value
    );
  }
};

const onEnded = () => {
  isPlaying.value = false;
  isAutoplayPending.value = false;
  clearBufferingIndicator();
  hideTheaterStageOverlay();
  clearTheaterFullscreenHideTimer();
  isFullscreenControlsVisible.value = true;
  if (currentItem.value) {
    mediaPhotoStore.markVideoCompleted(currentItem.value.id);
  }

  if (isRepeat.value && videoRef.value) {
    videoRef.value.currentTime = 0;
    playSafely(videoRef.value);
    return;
  }

  if (mediaPhotoStore.preferences.autoPlayNext && hasNextItem.value) {
    playPlaylistIndex(currentIndex.value + 1);
  }
};

const onVideoError = async (event) => {
  const errCode = Number(event?.target?.error?.code || 0);
  if (errCode === 1) {
    return;
  }
  isPlaying.value = false;
  isAutoplayPending.value = false;
  clearBufferingIndicator();
  releaseTheaterThumbnailPriority();
  if (isEncryptedVaultFile(currentItem.value) && !hasRetriedStreamToken.value) {
    hasRetriedStreamToken.value = true;
    try {
      const freshUrl = await refreshEncryptedStreamUrl(currentItem.value);
      if (freshUrl) {
        refreshedStreamUrl.value = freshUrl;
        playbackError.value = "";
        scheduleBufferingIndicator();
        return;
      }
    } catch {
      // Fall through to generic playback error banner
    }
  }
  playbackError.value = resolveTheaterErrorMessage(isImageItem.value);
};

const retryVideoPlayback = async () => {
  if (!currentItem.value) return;
  playbackError.value = "";
  clearBufferingIndicator();
  scheduleBufferingIndicator();
  isPlaying.value = false;
  if (isEncryptedVaultFile(currentItem.value)) {
    hasRetriedStreamToken.value = true;
    try {
      const freshUrl = await refreshEncryptedStreamUrl(currentItem.value);
      if (freshUrl) {
        refreshedStreamUrl.value = freshUrl;
      }
    } catch {
      // Fall through to key bump retry
    }
  }
  streamRetryCount.value += 1;
};

const togglePlayPause = () => {
  const el = videoRef.value;
  if (!el) return;
  if (el.paused) {
    playSafely(el);
  } else {
    el.pause();
  }
};

const seekBy = (deltaSeconds) => {
  const el = videoRef.value;
  if (!el) return;
  const maxTime = Number(el.duration || duration.value || 0);
  const nextTime = Math.max(0, Math.min(maxTime || Infinity, (el.currentTime || 0) + deltaSeconds));
  el.currentTime = nextTime;
  scrubTime.value = nextTime;
  currentTime.value = nextTime;
  revealTheaterFullscreenControls();
};

const setPlaybackSpeed = (rate) => {
  playbackRate.value = rate;
  isControlsSelectFocused.value = false;
  if (videoRef.value) {
    videoRef.value.playbackRate = rate;
  }
  revealTheaterFullscreenControls();
};

const onTheaterVolumeEnter = (event) => {
  if (event?.pointerType === "touch" || Date.now() - lastTheaterTouchTs < 500) return;
  isVolumeOpen.value = true;
  clearTheaterFullscreenHideTimer();
};

const onTheaterVolumeLeave = (event) => {
  if (event?.pointerType === "touch") return;
  if (!isVolumeDragging.value) {
    isVolumeOpen.value = false;
    scheduleTheaterFullscreenHide();
  }
};

const onTheaterVolumeFocusIn = () => {
  isVolumeOpen.value = true;
  clearTheaterFullscreenHideTimer();
};

const onTheaterVolumeFocusOut = (event) => {
  if (!event?.currentTarget?.contains?.(event?.relatedTarget) && !isVolumeDragging.value) {
    isVolumeOpen.value = false;
    scheduleTheaterFullscreenHide();
  }
};

const onTheaterVolumeDragStart = () => {
  isVolumeDragging.value = true;
  isVolumeOpen.value = true;
  clearTheaterFullscreenHideTimer();
};

const onTheaterVolumeDragEnd = () => {
  isVolumeDragging.value = false;
  scheduleTheaterFullscreenHide();
};

const setTheaterVolume = (rawVal) => {
  const v = Math.max(0, Math.min(1, Number(rawVal ?? 0)));
  volume.value = v;
  const el = videoRef.value;
  if (v > 0) {
    lastNonZeroVolume.value = v;
    isMuted.value = false;
    if (el) {
      el.volume = v;
      el.muted = false;
    }
  } else {
    isMuted.value = true;
    if (el) {
      el.volume = 0;
      el.muted = true;
    }
  }
  revealTheaterFullscreenControls();
};

const toggleMute = () => {
  const el = videoRef.value;
  if (isMuted.value || volume.value <= 0) {
    const restored = lastNonZeroVolume.value > 0 ? lastNonZeroVolume.value : 1.0;
    volume.value = restored;
    isMuted.value = false;
    if (el) {
      el.muted = false;
      el.volume = restored;
    }
  } else {
    lastNonZeroVolume.value = volume.value;
    isMuted.value = true;
    if (el) {
      el.muted = true;
    }
  }
  revealTheaterFullscreenControls();
};

const toggleFullscreen = () => {
  const shellEl = isImageItem.value ? theaterImageShellRef.value : theaterPlayerShellRef.value;
  const videoEl = isImageItem.value ? null : videoRef.value;
  if (!shellEl && !videoEl) return;
  if (getFullscreenElement()) {
    void exitDocumentFullscreen().then(() => syncNativeFullscreen());
    return;
  }
  const fullscreenTarget = shellEl || videoEl;
  void requestElementFullscreen(fullscreenTarget, videoEl).then(() => syncNativeFullscreen());
};

const playPlaylistIndex = (index) => {
  const target = playlistItems.value[index];
  if (!target) return;
  mediaPhotoStore.openTheater(target.id, {
    playlistIds: props.playlistIds,
    collectionId: props.collectionId,
    file: target,
    files: playlistItems.value,
  });
};

const onImageStageTouchStart = (event) => {
  if (!isImageItem.value || playlistItems.value.length <= 1) return;
  if (event?.touches?.length === 1) {
    stageTouchStartX = event.touches[0].clientX;
    stageTouchStartY = event.touches[0].clientY;
  }
};

const onImageStageTouchEnd = (event) => {
  if (!isImageItem.value || playlistItems.value.length <= 1) return;
  if (event?.changedTouches?.length === 1) {
    const deltaX = event.changedTouches[0].clientX - stageTouchStartX;
    const deltaY = event.changedTouches[0].clientY - stageTouchStartY;
    if (Math.abs(deltaX) > 48 && Math.abs(deltaX) > Math.abs(deltaY) * 1.4) {
      if (deltaX > 0 && hasPrevItem.value) {
        playPlaylistIndex(currentIndex.value - 1);
      } else if (deltaX < 0 && hasNextItem.value) {
        playPlaylistIndex(currentIndex.value + 1);
      }
    }
  }
};

const onBeforeCloseTeardown = () => {
  safeExitFullscreen();
  if (videoRef.value) {
    safePauseMedia(videoRef.value);
  }
  if (currentItem.value && videoRef.value && !isImageItem.value) {
    mediaPhotoStore.recordWatchProgress(
      currentItem.value.id,
      videoRef.value.currentTime,
      videoRef.value.duration || duration.value
    );
  }
};

const historyManager = new ModalBackHistoryManager({
  modalId: "media-theater",
  onBeforeClose: onBeforeCloseTeardown,
  onClose: () => {
    if (!isClosingToMiniPlayer) {
      mediaPhotoStore.closeTheater();
    }
    emit("close");
  },
});

const handleMinimizeToMiniPlayer = () => {
  if (!currentItem.value || isImageItem.value) return;
  const pos = videoRef.value ? videoRef.value.currentTime : currentTime.value;
  mediaPhotoStore.recordWatchProgress(currentItem.value.id, pos, duration.value);
  isClosingToMiniPlayer = true;
  mediaPhotoStore.minimizeToMiniPlayer({
    positionSeconds: pos,
    isPlaying: isPlaying.value,
    playbackRate: playbackRate.value,
    muted: isMuted.value,
  });
  historyManager.closeForNavigation();
  isClosingToMiniPlayer = false;
};

const handleClose = () => {
  historyManager.requestClose();
};

const handleDownload = async () => {
  if (!currentItem.value || isDownloading.value) return;
  try {
    isDownloading.value = true;
    await downloadFileAsset(currentItem.value, currentItem.value.name || "video");
  } catch (error) {
    window.alert(error?.message || "파일을 다운로드하지 못했습니다.");
  } finally {
    isDownloading.value = false;
  }
};

const handleGoToOriginalFolder = async () => {
  if (!currentItem.value) return;
  const target = currentItem.value;
  historyManager.closeForNavigation();
  await mediaPhotoStore.navigateToOriginalFolder(target, router);
};

const toggleCollectionMembership = (collection) => {
  if (!currentItem.value || !collection) return;
  if (isItemInCollection(collection)) {
    mediaPhotoStore.removeItemsFromMediaCollection(collection.id, [currentItem.value.id]);
  } else {
    mediaPhotoStore.addItemsToMediaCollection(collection.id, [currentItem.value.id]);
  }
};

const handleQuickCreateCollection = () => {
  const name = newCollectionName.value.trim();
  if (!name || !currentItem.value) return;
  mediaPhotoStore.createMediaCollection({
    name,
    itemIds: [currentItem.value.id],
    coverFileId: currentItem.value.id,
  });
  newCollectionName.value = "";
};

const handleKeydown = (event) => {
  if (!currentItem.value) return;
  if (isTheaterInputTarget(event.target)) {
    return;
  }

  if (event.key === "Escape") {
    event.preventDefault();
    handleClose();
  } else if (event.key === " " || event.key === "k" || event.key === "K") {
    if (!isImageItem.value) {
      event.preventDefault();
      togglePlayPause();
    }
  } else if (event.key === "ArrowLeft" || event.key === "j" || event.key === "J") {
    if (!isImageItem.value) {
      event.preventDefault();
      seekBy(-10);
    } else if (hasPrevItem.value) {
      event.preventDefault();
      playPlaylistIndex(currentIndex.value - 1);
    }
  } else if (event.key === "ArrowRight" || event.key === "l" || event.key === "L") {
    if (!isImageItem.value) {
      event.preventDefault();
      seekBy(10);
    } else if (hasNextItem.value) {
      event.preventDefault();
      playPlaylistIndex(currentIndex.value + 1);
    }
  } else if (event.key === "m" || event.key === "M") {
    if (!isImageItem.value) {
      event.preventDefault();
      toggleMute();
    }
  } else if (event.key === "f" || event.key === "F") {
    event.preventDefault();
    toggleFullscreen();
  } else if (event.key === "r" || event.key === "R") {
    event.preventDefault();
    rotateMediaRight();
  }
};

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

watch(
  () => props.videoId,
  async (newId, oldId) => {
    const isDifferentVideo = oldId == null || newId == null || String(oldId) !== String(newId);
    if (oldId != null && newId != null && String(oldId) !== String(newId)) {
      if (videoRef.value) {
        mediaPhotoStore.recordWatchProgress(
          oldId,
          videoRef.value.currentTime,
          videoRef.value.duration || duration.value
        );
        safePauseMedia(videoRef.value);
      }
    }

    if (isDifferentVideo) {
      isPlaying.value = false;
      isAutoplayPending.value = Boolean(currentItem.value && !isImageItem.value);
      clearBufferingIndicator();
      isScrubbing.value = false;
      hasScrubChanged = false;
      scrubTime.value = 0;
      bufferedPercent.value = 0;
      isFullscreen.value = false;
      isIosNativeFullscreen.value = false;
      mediaRotationDeg.value = 0;
      clearTheaterFullscreenHideTimer();
      hideTheaterStageOverlay();
      isControlsTouchActive.value = false;
      isControlsHovered.value = false;
      isControlsSelectFocused.value = false;
      isVolumeDragging.value = false;
      isVolumeOpen.value = false;
      isFullscreenControlsVisible.value = true;
      isMuted.value = false;
      volume.value = 1.0;
      lastNonZeroVolume.value = 1.0;
      pendingResumeTime.value = null;
      refreshedStreamUrl.value = "";
      lockedStreamUrl.value = currentItem.value ? resolveFilePlaybackUrl(currentItem.value) : "";
      hasRetriedStreamToken.value = false;
      streamRetryCount.value = 0;
      playbackError.value = "";
      showResumeToast.value = false;
      currentTime.value = 0;
      duration.value = Number(currentItem.value?.durationSeconds || 0);
    } else if (currentItem.value && !lockedStreamUrl.value) {
      lockedStreamUrl.value = resolveFilePlaybackUrl(currentItem.value);
    }

    if (newId != null && currentItem.value) {
      lockBodyScroll();
      if (isDifferentVideo && !isImageItem.value) {
        isAutoplayPending.value = true;
        scheduleBufferingIndicator();
      }
      if (oldId != null) {
        if (isDifferentVideo) {
          historyManager.updateItem(newId);
        }
      } else {
        historyManager.open(newId);
      }
    } else {
      isAutoplayPending.value = false;
      clearBufferingIndicator();
      isScrubbing.value = false;
      bufferedPercent.value = 0;
      isFullscreen.value = false;
      isIosNativeFullscreen.value = false;
      mediaRotationDeg.value = 0;
      clearTheaterFullscreenHideTimer();
      hideTheaterStageOverlay();
      isControlsTouchActive.value = false;
      isControlsHovered.value = false;
      isControlsSelectFocused.value = false;
      isVolumeDragging.value = false;
      isVolumeOpen.value = false;
      isFullscreenControlsVisible.value = true;
      lockedStreamUrl.value = "";
      unlockBodyScroll();
      historyManager.destroy();
    }

    await nextTick();
    if (currentItem.value && !isImageItem.value && isDifferentVideo) {
      holdTheaterThumbnailPriority();
      void loadMatchingSubtitles(currentItem.value);
      void loadQueueThumbnails();
    } else if (!currentItem.value || isImageItem.value) {
      releaseTheaterThumbnailPriority();
    }
  },
  { immediate: true }
);

onMounted(() => {
  window.addEventListener("keydown", handleKeydown);
  document.addEventListener("fullscreenchange", syncNativeFullscreen);
  document.addEventListener("webkitfullscreenchange", syncNativeFullscreen);
});

onBeforeUnmount(() => {
  releaseTheaterThumbnailPriority();
  unlockBodyScroll();
  window.removeEventListener("keydown", handleKeydown);
  document.removeEventListener("fullscreenchange", syncNativeFullscreen);
  document.removeEventListener("webkitfullscreenchange", syncNativeFullscreen);
  if (progressThrottleTimer) clearTimeout(progressThrottleTimer);
  if (resumeToastTimer) clearTimeout(resumeToastTimer);
  clearTheaterFullscreenHideTimer();
  clearTheaterStageOverlayTimer();
  clearBufferingIndicator();
  clearSubtitleBlobs();
  historyManager.destroy();
});
</script>

<template>
  <Teleport to="body">
    <div
      v-if="currentItem"
      data-testid="media-theater-root"
      class="fixed inset-0 z-[290] flex flex-col bg-slate-950 text-slate-100 isolate"
      @click.self="handleClose"
    >
      <!-- Top Bar -->
      <header
        class="flex items-center justify-between gap-2 border-b border-slate-800/80 bg-slate-900 px-3 py-2 sm:px-6 sm:py-3 shrink-0 [transform:translateZ(0)]"
      >
        <div class="flex min-w-0 flex-1 items-center gap-2 sm:gap-3">
          <button
            type="button"
            class="inline-flex h-8 sm:h-9 shrink-0 items-center justify-center gap-1 rounded-xl border border-slate-700 bg-slate-800/90 px-2 sm:w-9 sm:px-0 text-slate-200 transition hover:bg-slate-700 active:scale-95"
            title="시어터 닫기 (Esc)"
            aria-label="뒤로가기"
            @click="handleClose"
          >
            <i class="fa-solid fa-arrow-left text-xs sm:text-sm"></i>
            <span class="text-xs font-bold sm:hidden">뒤로</span>
          </button>

          <div class="min-w-0 flex-1">
            <div class="flex items-center gap-1.5 sm:gap-2">
              <span
                v-if="playlistItems.length > 1 && currentIndex >= 0"
                class="rounded-md bg-slate-800 px-1.5 py-0.5 text-[10px] font-bold text-slate-300 shrink-0"
              >
                {{ currentIndex + 1 }} / {{ playlistItems.length }}
              </span>
              <span
                v-if="currentItem.resolutionLabel"
                class="hidden sm:inline-block rounded-md bg-blue-500/20 px-1.5 py-0.5 text-[11px] font-extrabold text-blue-300 ring-1 ring-blue-400/30 shrink-0"
              >
                {{ currentItem.resolutionLabel }}
              </span>
              <span
                v-if="currentItem.completed"
                class="hidden sm:inline-block rounded-md bg-emerald-500/20 px-1.5 py-0.5 text-[11px] font-bold text-emerald-300 shrink-0"
              >
                시청 완료
              </span>
              <h2 class="truncate text-xs font-extrabold text-white sm:text-base">
                {{ currentItem.name }}
              </h2>
            </div>
            <p class="mt-0.5 hidden truncate text-xs text-slate-400 sm:block">
              {{ currentItem.folderPathLabel }} · {{ currentItem.sizeLabel }}
            </p>
          </div>
        </div>

        <div class="flex items-center gap-1 sm:gap-2 shrink-0">
          <!-- Favorite toggle -->
          <button
            type="button"
            class="inline-flex h-8 sm:h-9 items-center gap-1.5 rounded-xl border px-2 sm:px-3 text-xs font-bold transition"
            :class="
              currentItem.isFavorite
                ? 'border-amber-400/50 bg-amber-500/20 text-amber-300'
                : 'border-slate-700 bg-slate-800 text-slate-300 hover:bg-slate-700'
            "
            title="즐겨찾기"
            @click="mediaPhotoStore.toggleMediaFavorite(currentItem.id)"
          >
            <i :class="currentItem.isFavorite ? 'fa-solid fa-star text-amber-400' : 'fa-regular fa-star'"></i>
            <span class="hidden md:inline">{{ currentItem.isFavorite ? "즐겨찾기됨" : "즐겨찾기" }}</span>
          </button>

          <!-- Minimize to Mini Player -->
          <button
            v-if="!isImageItem && !playbackError"
            type="button"
            class="inline-flex h-8 sm:h-9 items-center gap-1.5 rounded-xl border border-indigo-500/40 bg-indigo-500/15 px-2 sm:px-3 text-xs font-bold text-indigo-300 transition hover:bg-indigo-500/25"
            title="미니 플레이어로 축소"
            @click="handleMinimizeToMiniPlayer"
          >
            <i class="fa-solid fa-clone text-xs"></i>
            <span class="hidden sm:inline">미니 플레이어</span>
          </button>

          <!-- Mobile Queue/Info Sidebar Toggle -->
          <button
            type="button"
            data-testid="theater-mobile-sidebar-toggle"
            class="inline-flex h-8 items-center gap-1 rounded-xl border px-2 text-xs font-bold transition lg:hidden"
            :class="
              isMobileSidebarOpen
                ? 'border-blue-400/50 bg-blue-500/20 text-blue-300'
                : 'border-slate-700 bg-slate-800 text-slate-200 hover:bg-slate-700'
            "
            title="재생목록 · 정보 보기"
            @click="isMobileSidebarOpen = !isMobileSidebarOpen"
          >
            <i class="fa-solid fa-list-ul text-xs"></i>
            <span>{{ playlistItems.length }}</span>
          </button>

          <!-- Go to Original Folder -->
          <button
            type="button"
            class="inline-flex h-8 sm:h-9 items-center gap-1.5 rounded-xl border border-slate-700 bg-slate-800 px-2 sm:px-3 text-xs font-bold text-slate-200 transition hover:bg-slate-700"
            title="원본 폴더로 이동"
            @click="handleGoToOriginalFolder"
          >
            <i class="fa-regular fa-folder-open text-amber-400"></i>
            <span class="hidden md:inline">원본 폴더</span>
          </button>

          <!-- Download -->
          <button
            type="button"
            class="inline-flex h-8 sm:h-9 items-center gap-1.5 rounded-xl bg-blue-600 px-2 sm:px-3.5 text-xs font-bold text-white transition hover:bg-blue-500 disabled:opacity-50"
            :disabled="isDownloading"
            title="다운로드"
            @click="handleDownload"
          >
            <i class="fa-solid fa-download"></i>
            <span class="hidden sm:inline">{{ isDownloading ? "다운로드 중..." : "다운로드" }}</span>
          </button>

          <!-- Close button -->
          <button
            type="button"
            class="inline-flex h-8 w-8 sm:h-9 sm:w-9 items-center justify-center rounded-xl border border-slate-700 bg-slate-800 text-slate-300 transition hover:bg-rose-500/20 hover:text-rose-300 active:scale-95"
            title="닫기"
            aria-label="닫기"
            @click="handleClose"
          >
            <i class="fa-solid fa-xmark text-sm"></i>
          </button>
        </div>
      </header>

      <!-- Main Body -->
      <div class="flex min-h-0 flex-1 flex-col lg:flex-row">
        <!-- Left/Center: Video / Image Stage -->
        <section
          class="relative flex min-h-0 w-full flex-col items-center justify-center bg-black p-2 sm:p-4 lg:flex-1"
          :class="isMobileSidebarOpen ? 'max-h-[45vh] shrink-0 lg:max-h-none' : 'flex-1'"
          @touchstart.passive="onImageStageTouchStart"
          @touchend.passive="onImageStageTouchEnd"
        >
          <!-- Resume Toast Banner -->
          <div
            v-if="showResumeToast"
            class="absolute left-3 right-3 sm:left-4 sm:right-auto top-3 z-20 flex flex-wrap items-center gap-2 sm:gap-3 rounded-2xl border border-blue-400/40 bg-slate-900/95 px-3.5 py-2 text-xs font-semibold text-blue-100 shadow-2xl"
          >
            <i class="fa-solid fa-rotate-right text-blue-400"></i>
            <span
              >이전에 시청하던 <strong>{{ formatDurationClock(resumedFromSeconds) }}</strong> 위치부터 이어서
              재생합니다.</span
            >
            <button
              type="button"
              class="rounded-lg bg-blue-600 px-2.5 py-1 text-[11px] font-bold text-white transition hover:bg-blue-500"
              @click="restartFromBeginning"
            >
              처음부터 보기
            </button>
            <button type="button" class="ml-auto text-slate-400 hover:text-white" @click="showResumeToast = false">
              <i class="fa-solid fa-xmark"></i>
            </button>
          </div>

          <!-- Codec / Playback Error Fallback -->
          <div
            v-if="playbackError"
            data-testid="theater-playback-error"
            class="flex max-w-lg flex-col items-center justify-center rounded-3xl border border-amber-400/30 bg-slate-900/95 p-6 sm:p-8 text-center shadow-2xl"
          >
            <div class="flex h-14 w-14 items-center justify-center rounded-full bg-amber-500/20 text-amber-300">
              <i class="fa-solid fa-triangle-exclamation text-xl"></i>
            </div>
            <h3 class="mt-3 text-base font-extrabold text-white">재생 안내</h3>
            <p class="mt-2 text-xs leading-5 text-slate-300">
              {{ playbackError }}
            </p>
            <div class="mt-5 flex flex-wrap items-center justify-center gap-2.5">
              <button
                type="button"
                data-testid="theater-retry-btn"
                class="inline-flex items-center gap-2 rounded-2xl bg-emerald-600 px-4 py-2.5 text-xs font-bold text-white transition hover:bg-emerald-500"
                @click="retryVideoPlayback"
              >
                <i class="fa-solid fa-rotate-right"></i>
                <span>다시 시도</span>
              </button>
              <button
                type="button"
                class="inline-flex items-center gap-2 rounded-2xl bg-blue-600 px-4 py-2.5 text-xs font-bold text-white transition hover:bg-blue-500"
                @click="handleDownload"
              >
                <i class="fa-solid fa-download"></i>
                <span>원본 다운로드 ({{ currentItem.sizeLabel }})</span>
              </button>
              <button
                type="button"
                class="inline-flex items-center gap-2 rounded-2xl border border-slate-700 bg-slate-800 px-4 py-2.5 text-xs font-bold text-slate-200 transition hover:bg-slate-700"
                @click="handleGoToOriginalFolder"
              >
                <i class="fa-regular fa-folder-open"></i>
                <span>원본 폴더로 이동</span>
              </button>
            </div>
          </div>

          <!-- Image Item in Collection -->
          <div
            v-else-if="isImageItem"
            ref="theaterImageShellRef"
            data-testid="theater-image-shell"
            class="player-fullscreen-shell relative flex min-h-0 flex-1 w-full flex-col items-center justify-center"
            :class="isFullscreen ? 'h-full overflow-hidden bg-black' : ''"
          >
            <div
              class="rotatable-media-stage relative flex min-h-0 flex-1 w-full items-center justify-center overflow-hidden"
            >
              <button
                v-if="hasPrevItem"
                type="button"
                data-testid="theater-image-prev"
                class="absolute left-2 top-1/2 z-20 flex h-10 w-10 -translate-y-1/2 items-center justify-center rounded-full border border-white/15 bg-slate-900/90 text-white shadow-xl transition hover:bg-blue-600 sm:left-4"
                title="이전 항목 (←)"
                aria-label="이전 항목"
                @click.stop="playPlaylistIndex(currentIndex - 1)"
              >
                <i class="fa-solid fa-chevron-left"></i>
              </button>
              <img
                :key="`${currentItem.id}:${streamRetryCount}:${refreshedStreamUrl}`"
                :src="streamUrl"
                :alt="currentItem.name"
                class="rotatable-media-content max-h-full max-w-full rounded-2xl object-contain shadow-2xl cursor-pointer"
                :style="imageRotationStyle"
                @dblclick="toggleFullscreen"
                @error="onVideoError"
              />
              <button
                v-if="hasNextItem"
                type="button"
                data-testid="theater-image-next"
                class="absolute right-2 top-1/2 z-20 flex h-10 w-10 -translate-y-1/2 items-center justify-center rounded-full border border-white/15 bg-slate-900/90 text-white shadow-xl transition hover:bg-blue-600 sm:right-4"
                title="다음 항목 (→)"
                aria-label="다음 항목"
                @click.stop="playPlaylistIndex(currentIndex + 1)"
              >
                <i class="fa-solid fa-chevron-right"></i>
              </button>
            </div>

            <!-- Image Item Quick Bar (Prev/Next + Rotate + Fullscreen) -->
            <div
              data-testid="theater-image-controls"
              class="flex shrink-0 flex-wrap items-center justify-center gap-2 rounded-2xl border border-slate-800 bg-slate-900/95 px-3 py-1.5 text-xs"
              :class="isFullscreen ? 'fullscreen-controls-dock w-fit shadow-2xl' : 'mt-2'"
            >
              <template v-if="playlistItems.length > 1">
                <button
                  type="button"
                  class="inline-flex items-center gap-1 rounded-xl bg-slate-800 px-3 py-1.5 font-bold text-slate-200 transition hover:bg-slate-700 disabled:opacity-40"
                  :disabled="!hasPrevItem"
                  @click="playPlaylistIndex(currentIndex - 1)"
                >
                  <i class="fa-solid fa-backward-step"></i>
                  <span>이전</span>
                </button>
                <span class="font-mono text-[11px] font-bold text-slate-300">
                  {{ currentIndex + 1 }} / {{ playlistItems.length }}
                </span>
                <button
                  type="button"
                  class="inline-flex items-center gap-1 rounded-xl bg-slate-800 px-3 py-1.5 font-bold text-slate-200 transition hover:bg-slate-700 disabled:opacity-40"
                  :disabled="!hasNextItem"
                  @click="playPlaylistIndex(currentIndex + 1)"
                >
                  <span>다음</span>
                  <i class="fa-solid fa-forward-step"></i>
                </button>
              </template>

              <button
                type="button"
                data-testid="theater-image-rotate-btn"
                class="inline-flex min-h-[34px] items-center justify-center gap-1 rounded-xl border px-2.5 py-1.5 font-bold transition-colors"
                :class="
                  mediaRotationDeg !== 0
                    ? 'border-blue-500/50 bg-blue-500/20 text-blue-300'
                    : 'border-slate-700 bg-slate-800 text-slate-200 hover:bg-slate-700'
                "
                title="화면 90도 회전 (R)"
                aria-label="화면 회전"
                @click="rotateMediaRight"
              >
                <i class="fa-solid fa-rotate-right"></i>
                <span v-if="mediaRotationDeg !== 0" class="text-[11px] font-mono">{{ mediaRotationDeg }}°</span>
              </button>

              <button
                type="button"
                data-testid="theater-image-fullscreen-btn"
                class="inline-flex min-h-[34px] items-center justify-center gap-1 rounded-xl border border-slate-700 bg-slate-800 px-2.5 py-1.5 font-bold text-slate-200 transition-colors hover:bg-slate-700"
                title="전체화면 (F)"
                aria-label="전체화면"
                @click="toggleFullscreen"
              >
                <i :class="isFullscreen ? 'fa-solid fa-compress' : 'fa-solid fa-expand'"></i>
              </button>
            </div>
          </div>

          <!-- Video Streaming Element + Persistent Dock Shell (Container Fullscreen Target) -->
          <div
            v-else
            ref="theaterPlayerShellRef"
            data-testid="theater-player-shell"
            class="player-fullscreen-shell flex min-h-0 flex-1 w-full flex-col items-center justify-center"
            :class="isFullscreen ? 'relative h-full overflow-hidden bg-black' : ''"
            @pointermove="handleTheaterShellPointerMove"
          >
            <div
              v-if="streamUrl"
              class="rotatable-media-stage relative flex min-h-0 flex-1 w-full items-center justify-center overflow-hidden bg-black isolate"
              :class="[
                isFullscreen ? 'max-w-none rounded-none' : 'max-w-6xl rounded-2xl',
                mediaRotationDeg === 0 && '[transform:translateZ(0)]',
              ]"
            >
              <video
                ref="videoRef"
                :key="`${currentItem.id}:${streamRetryCount}:${refreshedStreamUrl}`"
                :src="streamUrl"
                :controls="isIosNativeFullscreen"
                playsinline
                webkit-playsinline
                preload="auto"
                class="rotatable-media-content max-h-full max-w-full w-full h-full bg-black object-contain shadow-2xl cursor-pointer"
                :class="mediaRotationDeg === 0 ? '[transform:translateZ(0)]' : ''"
                :style="videoRotationStyle"
                @click="handleTheaterVideoClick"
                @dblclick="toggleFullscreen"
                @loadedmetadata="onLoadedMetadata"
                @durationchange="onDurationChange"
                @loadeddata="onCanPlay"
                @canplay="onCanPlay"
                @progress="onVideoProgress"
                @waiting="onWaiting"
                @playing="onPlaying"
                @emptied="onEmptied"
                @timeupdate="onTimeUpdate"
                @play="onPlay"
                @pause="onPause"
                @ended="onEnded"
                @webkitbeginfullscreen="
                  isIosNativeFullscreen = true;
                  isFullscreen = true;
                  clearTheaterFullscreenHideTimer();
                  hideTheaterStageOverlay();
                  isFullscreenControlsVisible = true;
                "
                @webkitendfullscreen="
                  isIosNativeFullscreen = false;
                  syncNativeFullscreen();
                "
                @error="onVideoError"
              >
                <track
                  v-for="track in availableSubtitleTracks"
                  :key="track.id"
                  kind="subtitles"
                  :label="track.label"
                  :src="track.blobUrl"
                  :default="activeSubtitleId === track.id"
                />
              </video>

              <!-- Large Center Tap-to-Play/Pause Overlay -->
              <div
                v-if="showTheaterCenterAction"
                class="pointer-events-none absolute inset-0 z-10 flex items-center justify-center"
              >
                <button
                  type="button"
                  :data-testid="isPlaying ? 'theater-center-pause' : 'theater-center-play'"
                  :aria-label="isPlaying ? '영상 일시정지' : '영상 재생'"
                  class="pointer-events-auto flex h-16 w-16 items-center justify-center rounded-full bg-blue-600/95 text-white shadow-2xl ring-2 ring-white/25 transition-colors hover:bg-blue-500 active:scale-95"
                  @click.stop="handleTheaterCenterPlayPauseClick"
                >
                  <i :class="isPlaying ? 'fa-solid fa-pause text-2xl' : 'fa-solid fa-play ml-1 text-2xl'"></i>
                </button>
              </div>

              <div
                v-if="isBuffering && !playbackError"
                data-testid="theater-buffering-indicator"
                class="pointer-events-none absolute inset-0 flex items-center justify-center"
              >
                <div
                  class="flex h-12 w-12 items-center justify-center rounded-full bg-slate-900/90 text-blue-400 shadow-lg"
                >
                  <i class="fa-solid fa-spinner fa-spin text-lg"></i>
                </div>
              </div>
            </div>

            <!-- Always-Visible Persistent Playback Dock Under Player (auto-hides in fullscreen after 3s) -->
            <div
              v-if="!playbackError && !isImageItem"
              data-testid="theater-video-controls"
              :data-controls-hidden="
                isFullscreen && !isIosNativeFullscreen && !isFullscreenControlsVisible ? 'true' : 'false'
              "
              class="flex max-w-6xl shrink-0 flex-col gap-1.5 rounded-2xl border border-slate-800 bg-slate-900/95 px-2.5 sm:px-4 pt-2 pb-[calc(0.5rem+env(safe-area-inset-bottom,0px))] sm:py-2.5 text-xs isolate"
              :class="
                isFullscreen && !isIosNativeFullscreen
                  ? [
                      'fullscreen-controls-dock w-[calc(100%-1rem)] sm:w-[calc(100%-1.5rem)] shadow-2xl',
                      !isFullscreenControlsVisible && 'fullscreen-controls-dock--hidden',
                    ]
                  : 'mt-2 w-full'
              "
              @touchstart.stop="onTheaterControlsTouchStart"
              @touchend.stop="onTheaterControlsTouchEnd"
              @touchcancel.stop="onTheaterControlsTouchEnd"
              @pointerenter="onTheaterControlsPointerEnter"
              @pointerleave="onTheaterControlsPointerLeave"
            >
              <!-- Wide Touch-Friendly Seek Bar -->
              <div class="flex items-center gap-2.5">
                <div class="relative flex h-9 flex-1 items-center">
                  <div class="pointer-events-none relative h-2 w-full overflow-hidden rounded-full bg-slate-700/80">
                    <div
                      data-testid="theater-buffered-bar"
                      class="absolute inset-y-0 left-0 bg-slate-500/60"
                      :style="{ width: `${bufferedPercent}%` }"
                    ></div>
                    <div class="absolute inset-y-0 left-0 bg-blue-500" :style="{ width: `${progressPercent}%` }"></div>
                  </div>
                  <input
                    type="range"
                    data-testid="theater-seek-bar"
                    aria-label="재생 위치 탐색"
                    min="0"
                    :max="effectiveDuration || 1"
                    step="0.5"
                    :value="displayedTime"
                    :disabled="effectiveDuration <= 0"
                    class="persistent-video-range absolute inset-0 h-full w-full cursor-pointer"
                    @pointerdown="onScrubStart"
                    @pointerup="onScrubEnd"
                    @pointercancel="onScrubEnd"
                    @touchend="onScrubEnd"
                    @input="onScrubInput"
                    @change="onScrubCommit"
                  />
                </div>

                <span
                  data-testid="theater-time-clock"
                  class="shrink-0 whitespace-nowrap font-mono tabular-nums text-[11px] font-bold text-slate-300"
                >
                  {{ formatDurationClock(displayedTime) }} / {{ formatDurationClock(effectiveDuration) }}
                </span>
              </div>

              <!-- Controls Row (large touch targets, wrapped on mobile) -->
              <div class="flex flex-wrap items-center justify-between gap-1.5 sm:gap-2">
                <div class="flex shrink-0 items-center gap-1 sm:gap-1.5">
                  <button
                    type="button"
                    class="inline-flex min-h-[38px] items-center gap-1 rounded-xl bg-slate-800 px-2 sm:px-2.5 py-1.5 font-bold text-slate-200 transition-colors hover:bg-slate-700 disabled:opacity-40"
                    :disabled="!hasPrevItem"
                    title="이전 콘텐츠"
                    @click="playPlaylistIndex(currentIndex - 1)"
                  >
                    <i class="fa-solid fa-backward-step"></i>
                    <span class="hidden sm:inline">이전</span>
                  </button>

                  <button
                    type="button"
                    class="inline-flex min-h-[38px] items-center gap-1 rounded-xl bg-slate-800 px-2 sm:px-2.5 py-1.5 font-bold text-slate-200 transition-colors hover:bg-slate-700"
                    title="10초 뒤로 (← / J)"
                    @click="seekBy(-10)"
                  >
                    <i class="fa-solid fa-rotate-left"></i>
                    <span>-10초</span>
                  </button>

                  <button
                    type="button"
                    data-testid="theater-play-pause-btn"
                    class="inline-flex min-h-[38px] min-w-[76px] sm:min-w-[84px] items-center justify-center gap-1.5 rounded-xl bg-blue-600 px-2.5 sm:px-3.5 py-1.5 font-extrabold text-white transition-colors hover:bg-blue-500"
                    title="재생/일시정지 (Space / K)"
                    @click="togglePlayPause"
                  >
                    <i :class="isPlaying ? 'fa-solid fa-pause' : 'fa-solid fa-play'"></i>
                    <span>{{ isPlaying ? "일시정지" : "재생" }}</span>
                  </button>

                  <button
                    type="button"
                    class="inline-flex min-h-[38px] items-center gap-1 rounded-xl bg-slate-800 px-2 sm:px-2.5 py-1.5 font-bold text-slate-200 transition-colors hover:bg-slate-700"
                    title="10초 앞으로 (→ / L)"
                    @click="seekBy(10)"
                  >
                    <span>+10초</span>
                    <i class="fa-solid fa-rotate-right"></i>
                  </button>

                  <button
                    type="button"
                    class="inline-flex min-h-[38px] items-center gap-1 rounded-xl bg-slate-800 px-2 sm:px-2.5 py-1.5 font-bold text-slate-200 transition-colors hover:bg-slate-700 disabled:opacity-40"
                    :disabled="!hasNextItem"
                    title="다음 콘텐츠"
                    @click="playPlaylistIndex(currentIndex + 1)"
                  >
                    <span class="hidden sm:inline">다음</span>
                    <i class="fa-solid fa-forward-step"></i>
                  </button>
                </div>

                <div class="flex shrink-0 items-center gap-1 sm:gap-2">
                  <!-- Hover-Left Volume Slider + Mute Toggle -->
                  <div
                    data-testid="theater-volume-control"
                    class="group relative flex items-center"
                    @pointerenter="onTheaterVolumeEnter"
                    @pointerleave="onTheaterVolumeLeave"
                    @mouseenter="onTheaterVolumeEnter"
                    @mouseleave="onTheaterVolumeLeave"
                    @focusin="onTheaterVolumeFocusIn"
                    @focusout="onTheaterVolumeFocusOut"
                  >
                    <div
                      data-testid="theater-volume-slider-wrap"
                      :data-open="isVolumeOpen ? 'true' : 'false'"
                      class="flex items-center overflow-hidden transition-all duration-200"
                      :class="isVolumeOpen ? 'mr-1.5 w-20 opacity-100 sm:w-24' : 'w-0 opacity-0 pointer-events-none'"
                    >
                      <div
                        class="flex h-[38px] w-full items-center rounded-xl border border-slate-700 bg-slate-800 px-2"
                      >
                        <input
                          type="range"
                          data-testid="theater-volume-slider"
                          aria-label="음량 조절"
                          min="0"
                          max="1"
                          step="0.05"
                          :value="displayedVolume"
                          class="volume-video-range h-4 w-full cursor-pointer"
                          @pointerdown="onTheaterVolumeDragStart"
                          @pointerup="onTheaterVolumeDragEnd"
                          @pointercancel="onTheaterVolumeDragEnd"
                          @input="setTheaterVolume($event.target.value)"
                          @change="
                            setTheaterVolume($event.target.value);
                            onTheaterVolumeDragEnd();
                          "
                        />
                      </div>
                    </div>

                    <button
                      type="button"
                      data-testid="theater-mute-btn"
                      class="inline-flex min-h-[38px] items-center justify-center gap-1 rounded-xl border px-2.5 py-1.5 font-bold transition-colors"
                      :class="
                        isMuted || displayedVolume <= 0
                          ? 'border-rose-500/50 bg-rose-500/20 text-rose-300'
                          : 'border-slate-700 bg-slate-800 text-slate-200 hover:bg-slate-700'
                      "
                      title="음소거 (M)"
                      aria-label="음소거"
                      @click="toggleMute"
                    >
                      <i :class="volumeIconClass"></i>
                    </button>
                  </div>

                  <!-- Playback Speed -->
                  <div
                    class="flex min-h-[38px] items-center gap-1 rounded-xl border border-slate-700 bg-slate-800 px-2 py-1"
                  >
                    <span class="hidden sm:inline text-[11px] text-slate-400">배속</span>
                    <select
                      :value="playbackRate"
                      class="bg-transparent text-xs font-extrabold text-white focus:outline-none"
                      @focus="onTheaterSelectFocus"
                      @blur="onTheaterSelectBlur"
                      @change="setPlaybackSpeed(Number($event.target.value))"
                    >
                      <option
                        v-for="rate in playbackRateOptions"
                        :key="rate"
                        :value="rate"
                        class="bg-slate-900 text-white"
                      >
                        {{ rate }}x
                      </option>
                    </select>
                  </div>

                  <!-- Repeat Toggle -->
                  <button
                    type="button"
                    class="inline-flex min-h-[38px] items-center gap-1 rounded-xl border px-2.5 py-1.5 font-bold transition-colors"
                    :class="
                      isRepeat
                        ? 'border-blue-500/50 bg-blue-500/20 text-blue-300'
                        : 'border-slate-700 bg-slate-800 text-slate-300 hover:bg-slate-700'
                    "
                    title="현재 동영상 반복 재생"
                    @click="isRepeat = !isRepeat"
                  >
                    <i class="fa-solid fa-repeat"></i>
                    <span class="hidden md:inline">반복</span>
                  </button>

                  <!-- Auto-Next Toggle -->
                  <button
                    type="button"
                    class="inline-flex min-h-[38px] items-center gap-1 rounded-xl border px-2.5 py-1.5 font-bold transition-colors"
                    :class="
                      mediaPhotoStore.preferences.autoPlayNext
                        ? 'border-emerald-500/50 bg-emerald-500/20 text-emerald-300'
                        : 'border-slate-700 bg-slate-800 text-slate-300 hover:bg-slate-700'
                    "
                    title="다음 동영상 자동 연속 재생"
                    @click="
                      mediaPhotoStore.updatePreferences({ autoPlayNext: !mediaPhotoStore.preferences.autoPlayNext })
                    "
                  >
                    <i class="fa-solid fa-forward"></i>
                    <span class="hidden md:inline">연속 재생</span>
                  </button>

                  <!-- Subtitle Loader -->
                  <input
                    ref="subtitleInputRef"
                    type="file"
                    accept=".srt,.vtt"
                    class="hidden"
                    @change="handleLocalSubtitleSelect"
                  />
                  <button
                    type="button"
                    class="inline-flex min-h-[38px] items-center gap-1 rounded-xl border border-slate-700 bg-slate-800 px-2.5 py-1.5 font-bold text-slate-200 transition-colors hover:bg-slate-700"
                    title="자막 파일(.srt, .vtt) 불러오기"
                    @click="subtitleInputRef?.click()"
                  >
                    <i class="fa-regular fa-closed-captioning"></i>
                    <span class="hidden md:inline">
                      {{
                        availableSubtitleTracks.length > 0 ? `자막 (${availableSubtitleTracks.length})` : "자막 추가"
                      }}
                    </span>
                  </button>

                  <!-- Rotate Toggle -->
                  <button
                    type="button"
                    data-testid="theater-rotate-btn"
                    class="inline-flex min-h-[38px] items-center justify-center gap-1 rounded-xl border px-2.5 py-1.5 font-bold transition-colors"
                    :class="
                      mediaRotationDeg !== 0
                        ? 'border-blue-500/50 bg-blue-500/20 text-blue-300'
                        : 'border-slate-700 bg-slate-800 text-slate-200 hover:bg-slate-700'
                    "
                    title="화면 90도 회전 (R)"
                    aria-label="화면 회전"
                    @click="rotateMediaRight"
                  >
                    <i class="fa-solid fa-rotate-right"></i>
                    <span v-if="mediaRotationDeg !== 0" class="text-[11px] font-mono">{{ mediaRotationDeg }}°</span>
                  </button>

                  <!-- Fullscreen Toggle -->
                  <button
                    type="button"
                    data-testid="theater-fullscreen-btn"
                    class="inline-flex min-h-[38px] items-center justify-center gap-1 rounded-xl border border-slate-700 bg-slate-800 px-2.5 py-1.5 font-bold text-slate-200 transition-colors hover:bg-slate-700"
                    title="전체화면 (F)"
                    aria-label="전체화면"
                    @click="toggleFullscreen"
                  >
                    <i :class="isFullscreen ? 'fa-solid fa-compress' : 'fa-solid fa-expand'"></i>
                  </button>
                </div>
              </div>
            </div>
          </div>
        </section>

        <!-- Right Sidebar: Playlist Queue / File Info / Collections -->
        <aside
          class="w-full min-h-0 flex-1 flex-col border-t border-slate-800 bg-slate-900/95 lg:w-[360px] lg:flex-none lg:border-l lg:border-t-0"
          :class="isMobileSidebarOpen ? 'flex max-h-[48vh] lg:max-h-none' : 'hidden lg:flex'"
        >
          <!-- Sidebar Tabs -->
          <div class="grid grid-cols-3 border-b border-slate-800 p-1.5 text-xs font-bold shrink-0">
            <button
              type="button"
              class="rounded-xl py-2 transition"
              :class="activePanelTab === 'queue' ? 'bg-blue-600 text-white' : 'text-slate-400 hover:text-slate-200'"
              @click="activePanelTab = 'queue'"
            >
              재생목록 ({{ playlistItems.length }})
            </button>
            <button
              type="button"
              class="rounded-xl py-2 transition"
              :class="
                activePanelTab === 'collections' ? 'bg-blue-600 text-white' : 'text-slate-400 hover:text-slate-200'
              "
              @click="activePanelTab = 'collections'"
            >
              컬렉션 담기
            </button>
            <button
              type="button"
              class="rounded-xl py-2 transition"
              :class="activePanelTab === 'info' ? 'bg-blue-600 text-white' : 'text-slate-400 hover:text-slate-200'"
              @click="activePanelTab = 'info'"
            >
              상세 정보
            </button>
          </div>

          <!-- Tab 1: Up Next / Playlist Queue -->
          <div v-if="activePanelTab === 'queue'" class="min-h-0 flex-1 space-y-2 overflow-y-auto p-3">
            <div v-if="nextItem" class="mb-3 rounded-2xl border border-blue-500/30 bg-blue-500/10 p-3">
              <div class="flex items-center justify-between text-[11px] font-bold text-blue-300">
                <span>다음 재생 예정</span>
                <button type="button" class="underline hover:text-white" @click="playPlaylistIndex(currentIndex + 1)">
                  지금 재생 →
                </button>
              </div>
              <p class="mt-1 truncate text-xs font-extrabold text-white">{{ nextItem.name }}</p>
            </div>

            <div
              v-for="(item, idx) in playlistItems"
              :key="item.id"
              class="group flex cursor-pointer items-center gap-3 rounded-2xl border p-2 transition"
              :class="
                String(item.id) === String(currentItem.id)
                  ? 'border-blue-500/60 bg-blue-500/15'
                  : 'border-slate-800/80 bg-slate-900/60 hover:border-slate-700 hover:bg-slate-800/70'
              "
              @click="playPlaylistIndex(idx)"
            >
              <div class="relative h-14 w-24 shrink-0 overflow-hidden rounded-xl bg-slate-800">
                <img
                  v-if="thumbnailMap[String(item.id)]"
                  :src="thumbnailMap[String(item.id)]"
                  :alt="item.name"
                  class="h-full w-full object-cover"
                />
                <div v-else class="flex h-full w-full items-center justify-center text-slate-500">
                  <i :class="item.mediaKind === 'image' ? 'fa-regular fa-image' : 'fa-solid fa-film'"></i>
                </div>
                <span
                  v-if="item.durationLabel"
                  class="absolute bottom-1 right-1 rounded bg-black/80 px-1.5 py-0.5 text-[10px] font-bold text-white"
                >
                  {{ item.durationLabel }}
                </span>
                <div v-if="item.progressPercent > 0" class="absolute inset-x-0 bottom-0 h-1 bg-slate-700">
                  <div class="h-full bg-blue-500" :style="{ width: `${item.progressPercent}%` }"></div>
                </div>
              </div>

              <div class="min-w-0 flex-1">
                <p
                  class="truncate text-xs font-bold"
                  :class="String(item.id) === String(currentItem.id) ? 'text-blue-300' : 'text-slate-100'"
                >
                  {{ idx + 1 }}. {{ item.displayTitle || item.name }}
                </p>
                <div class="mt-1 flex items-center gap-2 text-[11px] text-slate-400">
                  <span>{{ item.sizeLabel }}</span>
                  <span v-if="item.completed" class="text-emerald-400">· 시청 완료</span>
                  <span v-else-if="item.progressPercent > 0" class="text-blue-400">· {{ item.progressPercent }}%</span>
                </div>
              </div>
            </div>
          </div>

          <!-- Tab 2: Collections Assignment -->
          <div v-else-if="activePanelTab === 'collections'" class="min-h-0 flex-1 space-y-3 overflow-y-auto p-4">
            <p class="text-xs text-slate-400">
              원본 파일을 복제하지 않고 원하는 미디어 컬렉션에 담아 연속 재생할 수 있습니다.
            </p>

            <div class="flex gap-2">
              <input
                v-model="newCollectionName"
                type="text"
                placeholder="새 컬렉션 이름 입력..."
                class="min-w-0 flex-1 rounded-xl border border-slate-700 bg-slate-800 px-3 py-2 text-xs text-white placeholder-slate-400 focus:border-blue-500 focus:outline-none"
                @keyup.enter="handleQuickCreateCollection"
              />
              <button
                type="button"
                class="shrink-0 rounded-xl bg-blue-600 px-3 py-2 text-xs font-bold text-white transition hover:bg-blue-500"
                @click="handleQuickCreateCollection"
              >
                + 생성 후 추가
              </button>
            </div>

            <div
              v-if="collections.length === 0"
              class="rounded-2xl border border-dashed border-slate-700 p-6 text-center text-xs text-slate-400"
            >
              아직 생성된 미디어 컬렉션이 없습니다.
            </div>

            <div v-else class="space-y-2">
              <label
                v-for="col in collections"
                :key="col.id"
                class="flex cursor-pointer items-center justify-between rounded-2xl border border-slate-800 bg-slate-800/50 px-3.5 py-2.5 transition hover:border-slate-700"
              >
                <div class="min-w-0">
                  <p class="truncate text-xs font-bold text-white">{{ col.name }}</p>
                  <p class="text-[11px] text-slate-400">항목 {{ col.itemCount }}개</p>
                </div>
                <input
                  type="checkbox"
                  class="h-4 w-4 rounded border-slate-600 text-blue-600 focus:ring-blue-500"
                  :checked="isItemInCollection(col)"
                  @change="toggleCollectionMembership(col)"
                />
              </label>
            </div>
          </div>

          <!-- Tab 3: Detailed File Metadata -->
          <div v-else class="min-h-0 flex-1 space-y-3 overflow-y-auto p-4 text-xs">
            <div class="rounded-2xl border border-slate-800 bg-slate-800/40 p-3.5 space-y-2.5">
              <div class="flex justify-between gap-2">
                <span class="text-slate-400">파일명</span>
                <span class="font-bold text-white text-right break-all">{{ currentItem.name }}</span>
              </div>
              <div class="flex justify-between gap-2">
                <span class="text-slate-400">형식</span>
                <span class="font-bold text-white">{{ (currentItem.extension || "-").toUpperCase() }}</span>
              </div>
              <div class="flex justify-between gap-2">
                <span class="text-slate-400">용량</span>
                <span class="font-bold text-white">{{ currentItem.sizeLabel }}</span>
              </div>
              <div v-if="currentItem.width && currentItem.height" class="flex justify-between gap-2">
                <span class="text-slate-400">해상도</span>
                <span class="font-bold text-white"
                  >{{ currentItem.width }} × {{ currentItem.height }} ({{ currentItem.resolutionLabel }})</span
                >
              </div>
              <div v-if="duration || currentItem.durationSeconds" class="flex justify-between gap-2">
                <span class="text-slate-400">재생시간</span>
                <span class="font-bold text-white">{{
                  formatDurationClock(duration || currentItem.durationSeconds)
                }}</span>
              </div>
              <div class="flex justify-between gap-2">
                <span class="text-slate-400">시청 진행률</span>
                <span class="font-bold text-blue-400">{{ currentItem.progressPercent || 0 }}%</span>
              </div>
              <div class="flex justify-between gap-2">
                <span class="text-slate-400">원본 위치</span>
                <span class="font-bold text-amber-300 text-right">{{ currentItem.folderPathLabel }}</span>
              </div>
              <div class="flex justify-between gap-2">
                <span class="text-slate-400">추가일</span>
                <span class="font-bold text-white">{{ currentItem.uploadDateLabel }}</span>
              </div>
            </div>

            <div class="flex flex-col gap-2 pt-1">
              <button
                v-if="!currentItem.completed"
                type="button"
                class="w-full rounded-xl border border-emerald-500/40 bg-emerald-500/15 py-2 font-bold text-emerald-300 transition hover:bg-emerald-500/25"
                @click="mediaPhotoStore.markVideoCompleted(currentItem.id)"
              >
                <i class="fa-solid fa-check mr-1.5"></i>시청 완료로 표시
              </button>
              <button
                v-if="currentItem.progressPercent > 0 || currentItem.completed"
                type="button"
                class="w-full rounded-xl border border-slate-700 bg-slate-800 py-2 font-bold text-slate-300 transition hover:bg-slate-700"
                @click="mediaPhotoStore.markVideoUnwatched(currentItem.id)"
              >
                <i class="fa-solid fa-rotate-left mr-1.5"></i>시청 기록 초기화 (미시청 상태로)
              </button>
            </div>
          </div>
        </aside>
      </div>
    </div>
  </Teleport>
</template>
<style scoped src="./MediaTheaterModal.css"></style>
