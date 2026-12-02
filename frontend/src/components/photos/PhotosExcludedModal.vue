<script setup>
defineProps({
  open: {
    type: Boolean,
    default: false,
  },
  storageNoun: {
    type: String,
    default: "저장소",
  },
  totalExcludedPhotosCount: {
    type: Number,
    default: 0,
  },
  excludedFolders: {
    type: Array,
    default: () => [],
  },
  excludedPhotos: {
    type: Array,
    default: () => [],
  },
});

const emit = defineEmits(["close", "restore-folder", "restore-photo", "restore-all"]);
</script>

<template>
  <Teleport to="body">
    <div
      v-if="open"
      class="fixed inset-0 z-[290] flex items-center justify-center bg-slate-950/75 p-4 backdrop-blur-sm"
      @click.self="emit('close')"
    >
      <div
        class="flex max-h-[85dvh] w-full max-w-lg flex-col overflow-hidden rounded-3xl border border-[var(--border-color)] bg-[var(--bg-elevated)] shadow-2xl"
      >
        <div class="flex items-center justify-between border-b border-[var(--border-color)] px-6 py-4">
          <div>
            <h3 class="text-base font-black text-[var(--text-main)]">사진첩 제외 항목 관리</h3>
            <p class="mt-0.5 text-xs text-[var(--text-muted)]">
              사진첩에서만 숨겨둔 항목입니다. {{ storageNoun }}의 원본 파일은 그대로 유지됩니다.
            </p>
          </div>
          <button type="button" class="text-[var(--text-muted)] hover:text-[var(--text-main)]" @click="emit('close')">
            <i class="fa-solid fa-xmark"></i>
          </button>
        </div>

        <div class="flex-1 space-y-2.5 overflow-y-auto p-5 text-xs">
          <div
            v-if="totalExcludedPhotosCount === 0"
            class="rounded-2xl border border-dashed border-[var(--border-color)] py-10 text-center text-[var(--text-muted)]"
          >
            제외된 사진이나 폴더가 없습니다.
          </div>

          <div
            v-for="folder in excludedFolders"
            :key="'excluded-pfolder-' + folder.id"
            class="flex items-center justify-between gap-3 rounded-2xl border border-[var(--border-color)] bg-[var(--bg-input)] px-4 py-3"
          >
            <div class="flex min-w-0 flex-1 items-center gap-2.5">
              <i class="fa-solid fa-folder text-amber-500"></i>
              <div class="min-w-0">
                <p class="truncate text-sm font-black text-[var(--text-main)]">{{ folder.name }}</p>
                <p class="truncate text-[11px] text-[var(--text-muted)]">{{ folder.pathLabel }}</p>
              </div>
            </div>
            <button
              type="button"
              class="shrink-0 rounded-xl bg-emerald-600 px-3 py-1.5 font-extrabold text-white hover:bg-emerald-500"
              @click="emit('restore-folder', folder.id)"
            >
              다시 표시
            </button>
          </div>

          <div
            v-for="photo in excludedPhotos"
            :key="'excluded-photo-' + photo.id"
            class="flex items-center justify-between gap-3 rounded-2xl border border-[var(--border-color)] bg-[var(--bg-input)] px-4 py-3"
          >
            <div class="min-w-0 flex-1">
              <p class="truncate text-sm font-black text-[var(--text-main)]">{{ photo.name }}</p>
              <p class="mt-0.5 truncate text-[11px] text-[var(--text-muted)]">
                {{ photo.folderPathLabel }} · {{ photo.dayLabel }}
              </p>
            </div>
            <button
              type="button"
              class="shrink-0 rounded-xl bg-emerald-600 px-3 py-1.5 font-extrabold text-white hover:bg-emerald-500"
              @click="emit('restore-photo', photo.id)"
            >
              다시 표시
            </button>
          </div>
        </div>

        <div class="flex items-center justify-between border-t border-[var(--border-color)] px-6 py-4 text-xs">
          <button
            v-if="totalExcludedPhotosCount >= 2"
            type="button"
            class="rounded-xl border border-emerald-500/40 bg-emerald-500/10 px-4 py-2 font-extrabold text-emerald-500 hover:bg-emerald-500/20"
            @click="emit('restore-all')"
          >
            모두 다시 표시 ({{ totalExcludedPhotosCount }}개)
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
