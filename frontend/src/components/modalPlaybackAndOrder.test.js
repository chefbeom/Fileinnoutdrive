import { mount, flushPromises, DOMWrapper } from "@vue/test-utils";
import { nextTick, reactive } from "vue";
import { beforeEach, describe, expect, it, vi } from "vitest";
import FilePreviewModal from "./FilePreviewModal.vue";
import MediaTheaterModal from "./media/MediaTheaterModal.vue";
import PhotoLightboxModal from "./photos/PhotoLightboxModal.vue";
import { MODAL_HISTORY_KEY } from "@/utils/modalBackHistory.js";

const mockRouterPush = vi.fn().mockResolvedValue(undefined);

vi.mock("vue-router", () => ({
  useRouter: () => ({ push: mockRouterPush }),
}));

const mockFileStore = reactive({
  getFolderPath: () => [],
  recordFileAccess: vi.fn(),
  fetchTextPreviewFor: vi.fn().mockResolvedValue({ content: "hello", truncated: false }),
  refreshAll: vi.fn().mockResolvedValue(undefined),
});

vi.mock("@/stores/useFileStore.js", () => ({
  useFileStore: () => mockFileStore,
}));

const { mockMediaPhotoStore, mockRefreshEncryptedStreamUrl } = vi.hoisted(() => ({
  mockMediaPhotoStore: null,
  mockRefreshEncryptedStreamUrl: vi.fn(),
}));
void mockMediaPhotoStore;

const storeState = reactive({
  preferences: {
    autoPlayNext: true,
    autoLoadSubtitles: false,
    defaultPlaybackRate: 1.0,
    enableContinueWatching: true,
    slideshowIntervalSec: 5,
  },
  candidateVideoById: new Map(),
  candidatePhotoById: new Map(),
  videoById: new Map(),
  photoById: new Map(),
  allPhotos: [],
  resolvedMediaCollections: [],
  resolvedPhotoAlbums: [],
  getMediaItemById(id) {
    const key = String(id ?? "");
    return (
      this.candidateVideoById.get(key) ||
      this.candidatePhotoById.get(key) ||
      this.videoById.get(key) ||
      this.photoById.get(key) ||
      null
    );
  },
  ensureCatalogLoaded: vi.fn().mockResolvedValue(undefined),
  recordVideoMetadata: vi.fn(),
  recordWatchProgress: vi.fn(),
  markVideoCompleted: vi.fn(),
  markVideoUnwatched: vi.fn(),
  toggleMediaFavorite: vi.fn(),
  togglePhotoFavorite: vi.fn(),
  excludePhotoFiles: vi.fn(),
  updatePreferences: vi.fn(),
  openTheater: vi.fn(),
  closeTheater: vi.fn(),
  minimizeToMiniPlayer: vi.fn(),
  openPhotoLightbox: vi.fn(),
  closePhotoLightbox: vi.fn(),
  navigateToOriginalFolder: vi.fn().mockResolvedValue(undefined),
  createMediaCollection: vi.fn(),
  addItemsToMediaCollection: vi.fn(),
  removeItemsFromMediaCollection: vi.fn(),
  createPhotoAlbum: vi.fn(),
  addPhotosToAlbum: vi.fn(),
  removePhotosFromAlbum: vi.fn(),
  recordPhotoMetadata: vi.fn(),
});

vi.mock("@/stores/useMediaPhotoStore.js", () => ({
  useMediaPhotoStore: () => storeState,
  convertSrtToVtt: (s) => s,
  formatDurationClock: (sec) => {
    const s = Math.max(0, Math.floor(Number(sec || 0)));
    return `${String(Math.floor(s / 60)).padStart(2, "0")}:${String(s % 60).padStart(2, "0")}`;
  },
}));

vi.mock("@/api/filesApi.js", () => ({
  downloadFileAsset: vi.fn().mockResolvedValue(undefined),
  fetchFileVersions: vi.fn().mockResolvedValue([]),
  restoreFileVersion: vi.fn().mockResolvedValue(undefined),
}));

vi.mock("@/utils/fileThumbnailCache.js", () => ({
  getCachedFileThumbnailUrl: () => "",
  loadFileThumbnailUrl: vi.fn().mockResolvedValue(""),
  resumeThumbnailQueue: vi.fn(),
  suspendThumbnailQueue: vi.fn(),
}));

vi.mock("@/utils/fileMediaUrl.js", () => ({
  isEncryptedVaultFile: (file) => Boolean(file?.isVaultSpace || file?.encrypted),
  refreshEncryptedStreamUrl: mockRefreshEncryptedStreamUrl,
  resolveFilePlaybackUrl: (file) => file?.downloadUrl || (file?.id ? `/api/file/preview/${file.id}` : ""),
  resolveFileThumbnailFallbackUrl: () => "",
}));

describe("Modal playback, ordering & mobile touch guarantees", () => {
  let mockHistory;

  beforeEach(() => {
    mockHistory = {
      state: {},
      pushState: vi.fn((state) => {
        mockHistory.state = state;
      }),
      replaceState: vi.fn((state) => {
        mockHistory.state = state;
      }),
      back: vi.fn(),
    };
    vi.stubGlobal("history", mockHistory);
    document.body.style.overflow = "";
    storeState.candidateVideoById = new Map();
    storeState.candidatePhotoById = new Map();
    storeState.videoById = new Map();
    storeState.photoById = new Map();
    storeState.allPhotos = [];
    storeState.openTheater.mockClear();
    storeState.closeTheater.mockClear();
    storeState.openPhotoLightbox.mockClear();
    storeState.closePhotoLightbox.mockClear();
    storeState.navigateToOriginalFolder.mockClear();
    mockRefreshEncryptedStreamUrl.mockReset();
  });

  it("FilePreviewModal teleports, navigates files in order, hands off ordered video/vault scope, and shows retry on error", async () => {
    const v1 = {
      id: 11,
      name: "vault-clip-1.mp4",
      extension: "mp4",
      downloadUrl: "/api/file/secret/stream/11",
      isVaultSpace: true,
      encrypted: true,
      sizeBytes: 1000,
    };
    const img2 = {
      id: 12,
      name: "doc.txt",
      extension: "txt",
      sizeBytes: 500,
    };
    const v3 = {
      id: 13,
      name: "vault-clip-2.mp4",
      extension: "mp4",
      downloadUrl: "/api/file/secret/stream/13",
      isVaultSpace: true,
      encrypted: true,
      sizeBytes: 2000,
    };

    const wrapper = mount(FilePreviewModal, {
      props: {
        file: v1,
        files: [v1, img2, v3],
      },
      global: {
        stubs: { Teleport: true },
      },
    });
    await nextTick();

    const videoEl = wrapper.get("video");
    expect(videoEl.attributes("playsinline")).toBeDefined();
    expect(videoEl.attributes("webkit-playsinline")).toBeDefined();
    expect(document.body.style.overflow).toBe("hidden");

    // Next file navigation via desktop button follows `files` prop order
    await wrapper.get("[data-testid='preview-next-desktop']").trigger("click");
    expect(wrapper.emitted("select-file")?.[0]?.[0]?.id).toBe(12);

    // Handoff to MediaTheater passes only ordered video IDs [11, 13] + vaultScope
    await wrapper
      .findAll("button")
      .find((b) => b.text().includes("미디어 시어터"))
      .trigger("click");
    expect(storeState.openTheater).toHaveBeenCalledWith(
      v1,
      expect.objectContaining({
        playlistIds: ["11", "13"],
        vaultScope: true,
      })
    );

    // Error state exposes retry button
    mockRefreshEncryptedStreamUrl.mockResolvedValue("");
    const errWrapper = mount(FilePreviewModal, {
      props: { file: v1, files: [v1] },
      global: { stubs: { Teleport: true } },
    });
    await errWrapper.get("video").trigger("error");
    await flushPromises();
    expect(errWrapper.find("[data-testid='preview-retry-btn']").exists()).toBe(true);
    errWrapper.unmount();
    wrapper.unmount();
    expect(document.body.style.overflow).toBe("");
  });

  it("MediaTheaterModal omits crossorigin=anonymous, supports prev/next on image items, and avoids history.back race on folder jump", async () => {
    const vid = {
      id: "201",
      name: "ep1.mp4",
      mediaKind: "video",
      downloadUrl: "http://192.168.35.30:9000/bucket/ep1.mp4",
      sizeLabel: "50 MB",
      folderPathLabel: "홈 / 영상",
    };
    const img = {
      id: "202",
      name: "poster.jpg",
      mediaKind: "image",
      downloadUrl: "/api/file/preview/202",
      sizeLabel: "2 MB",
      folderPathLabel: "홈 / 영상",
    };
    storeState.candidateVideoById.set("201", vid);
    storeState.candidatePhotoById.set("202", img);

    const wrapper = mount(MediaTheaterModal, {
      props: {
        videoId: "201",
        playlistIds: ["201", "202"],
      },
      global: { stubs: { Teleport: true } },
    });
    await nextTick();

    const videoEl = wrapper.get("video");
    expect(videoEl.attributes("crossorigin")).toBeUndefined();
    expect(videoEl.attributes("webkit-playsinline")).toBeDefined();

    // Switch to image item in mixed collection -> prev navigation remains available
    await wrapper.setProps({ videoId: "202" });
    await nextTick();
    expect(wrapper.find("[data-testid='theater-image-prev']").exists()).toBe(true);

    // Jump to original folder clears modal history via replaceState (not history.back)
    mockHistory.back.mockClear();
    const folderBtn = wrapper.findAll("button").find((b) => b.attributes("title") === "원본 폴더로 이동");
    await folderBtn.trigger("click");
    await flushPromises();
    expect(mockHistory.back).not.toHaveBeenCalled();
    expect(mockHistory.state[MODAL_HISTORY_KEY]).toBeUndefined();
    expect(storeState.navigateToOriginalFolder).toHaveBeenCalled();

    wrapper.unmount();
  });

  it("PhotoLightboxModal resolves candidatePhotoById outside allPhotos, scopes touch to canvas, and prevents pinch-to-swipe misfires", async () => {
    const p1 = {
      id: "301",
      name: "drive-only-1.jpg",
      dayLabel: "11월 28일",
      folderPathLabel: "홈 / 사진",
      sizeLabel: "3 MB",
      extension: "jpg",
      downloadUrl: "/api/file/preview/301",
    };
    const p2 = {
      id: "302",
      name: "drive-only-2.jpg",
      dayLabel: "11월 28일",
      folderPathLabel: "홈 / 사진",
      sizeLabel: "4 MB",
      extension: "jpg",
      downloadUrl: "/api/file/preview/302",
    };

    // Intentionally leave photoById/allPhotos empty (manual mode Drive view)
    storeState.candidatePhotoById.set("301", p1);
    storeState.candidatePhotoById.set("302", p2);

    // 1. Missing item must NOT push a phantom history entry
    const missingWrapper = mount(PhotoLightboxModal, {
      props: { photoId: "999999", poolIds: [] },
      global: { stubs: { Teleport: true } },
    });
    await nextTick();
    expect(mockHistory.pushState).not.toHaveBeenCalled();
    missingWrapper.unmount();

    // 2. Valid candidate photo renders even when photoById/allPhotos are empty
    const wrapper = mount(PhotoLightboxModal, {
      props: { photoId: "301", poolIds: ["301", "302"] },
      global: { stubs: { Teleport: true } },
    });
    await nextTick();

    expect(mockHistory.pushState).toHaveBeenCalledTimes(1);
    expect(wrapper.find("[data-testid='lightbox-next-btn']").exists()).toBe(true);

    // 3. Multi-finger pinch lifting one finger must NOT trigger goNext/goPrev swipe
    const stage = wrapper.get("[data-testid='lightbox-photo-stage']");
    await stage.trigger("touchstart", {
      touches: [
        { clientX: 100, clientY: 200 },
        { clientX: 200, clientY: 200 },
      ],
    });
    await stage.trigger("touchmove", {
      touches: [
        { clientX: 80, clientY: 200 },
        { clientX: 240, clientY: 200 },
      ],
    });
    await stage.trigger("touchend", {
      touches: [{ clientX: 80, clientY: 200 }],
      changedTouches: [{ clientX: 240, clientY: 200 }],
    });
    expect(storeState.openPhotoLightbox).not.toHaveBeenCalled();

    // Finish releasing second finger, zoom back to 100%, then normal 1-finger swipe left advances to next
    await stage.trigger("touchend", {
      touches: [],
      changedTouches: [{ clientX: 80, clientY: 200 }],
    });
    wrapper.get("button[title='원래 크기로 (0)']").trigger("click");
    await nextTick();

    await stage.trigger("touchstart", { touches: [{ clientX: 240, clientY: 200 }] });
    await stage.trigger("touchend", {
      touches: [],
      changedTouches: [{ clientX: 100, clientY: 205 }],
    });
    expect(storeState.openPhotoLightbox).toHaveBeenCalledWith(
      "302",
      expect.objectContaining({ poolIds: ["301", "302"] })
    );

    // 4. Image error shows retry button
    await wrapper.get("img").trigger("error");
    await nextTick();
    expect(wrapper.find("[data-testid='lightbox-retry-btn']").exists()).toBe(true);

    wrapper.unmount();
  });

  it("avoids mobile GPU backdrop-blur over video, debounces buffering spinner, throttles timeupdate, and avoids loading flash on same-file updates", async () => {
    vi.useFakeTimers();
    try {
      const vid = {
        id: "701",
        name: "mobile-flicker-check.mp4",
        extension: "mp4",
        mediaKind: "video",
        downloadUrl: "/api/file/preview/701?v=1",
        sizeLabel: "25 MB",
        sizeBytes: 25 * 1024 * 1024,
        folderPathLabel: "홈 / 영상",
        durationSeconds: 120,
      };
      storeState.candidateVideoById.set("701", vid);

      // 1. FilePreviewModal: no backdrop-blur, clears loading on loadedmetadata, no re-flash on same-id prop update
      const previewWrapper = mount(FilePreviewModal, {
        props: { file: vid, files: [vid] },
        global: { stubs: { Teleport: true } },
      });
      await nextTick();
      expect(previewWrapper.html()).not.toContain("backdrop-blur");
      expect(previewWrapper.text()).toContain("불러오는 중");

      await previewWrapper.get("video").trigger("loadedmetadata");
      await nextTick();
      expect(previewWrapper.text()).not.toContain("불러오는 중");

      mockFileStore.recordFileAccess.mockClear();
      await previewWrapper.setProps({ file: { ...vid, downloadUrl: "/api/file/preview/701?v=2" } });
      await nextTick();
      expect(previewWrapper.text()).not.toContain("불러오는 중");
      expect(mockFileStore.recordFileAccess).not.toHaveBeenCalled();
      previewWrapper.unmount();

      // 2. MediaTheaterModal: no backdrop-blur, debounced buffering, 1Hz timeupdate throttle
      const theaterWrapper = mount(MediaTheaterModal, {
        props: { videoId: "701", playlistIds: ["701"] },
        global: { stubs: { Teleport: true } },
      });
      await nextTick();

      expect(theaterWrapper.html()).not.toContain("backdrop-blur");
      expect(theaterWrapper.find("[data-testid='theater-buffering-indicator']").exists()).toBe(false);

      const videoEl = theaterWrapper.get("video");
      await videoEl.trigger("waiting");
      await nextTick();
      // Should not flash synchronously before debounce delay
      expect(theaterWrapper.find("[data-testid='theater-buffering-indicator']").exists()).toBe(false);

      vi.advanceTimersByTime(400);
      await nextTick();
      expect(theaterWrapper.find("[data-testid='theater-buffering-indicator']").exists()).toBe(true);

      await videoEl.trigger("playing");
      await nextTick();
      expect(theaterWrapper.find("[data-testid='theater-buffering-indicator']").exists()).toBe(false);

      // Timeupdate throttle to 1Hz
      Object.defineProperty(videoEl.element, "currentTime", { value: 4.2, configurable: true, writable: true });
      await videoEl.trigger("timeupdate");
      await nextTick();
      expect(theaterWrapper.get("[data-testid='theater-time-clock']").text()).toContain("00:04");

      Object.defineProperty(videoEl.element, "currentTime", { value: 4.9, configurable: true, writable: true });
      await videoEl.trigger("timeupdate");
      await nextTick();
      expect(theaterWrapper.get("[data-testid='theater-time-clock']").text()).toContain("00:04");

      theaterWrapper.unmount();
    } finally {
      vi.useRealTimers();
    }
  });

  it("renders persistent always-visible video controls without auto-hiding native controls inline and disables horizontal file swipe on preview video", async () => {
    const v1 = {
      id: "801",
      name: "touch-video-1.mp4",
      extension: "mp4",
      mediaKind: "video",
      downloadUrl: "/api/file/preview/801",
      sizeBytes: 12 * 1024 * 1024,
      sizeLabel: "12 MB",
      folderPathLabel: "홈 / 영상",
      durationSeconds: 90,
    };
    const v2 = {
      id: "802",
      name: "touch-video-2.mp4",
      extension: "mp4",
      mediaKind: "video",
      downloadUrl: "/api/file/preview/802",
      sizeBytes: 15 * 1024 * 1024,
      sizeLabel: "15 MB",
      folderPathLabel: "홈 / 영상",
      durationSeconds: 120,
    };
    storeState.candidateVideoById.set("801", v1);
    storeState.candidateVideoById.set("802", v2);

    // 1. MediaTheaterModal inline video omits native controls, renders persistent seek bar + mute + fullscreen
    const theaterWrapper = mount(MediaTheaterModal, {
      props: { videoId: "801", playlistIds: ["801", "802"] },
      global: { stubs: { Teleport: true } },
    });
    await nextTick();

    const theaterVideo = theaterWrapper.get("video");
    expect(theaterVideo.attributes("controls")).toBeUndefined();
    expect(theaterWrapper.find("[data-testid='theater-seek-bar']").exists()).toBe(true);
    expect(theaterWrapper.find("[data-testid='theater-mute-btn']").exists()).toBe(true);
    expect(theaterWrapper.find("[data-testid='theater-fullscreen-btn']").exists()).toBe(true);
    // While initial autoplay is pending, center play overlay must not flash prematurely
    expect(theaterWrapper.find("[data-testid='theater-center-play']").exists()).toBe(false);

    await theaterVideo.trigger("pause");
    await nextTick();
    expect(theaterWrapper.find("[data-testid='theater-center-play']").exists()).toBe(true);

    // Buffered percent updates are integer-quantized to avoid per-packet float re-renders
    Object.defineProperty(theaterVideo.element, "duration", { value: 90, configurable: true });
    Object.defineProperty(theaterVideo.element, "buffered", {
      value: { length: 1, end: () => 12.34 },
      configurable: true,
    });
    await theaterVideo.trigger("progress");
    await nextTick();
    expect(theaterWrapper.get("[data-testid='theater-buffered-bar']").attributes("style")).toContain("width: 14%");

    const seekInput = theaterWrapper.get("[data-testid='theater-seek-bar']");
    await seekInput.setValue("25");
    await seekInput.trigger("change");
    await nextTick();
    expect(Number(theaterWrapper.get("video").element.currentTime)).toBe(25);
    expect(theaterWrapper.get("[data-testid='theater-time-clock']").text()).toContain("00:25");

    // Clicking fullscreen targets the player shell container (so custom dock stays visible, not native Android controls)
    const theaterShell = theaterWrapper.get("[data-testid='theater-player-shell']").element;
    const theaterShellRequestFs = vi.fn().mockResolvedValue(undefined);
    const theaterVideoRequestFs = vi.fn().mockResolvedValue(undefined);
    theaterShell.requestFullscreen = theaterShellRequestFs;
    theaterWrapper.get("video").element.requestFullscreen = theaterVideoRequestFs;
    await theaterWrapper.get("[data-testid='theater-fullscreen-btn']").trigger("click");
    expect(theaterShellRequestFs).toHaveBeenCalledTimes(1);
    expect(theaterVideoRequestFs).not.toHaveBeenCalled();
    expect(theaterWrapper.get("video").attributes("controls")).toBeUndefined();

    // Only iOS Safari webkitbeginfullscreen enables native controls
    await theaterWrapper.get("video").trigger("webkitbeginfullscreen");
    await nextTick();
    expect(theaterWrapper.get("video").attributes("controls")).toBeDefined();
    theaterWrapper.unmount();

    // 2. FilePreviewModal inline video omits native controls, keeps fixed mobile stage height, exposes persistent dock, and blocks accidental swipe switch
    const previewWrapper = mount(FilePreviewModal, {
      props: { file: v1, files: [v1, v2] },
      global: { stubs: { Teleport: true } },
    });
    await nextTick();

    const previewStage = previewWrapper.get("[data-testid='preview-video-stage']");
    expect(previewStage.classes()).toContain("h-[36vh]");

    const previewVideo = previewWrapper.get("video");
    expect(previewVideo.attributes("controls")).toBeUndefined();
    expect(previewWrapper.find("[data-testid='preview-video-controls']").exists()).toBe(true);
    expect(previewWrapper.find("[data-testid='preview-seek-bar']").exists()).toBe(true);
    expect(previewWrapper.find("[data-testid='preview-mute-btn']").exists()).toBe(true);
    expect(previewWrapper.find("[data-testid='preview-fullscreen-btn']").exists()).toBe(true);

    // Fullscreen in FilePreviewModal targets player shell container and keeps native controls disabled
    const previewShell = previewWrapper.get("[data-testid='preview-player-shell']").element;
    const previewShellRequestFs = vi.fn().mockResolvedValue(undefined);
    const previewVideoRequestFs = vi.fn().mockResolvedValue(undefined);
    previewShell.requestFullscreen = previewShellRequestFs;
    previewVideo.element.requestFullscreen = previewVideoRequestFs;
    await previewWrapper.get("[data-testid='preview-fullscreen-btn']").trigger("click");
    expect(previewShellRequestFs).toHaveBeenCalledTimes(1);
    expect(previewVideoRequestFs).not.toHaveBeenCalled();
    expect(previewWrapper.get("video").attributes("controls")).toBeUndefined();

    await previewWrapper.get("video").trigger("webkitbeginfullscreen");
    await nextTick();
    expect(previewWrapper.get("video").attributes("controls")).toBeDefined();
    await previewWrapper.get("video").trigger("webkitendfullscreen");
    await nextTick();
    expect(previewWrapper.get("video").attributes("controls")).toBeUndefined();

    const previewSeek = previewWrapper.get("[data-testid='preview-seek-bar']");
    Object.defineProperty(previewVideo.element, "duration", { value: 90, configurable: true });
    await previewVideo.trigger("loadedmetadata");
    await previewSeek.setValue("30");
    await previewSeek.trigger("change");
    await nextTick();
    expect(previewWrapper.get("[data-testid='preview-video-controls']").text()).toContain("00:30");
    expect(Number(previewWrapper.get("video").element.currentTime)).toBe(30);

    // Horizontal drag inside video stage does not trigger next-file navigation
    const section = previewWrapper.get("section");
    await section.trigger("touchstart", { touches: [{ clientX: 250, clientY: 200 }] });
    await section.trigger("touchend", { touches: [], changedTouches: [{ clientX: 80, clientY: 202 }] });
    expect(previewWrapper.emitted("select-file")).toBeFalsy();
    previewWrapper.unmount();
  });

  it("auto-hides fullscreen playback bars after 3s of inactivity and reveals them on click without pausing", async () => {
    vi.useFakeTimers();
    const v1 = {
      id: "811",
      name: "fullscreen-hide-test.mp4",
      extension: "mp4",
      mediaKind: "video",
      downloadUrl: "/api/file/preview/811",
      sizeBytes: 10 * 1024 * 1024,
      sizeLabel: "10 MB",
      folderPathLabel: "홈 / 영상",
      durationSeconds: 120,
    };
    storeState.candidateVideoById.set("811", v1);

    try {
      // 1. FilePreviewModal
      const previewWrapper = mount(FilePreviewModal, {
        props: { file: v1, files: [v1] },
        global: { stubs: { Teleport: true } },
      });
      await nextTick();

      const previewShell = previewWrapper.get("[data-testid='preview-player-shell']").element;
      const previewPauseSpy = vi.fn();
      Object.defineProperty(previewWrapper.get("video").element, "paused", { value: false, configurable: true });
      previewWrapper.get("video").element.pause = previewPauseSpy;

      // Inline mode never hides controls even past 3s
      await previewWrapper.get("video").trigger("playing");
      vi.advanceTimersByTime(3500);
      await nextTick();
      expect(previewWrapper.get("[data-testid='preview-video-controls']").attributes("data-controls-hidden")).toBe(
        "false"
      );

      // Enter fullscreen -> visible up to 2900ms, hidden at 3000ms
      Object.defineProperty(document, "fullscreenElement", { value: previewShell, configurable: true });
      document.dispatchEvent(new Event("fullscreenchange"));
      await nextTick();
      expect(previewWrapper.get("[data-testid='preview-video-controls']").attributes("data-controls-hidden")).toBe(
        "false"
      );

      vi.advanceTimersByTime(2900);
      await nextTick();
      expect(previewWrapper.get("[data-testid='preview-video-controls']").attributes("data-controls-hidden")).toBe(
        "false"
      );

      vi.advanceTimersByTime(100);
      await nextTick();
      expect(previewWrapper.get("[data-testid='preview-video-controls']").attributes("data-controls-hidden")).toBe(
        "true"
      );

      // First click on hidden fullscreen video reveals bar without pausing playback
      await previewWrapper.get("video").trigger("click");
      await nextTick();
      expect(previewPauseSpy).not.toHaveBeenCalled();
      expect(previewWrapper.get("[data-testid='preview-video-controls']").attributes("data-controls-hidden")).toBe(
        "false"
      );

      vi.advanceTimersByTime(3000);
      await nextTick();
      expect(previewWrapper.get("[data-testid='preview-video-controls']").attributes("data-controls-hidden")).toBe(
        "true"
      );

      // Pausing keeps fullscreen controls visible indefinitely
      await previewWrapper.get("video").trigger("pause");
      await nextTick();
      vi.advanceTimersByTime(3500);
      await nextTick();
      expect(previewWrapper.get("[data-testid='preview-video-controls']").attributes("data-controls-hidden")).toBe(
        "false"
      );

      // Exiting fullscreen restores controls visibility
      await previewWrapper.get("video").trigger("playing");
      vi.advanceTimersByTime(3000);
      await nextTick();
      expect(previewWrapper.get("[data-testid='preview-video-controls']").attributes("data-controls-hidden")).toBe(
        "true"
      );
      Object.defineProperty(document, "fullscreenElement", { value: null, configurable: true });
      document.dispatchEvent(new Event("fullscreenchange"));
      await nextTick();
      expect(previewWrapper.get("[data-testid='preview-video-controls']").attributes("data-controls-hidden")).toBe(
        "false"
      );
      previewWrapper.unmount();

      // 2. MediaTheaterModal
      const theaterWrapper = mount(MediaTheaterModal, {
        props: { videoId: "811", playlistIds: ["811"] },
        global: { stubs: { Teleport: true } },
      });
      await nextTick();

      const theaterShell = theaterWrapper.get("[data-testid='theater-player-shell']").element;
      const theaterPauseSpy = vi.fn();
      Object.defineProperty(theaterWrapper.get("video").element, "paused", { value: false, configurable: true });
      theaterWrapper.get("video").element.pause = theaterPauseSpy;

      await theaterWrapper.get("video").trigger("playing");
      Object.defineProperty(document, "fullscreenElement", { value: theaterShell, configurable: true });
      document.dispatchEvent(new Event("fullscreenchange"));
      await nextTick();
      expect(theaterWrapper.get("[data-testid='theater-video-controls']").attributes("data-controls-hidden")).toBe(
        "false"
      );

      vi.advanceTimersByTime(2900);
      await nextTick();
      expect(theaterWrapper.get("[data-testid='theater-video-controls']").attributes("data-controls-hidden")).toBe(
        "false"
      );

      vi.advanceTimersByTime(100);
      await nextTick();
      expect(theaterWrapper.get("[data-testid='theater-video-controls']").attributes("data-controls-hidden")).toBe(
        "true"
      );

      // Click on video reveals controls without pausing
      await theaterWrapper.get("video").trigger("click");
      await nextTick();
      expect(theaterPauseSpy).not.toHaveBeenCalled();
      expect(theaterWrapper.get("[data-testid='theater-video-controls']").attributes("data-controls-hidden")).toBe(
        "false"
      );

      vi.advanceTimersByTime(3000);
      await nextTick();
      expect(theaterWrapper.get("[data-testid='theater-video-controls']").attributes("data-controls-hidden")).toBe(
        "true"
      );

      await theaterWrapper.get("video").trigger("pause");
      await nextTick();
      vi.advanceTimersByTime(3500);
      await nextTick();
      expect(theaterWrapper.get("[data-testid='theater-video-controls']").attributes("data-controls-hidden")).toBe(
        "false"
      );

      Object.defineProperty(document, "fullscreenElement", { value: null, configurable: true });
      document.dispatchEvent(new Event("fullscreenchange"));
      await nextTick();
      expect(theaterWrapper.get("[data-testid='theater-video-controls']").attributes("data-controls-hidden")).toBe(
        "false"
      );
      theaterWrapper.unmount();
    } finally {
      Object.defineProperty(document, "fullscreenElement", { value: null, configurable: true });
      vi.useRealTimers();
    }
  });

  it("supports hover-left volume slider, tap-to-reveal center pause button without immediate pause, and mobile interaction lock in fullscreen", async () => {
    vi.useFakeTimers();
    const v1 = {
      id: "821",
      name: "interactive-controls-test.mp4",
      extension: "mp4",
      mediaKind: "video",
      downloadUrl: "/api/file/preview/821",
      sizeBytes: 12 * 1024 * 1024,
      sizeLabel: "12 MB",
      folderPathLabel: "홈 / 영상",
      durationSeconds: 180,
    };
    storeState.candidateVideoById.set("821", v1);

    const verifyPlayerInteractions = async (mountModal, ids) => {
      const wrapper = mountModal();
      const root = new DOMWrapper(document.body);
      try {
        await nextTick();

        const pauseSpy = vi.fn();
        const shellEl = root.get(`[data-testid='${ids.shell}']`).element;
        const getVideo = () => root.get("video").element;
        Object.defineProperty(getVideo(), "paused", { value: false, configurable: true });
        getVideo().pause = pauseSpy;

        // 1. Controls row wraps cleanly on mobile instead of clipping via overflow-x-auto
        const dockEl = root.get(`[data-testid='${ids.dock}']`);
        expect(dockEl.classes()).not.toContain("backdrop-blur-md");
        expect(dockEl.html()).toContain("flex-wrap");
        expect(dockEl.html()).not.toContain("overflow-x-auto");

        // 2. Hover-left volume slider & mute button
        const volumeControl = root.get(`[data-testid='${ids.volumeControl}']`);
        const volumeWrap = root.get(`[data-testid='${ids.volumeWrap}']`);
        const volumeSlider = root.get(`[data-testid='${ids.volumeSlider}']`);
        const muteBtn = root.get(`[data-testid='${ids.muteBtn}']`);

        expect(volumeWrap.attributes("data-open")).toBe("false");
        expect(
          Boolean(volumeSlider.element.compareDocumentPosition(muteBtn.element) & Node.DOCUMENT_POSITION_FOLLOWING)
        ).toBe(true);

        await volumeControl.trigger("mouseenter");
        await nextTick();
        expect(root.get(`[data-testid='${ids.volumeWrap}']`).attributes("data-open")).toBe("true");

        const volumeSliderEl = root.get(`[data-testid='${ids.volumeSlider}']`);
        await volumeSliderEl.setValue("0.4");
        await nextTick();
        expect(root.get(`[data-testid='${ids.muteBtn}'] i`).classes()).toContain("fa-volume-low");
        expect(volumeSliderEl.element.value).toBe("0.4");
        expect(getVideo().volume).toBeCloseTo(0.4, 2);
        expect(getVideo().muted).toBe(false);

        await root.get(`[data-testid='${ids.volumeSlider}']`).setValue("0");
        await nextTick();
        expect(getVideo().muted).toBe(true);

        await root.get(`[data-testid='${ids.volumeSlider}']`).setValue("0.4");
        await nextTick();
        expect(getVideo().muted).toBe(false);

        await root.get(`[data-testid='${ids.muteBtn}']`).trigger("click");
        await nextTick();
        expect(getVideo().muted).toBe(true);

        await root.get(`[data-testid='${ids.muteBtn}']`).trigger("click");
        await nextTick();
        expect(getVideo().muted).toBe(false);
        expect(getVideo().volume).toBeCloseTo(0.4, 2);

        await volumeControl.trigger("mouseleave");
        await nextTick();
        expect(root.get(`[data-testid='${ids.volumeWrap}']`).attributes("data-open")).toBe("false");

        // 3. Inline tap on playing video shows center pause button without immediate pause; center button pauses
        await root.get("video").trigger("playing");
        await nextTick();
        expect(root.find(`[data-testid='${ids.centerPause}']`).exists()).toBe(false);

        await root.get("video").trigger("click");
        await nextTick();
        expect(pauseSpy).not.toHaveBeenCalled();
        expect(root.find(`[data-testid='${ids.centerPause}']`).exists()).toBe(true);

        await root.get(`[data-testid='${ids.centerPause}']`).trigger("click");
        await nextTick();
        expect(pauseSpy).toHaveBeenCalledTimes(1);

        // 4. Fullscreen slide-down class & mobile touch/select lock
        pauseSpy.mockClear();
        await root.get("video").trigger("playing");
        Object.defineProperty(document, "fullscreenElement", { value: shellEl, configurable: true });
        document.dispatchEvent(new Event("fullscreenchange"));
        await nextTick();

        // Active touch on dock keeps controls visible past 3s
        await root.get(`[data-testid='${ids.dock}']`).trigger("touchstart");
        vi.advanceTimersByTime(3500);
        await nextTick();
        expect(root.get(`[data-testid='${ids.dock}']`).attributes("data-controls-hidden")).toBe("false");

        await root.get(`[data-testid='${ids.dock}']`).trigger("touchend");
        await nextTick();

        // Active focus on speed <select> also keeps controls visible past 3s
        const speedSelect = root.get(`[data-testid='${ids.dock}'] select`);
        await speedSelect.trigger("focus");
        vi.advanceTimersByTime(3500);
        await nextTick();
        expect(root.get(`[data-testid='${ids.dock}']`).attributes("data-controls-hidden")).toBe("false");

        await speedSelect.trigger("blur");
        vi.advanceTimersByTime(3000);
        await nextTick();
        expect(root.get(`[data-testid='${ids.dock}']`).attributes("data-controls-hidden")).toBe("true");
        expect(root.get(`[data-testid='${ids.dock}']`).classes()).toContain("fullscreen-controls-dock--hidden");

        // Tap on hidden fullscreen video reveals both dock and center pause button without pausing
        await root.get("video").trigger("click");
        await nextTick();
        expect(pauseSpy).not.toHaveBeenCalled();
        expect(root.get(`[data-testid='${ids.dock}']`).attributes("data-controls-hidden")).toBe("false");
        expect(root.find(`[data-testid='${ids.centerPause}']`).exists()).toBe(true);

        await root.get(`[data-testid='${ids.centerPause}']`).trigger("click");
        await nextTick();
        expect(pauseSpy).toHaveBeenCalledTimes(1);

        // 5. Seek bar commits target position on pointerup/touchend BEFORE change fires (no snap-back)
        Object.defineProperty(getVideo(), "duration", { value: 180, configurable: true });
        await root.get("video").trigger("loadedmetadata");
        getVideo().currentTime = 10;
        await root.get("video").trigger("timeupdate");
        await nextTick();

        const seekBar = root.get(`[data-testid='${ids.seekBar}']`);
        await seekBar.trigger("pointerdown");
        seekBar.element.value = "95";
        await seekBar.trigger("input");
        await seekBar.trigger("pointerup");
        await nextTick();
        expect(Number(getVideo().currentTime)).toBe(95);
        expect(root.get(`[data-testid='${ids.seekBar}']`).element.value).toBe("95");

        await root.get(`[data-testid='${ids.seekBar}']`).trigger("change");
        await nextTick();
        expect(Number(getVideo().currentTime)).toBe(95);

        // Mobile touch seek commits on touchend without requiring change
        await seekBar.trigger("pointerdown");
        seekBar.element.value = "120";
        await seekBar.trigger("input");
        await seekBar.trigger("touchend");
        await nextTick();
        expect(Number(getVideo().currentTime)).toBe(120);
      } finally {
        Object.defineProperty(document, "fullscreenElement", { value: null, configurable: true });
        wrapper.unmount();
      }
    };

    try {
      await verifyPlayerInteractions(
        () =>
          mount(FilePreviewModal, {
            props: { file: v1, files: [v1] },
            attachTo: document.body,
          }),
        {
          shell: "preview-player-shell",
          dock: "preview-video-controls",
          seekBar: "preview-seek-bar",
          volumeControl: "preview-volume-control",
          volumeWrap: "preview-volume-slider-wrap",
          volumeSlider: "preview-volume-slider",
          muteBtn: "preview-mute-btn",
          centerPause: "preview-center-pause",
        }
      );

      await verifyPlayerInteractions(
        () =>
          mount(MediaTheaterModal, {
            props: { videoId: "821", playlistIds: ["821"] },
            attachTo: document.body,
          }),
        {
          shell: "theater-player-shell",
          dock: "theater-video-controls",
          seekBar: "theater-seek-bar",
          volumeControl: "theater-volume-control",
          volumeWrap: "theater-volume-slider-wrap",
          volumeSlider: "theater-volume-slider",
          muteBtn: "theater-mute-btn",
          centerPause: "theater-center-pause",
        }
      );
    } finally {
      Object.defineProperty(document, "fullscreenElement", { value: null, configurable: true });
      vi.useRealTimers();
    }
  });

  it("supports 90-degree rotation in fullscreen and inline modes for videos and images across all three viewers", async () => {
    const videoItem = {
      id: "901",
      name: "rotate-video.mp4",
      extension: "mp4",
      mediaKind: "video",
      downloadUrl: "/api/file/preview/901",
      sizeBytes: 5 * 1024 * 1024,
      sizeLabel: "5 MB",
      folderPathLabel: "홈 / 영상",
      durationSeconds: 60,
    };
    const imageItem = {
      id: "902",
      name: "rotate-photo.jpg",
      extension: "jpg",
      mediaKind: "image",
      downloadUrl: "/api/file/preview/902",
      dayLabel: "12월 5일",
      sizeLabel: "2 MB",
      folderPathLabel: "홈 / 사진",
    };
    const imageItem2 = {
      ...imageItem,
      id: "903",
      name: "rotate-photo-2.jpg",
      downloadUrl: "/api/file/preview/903",
    };
    storeState.candidateVideoById.set("901", videoItem);
    storeState.candidatePhotoById.set("902", imageItem);
    storeState.candidatePhotoById.set("903", imageItem2);

    // 1. MediaTheaterModal: video rotation + R key + reset on item switch + image fullscreen/rotate
    const theaterWrapper = mount(MediaTheaterModal, {
      props: { videoId: "901", playlistIds: ["901", "902"] },
      attachTo: document.body,
    });
    const root = new DOMWrapper(document.body);
    try {
      await nextTick();
      expect(theaterWrapper.html()).not.toContain("backdrop-blur");

      const rotateBtn = root.get("[data-testid='theater-rotate-btn']");
      await rotateBtn.trigger("click");
      await nextTick();
      let videoStyle = root.get("video").attributes("style") || "";
      expect(videoStyle).toContain("rotate(90deg)");
      expect(videoStyle).toContain("max-width: none");
      expect(videoStyle).toContain("max-height: none");

      // Keyboard R increments to 180deg
      window.dispatchEvent(new KeyboardEvent("keydown", { key: "r" }));
      await nextTick();
      videoStyle = root.get("video").attributes("style") || "";
      expect(videoStyle).toContain("rotate(180deg)");

      // Switching item resets rotation to 0 and exposes image fullscreen + rotate bar
      await theaterWrapper.setProps({ videoId: "902" });
      await nextTick();
      const imageShell = root.get("[data-testid='theater-image-shell']").element;
      expect(root.find("[data-testid='theater-image-shell'] .rotatable-media-stage").exists()).toBe(true);
      const imageReqFs = vi.fn().mockResolvedValue(undefined);
      imageShell.requestFullscreen = imageReqFs;

      await root.get("[data-testid='theater-image-fullscreen-btn']").trigger("click");
      expect(imageReqFs).toHaveBeenCalledTimes(1);

      await root.get("[data-testid='theater-image-rotate-btn']").trigger("click");
      await nextTick();
      const imgStyle = root.get("[data-testid='theater-image-shell'] img").attributes("style") || "";
      expect(imgStyle).toContain("rotate(90deg)");
    } finally {
      Object.defineProperty(document, "fullscreenElement", { value: null, configurable: true });
      theaterWrapper.unmount();
    }

    // 2. FilePreviewModal: video rotate + image fullscreen + rotate without backdrop-blur
    const previewWrapper = mount(FilePreviewModal, {
      props: { file: videoItem, files: [videoItem, imageItem] },
      attachTo: document.body,
    });
    try {
      await nextTick();
      expect(previewWrapper.html()).not.toContain("backdrop-blur");

      await root.get("[data-testid='preview-rotate-btn']").trigger("click");
      await nextTick();
      const previewVideoStyle = root.get("video").attributes("style") || "";
      expect(previewVideoStyle).toContain("rotate(90deg)");
      expect(previewVideoStyle).toContain("max-width: none");

      // Switch to image file -> resets rotation, exposes image fullscreen + rotate
      await previewWrapper.setProps({ file: imageItem });
      await nextTick();
      expect(previewWrapper.html()).not.toContain("backdrop-blur");

      const previewImgEl = root.get("[data-testid='preview-image-stage'] img");
      expect(previewImgEl.attributes("style") || "").not.toContain("rotate(90deg)");

      const previewImgShell = root.get("[data-testid='preview-image-shell']").element;
      const previewImgReqFs = vi.fn().mockResolvedValue(undefined);
      previewImgShell.requestFullscreen = previewImgReqFs;

      await root.get("[data-testid='preview-image-fullscreen-btn']").trigger("click");
      expect(previewImgReqFs).toHaveBeenCalledTimes(1);

      await root.get("[data-testid='preview-image-rotate-btn']").trigger("click");
      await nextTick();
      expect(root.get("[data-testid='preview-image-stage'] img").attributes("style") || "").toContain("rotate(90deg)");
    } finally {
      Object.defineProperty(document, "fullscreenElement", { value: null, configurable: true });
      previewWrapper.unmount();
    }

    // 3. PhotoLightboxModal: fullscreen target + 90-deg rotate + resets on navigation
    const lightboxWrapper = mount(PhotoLightboxModal, {
      props: { photoId: "902", poolIds: ["902", "903"] },
      attachTo: document.body,
    });
    try {
      await nextTick();
      const lightboxShell = root.get("[data-testid='lightbox-shell']").element;
      expect(root.get("[data-testid='lightbox-photo-stage']").classes()).toContain("rotatable-media-stage");
      const lightboxReqFs = vi.fn().mockResolvedValue(undefined);
      lightboxShell.requestFullscreen = lightboxReqFs;

      await root.get("[data-testid='lightbox-fullscreen-btn']").trigger("click");
      expect(lightboxReqFs).toHaveBeenCalledTimes(1);

      await root.get("[data-testid='lightbox-rotate-btn']").trigger("click");
      await nextTick();
      const lbImgStyle = root.get("[data-testid='lightbox-photo-stage'] img").attributes("style") || "";
      expect(lbImgStyle).toContain("rotate(90deg)");

      // Navigating next resets rotation
      await root.get("[data-testid='lightbox-next-btn']").trigger("click");
      await nextTick();
      expect(root.get("[data-testid='lightbox-photo-stage'] img").attributes("style") || "").toContain("rotate(0deg)");
    } finally {
      Object.defineProperty(document, "fullscreenElement", { value: null, configurable: true });
      lightboxWrapper.unmount();
    }
  });
});
