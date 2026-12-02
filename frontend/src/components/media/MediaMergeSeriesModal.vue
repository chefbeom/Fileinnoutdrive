<script setup>
defineProps({
  open: {
    type: Boolean,
    default: false,
  },
  title: {
    type: String,
    default: "",
  },
  seriesList: {
    type: Array,
    default: () => [],
  },
  selectedSeriesIds: {
    type: Array,
    default: () => [],
  },
});

const emit = defineEmits(["close", "update:title", "toggle-series", "confirm"]);
</script>

<template>
  <Teleport to="body">
    <div
      v-if="open"
      class="fixed inset-0 z-[290] flex items-center justify-center bg-slate-950/75 p-4 backdrop-blur-sm"
      @click.self="emit('close')"
    >
      <div
        class="w-full max-w-lg rounded-3xl border border-[var(--border-color)] bg-[var(--bg-elevated)] p-6 shadow-2xl space-y-4 text-xs"
      >
        <div class="flex items-center justify-between">
          <h3 class="text-base font-black text-[var(--text-main)]">시리즈 하나로 합치기 (병합)</h3>
          <button type="button" class="text-[var(--text-muted)]" @click="emit('close')">
            <i class="fa-solid fa-xmark"></i>
          </button>
        </div>

        <p class="text-[var(--text-muted)]">
          제목 변형이 특이하여 따로 분류된 시즌·특별편·극장판 시리즈들을 하나의 작품으로 묶습니다.
        </p>

        <div>
          <label class="font-bold text-[var(--text-main)]">통합 시리즈 대표 제목 *</label>
          <input
            :value="title"
            type="text"
            placeholder="통합 후 표시할 시리즈 제목 입력"
            class="mt-1.5 w-full rounded-xl border border-[var(--border-color)] bg-[var(--bg-input)] px-3.5 py-2.5 text-xs font-bold text-[var(--text-main)]"
            @input="emit('update:title', $event.target.value)"
          />
        </div>

        <div>
          <label class="font-bold text-[var(--text-main)]">
            합칠 시리즈 선택 ({{ selectedSeriesIds.length }}개 선택됨)
          </label>
          <div class="mt-2 max-h-60 space-y-1.5 overflow-y-auto rounded-2xl border border-[var(--border-color)] p-2">
            <label
              v-for="s in seriesList"
              :key="'merge-opt-' + s.id"
              class="flex cursor-pointer items-center justify-between gap-2 rounded-xl px-3 py-2 hover:bg-[var(--bg-input)]"
            >
              <div class="flex min-w-0 flex-1 items-center gap-2">
                <input
                  type="checkbox"
                  class="h-4 w-4 rounded text-indigo-600"
                  :checked="selectedSeriesIds.includes(String(s.id))"
                  @change="emit('toggle-series', s.id)"
                />
                <span class="truncate font-bold text-[var(--text-main)]">{{ s.title }}</span>
              </div>
              <span class="shrink-0 text-[11px] text-[var(--text-muted)]">
                폴더 {{ s.totalFolderCount }}개 · {{ s.episodeCount }}화
              </span>
            </label>
          </div>
        </div>

        <div class="flex items-center justify-end gap-2 pt-2">
          <button
            type="button"
            class="rounded-xl border border-[var(--border-color)] px-4 py-2 font-bold text-[var(--text-secondary)]"
            @click="emit('close')"
          >
            취소
          </button>
          <button
            type="button"
            class="rounded-xl bg-blue-600 px-5 py-2 font-extrabold text-white hover:bg-blue-500"
            @click="emit('confirm')"
          >
            선택한 시리즈 하나로 합치기
          </button>
        </div>
      </div>
    </div>
  </Teleport>
</template>
