<script setup>
import { formatRemovedSeriesTimestamp } from "@/views/dashboard/media/mediaViewHelpers.js";

defineProps({
  open: {
    type: Boolean,
    default: false,
  },
  storageNoun: {
    type: String,
    default: "저장소",
  },
  totalExcludedMediaCount: {
    type: Number,
    default: 0,
  },
  removedSeries: {
    type: Array,
    default: () => [],
  },
  excludedVideos: {
    type: Array,
    default: () => [],
  },
});

const emit = defineEmits(["close", "restore-series", "restore-video", "restore-all"]);
</script>

<template>
  <Teleport to="body">
    <div
      v-if="open"
      class="fixed inset-0 z-[290] flex items-center justify-center bg-slate-950/75 p-4 backdrop-blur-sm"
      @click.self="emit('close')"
    >
      <div
        class="flex max-h-[85vh] w-full max-w-lg flex-col overflow-hidden rounded-3xl border border-[var(--border-color)] bg-[var(--bg-elevated)] shadow-2xl"
      >
        <div class="flex items-center justify-between border-b border-[var(--border-color)] px-6 py-4">
          <div>
            <h3 class="text-base font-black text-[var(--text-main)]">제외 · 내린 미디어 관리</h3>
            <p class="mt-0.5 text-xs text-[var(--text-muted)]">
              미디어 목록에서만 숨긴 항목입니다. {{ storageNoun }}의 원본 파일과 시청 기록은 유지됩니다.
            </p>
          </div>
          <button type="button" class="text-[var(--text-muted)] hover:text-[var(--text-main)]" @click="emit('close')">
            <i class="fa-solid fa-xmark"></i>
          </button>
        </div>

        <div class="flex-1 space-y-3 overflow-y-auto p-5 text-xs">
          <div
            v-if="totalExcludedMediaCount === 0"
            class="rounded-2xl border border-dashed border-[var(--border-color)] py-10 text-center text-[var(--text-muted)]"
          >
            현재 미디어 목록에서 내리거나 제외한 항목이 없습니다.
          </div>

          <div
            v-for="entry in removedSeries"
            :key="'removed-ser-' + entry.id"
            class="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-[var(--border-color)] bg-[var(--bg-input)] px-4 py-3"
          >
            <div class="min-w-0 flex-1">
              <p class="truncate text-sm font-black text-[var(--text-main)]">
                {{ entry.title }}
              </p>
              <p class="mt-0.5 text-[11px] text-[var(--text-muted)]">
                시리즈 · 시즌 {{ entry.seasonCount || 1 }}개
                <template v-if="entry.specialCount > 0"> · 특별편 {{ entry.specialCount }}개</template>
                · 총 {{ entry.episodeCount || 0 }}화
                <template v-if="entry.removedAt"> · {{ formatRemovedSeriesTimestamp(entry.removedAt) }} 내림</template>
              </p>
            </div>
            <button
              type="button"
              class="inline-flex shrink-0 items-center gap-1.5 rounded-xl bg-blue-600 px-3.5 py-2 font-extrabold text-white transition hover:bg-blue-500"
              @click="emit('restore-series', entry)"
            >
              <i class="fa-solid fa-arrow-up-from-bracket text-[11px]"></i>
              <span>다시 올리기</span>
            </button>
          </div>

          <div
            v-for="video in excludedVideos"
            :key="'excluded-video-' + video.id"
            class="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-[var(--border-color)] bg-[var(--bg-input)] px-4 py-3"
          >
            <div class="min-w-0 flex-1">
              <p class="truncate text-sm font-black text-[var(--text-main)]">
                {{ video.displayTitle || video.name }}
              </p>
              <p class="mt-0.5 truncate text-[11px] text-[var(--text-muted)]">
                개별 제외 · {{ video.folderPathLabel }}
              </p>
            </div>
            <button
              type="button"
              class="inline-flex shrink-0 items-center gap-1.5 rounded-xl bg-emerald-600 px-3.5 py-2 font-extrabold text-white transition hover:bg-emerald-500"
              @click="emit('restore-video', video)"
            >
              <i class="fa-solid fa-eye text-[11px]"></i>
              <span>다시 표시</span>
            </button>
          </div>
        </div>

        <div class="flex items-center justify-between border-t border-[var(--border-color)] px-6 py-4 text-xs">
          <button
            v-if="totalExcludedMediaCount >= 2"
            type="button"
            class="rounded-xl border border-emerald-500/40 bg-emerald-500/10 px-4 py-2 font-extrabold text-emerald-500 hover:bg-emerald-500/20"
            @click="emit('restore-all')"
          >
            모두 다시 표시 ({{ totalExcludedMediaCount }}개)
          </button>
          <span v-else></span>
          <button
            type="button"
            class="rounded-xl border border-[var(--border-color)] px-4 py-2 font-bold text-[var(--text-secondary)] hover:text-[var(--text-main)]"
            @click="emit('close')"
          >
            닫기
          </button>
        </div>
      </div>
    </div>
  </Teleport>
</template>
