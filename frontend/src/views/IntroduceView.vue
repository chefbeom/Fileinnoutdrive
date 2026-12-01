<script setup>
import BrandLogoIcon from "@/components/BrandLogoIcon.vue";
import IntrodHeader from "@/components/IntrodHeader.vue";
import { computed } from "vue";
import { useAuthStore } from "@/stores/useAuthStore.js";

// 스토어에서 로그인 상태(토큰 유무) 감지
const authStore = useAuthStore();
const isLoggedIn = computed(() => !!authStore.token);
</script>

<template>
  <div class="bg-white font-sans">
    <IntrodHeader></IntrodHeader>

    <section class="pt-20 pb-24 px-6 md:px-12 text-center">
      <h1 class="text-4xl md:text-6xl font-bold text-slate-900 leading-tight mb-6 tracking-tight">
        모든 파일을 한곳에,<br class="hidden md:block" />
        팀 공유와 보안을 하나의 드라이브에서.
      </h1>
      <p class="text-2g text-slate-550 max-w-2xl mx-auto mb-10 leading-relaxed">
        강력한 클라우드 드라이브와 암호화 비밀 공간, 실시간 팀 채팅의 결합.<br />
        FileInNOut으로 흩어진 파일들을 안전하게 모으고 스마트한 업무 환경을 경험하세요.
      </p>

      <div class="flex justify-center gap-4 mb-16">
        <RouterLink
          v-if="!isLoggedIn"
          to="/login"
          class="bg-blue-600 text-white px-6 py-3 rounded-lg font-bold text-lg hover:bg-blue-700 transition-colors shadow-lg shadow-blue-200"
        >
          시작하기 <i class="fa-solid fa-arrow-right ml-2 text-sm"></i>
        </RouterLink>
        <RouterLink
          v-else
          to="/main/home"
          class="bg-indigo-600 text-white px-6 py-3 rounded-lg font-bold text-lg hover:bg-indigo-700 transition-colors shadow-lg shadow-indigo-200"
        >
          드라이브로 가기 <i class="fa-solid fa-arrow-right ml-2 text-sm"></i>
        </RouterLink>
      </div>

      <div class="max-w-5xl mx-auto p-2 bg-slate-100 rounded-2xl shadow-xl overflow-hidden">
        <img
          src="../assets/images/Dashboard.png"
          alt="FileInNOut 대시보드 화면 미리보기"
          class="w-full rounded-xl border border-slate-200/50"
        />
      </div>
    </section>

    <section class="py-24 bg-slate-50 px-6 md:px-12">
      <div class="max-w-6xl mx-auto">
        <div class="text-center mb-16">
          <h2 class="text-3xl font-bold text-slate-900 mb-4">하나의 공간에서 완성되는 파일 관리</h2>
          <p class="text-slate-500">개인의 파일 보관부터 팀 공유 저장소와 미디어 스트리밍까지 완벽하게 지원합니다.</p>
        </div>
        <div class="grid md:grid-cols-3 gap-8">
          <div class="bg-white p-8 rounded-2xl shadow-sm border border-slate-100 hover:shadow-md transition-all group">
            <div
              class="w-14 h-14 bg-blue-50 text-blue-600 rounded-xl flex items-center justify-center text-2xl mb-6 group-hover:scale-110 transition-transform"
            >
              <i class="fa-solid fa-hard-drive"></i>
            </div>
            <h3 class="text-xl font-bold text-slate-800 mb-3">강력한 드라이브</h3>
            <p class="text-slate-500 leading-relaxed">
              모든 파일을 안전하게 저장하고, 직관적인 폴더 구조와 강력한 검색으로 빠르게 찾아보세요.
            </p>
          </div>
          <div class="bg-white p-8 rounded-2xl shadow-sm border border-slate-100 hover:shadow-md transition-all group">
            <div
              class="w-14 h-14 bg-indigo-50 text-indigo-600 rounded-xl flex items-center justify-center text-2xl mb-6 group-hover:scale-110 transition-transform"
            >
              <i class="fa-solid fa-shield-halved"></i>
            </div>
            <h3 class="text-xl font-bold text-slate-800 mb-3">비밀 공간 · 보안 공유</h3>
            <p class="text-slate-500 leading-relaxed">
              PIN 보호와 서버측 청크 암호화로 민감한 파일을 보호하고 만료 기한·비밀번호가 있는 공유 링크를 생성하세요.
            </p>
          </div>
          <div class="bg-white p-8 rounded-2xl shadow-sm border border-slate-100 hover:shadow-md transition-all group">
            <div
              class="w-14 h-14 bg-purple-50 text-purple-600 rounded-xl flex items-center justify-center text-2xl mb-6 group-hover:scale-110 transition-transform"
            >
              <i class="fa-solid fa-clapperboard"></i>
            </div>
            <h3 class="text-xl font-bold text-slate-800 mb-3">미디어 · 사진첩 · 팀 채팅</h3>
            <p class="text-slate-500 leading-relaxed">
              동영상 시리즈 이어보기, 사진 앨범 정리, 공유 저장소 및 실시간 팀 채팅까지 한곳에서 이용하세요.
            </p>
          </div>
        </div>
      </div>
    </section>

    <section class="py-24 px-6 md:px-12 max-w-6xl mx-auto flex flex-col md:flex-row items-center gap-12 md:gap-20">
      <div class="md:w-1/2 order-2 md:order-1">
        <div
          class="p-2 bg-slate-100 rounded-2xl shadow-lg overflow-hidden transform hover:-translate-y-1 transition-transform duration-300"
        >
          <img
            src="../assets/images/Drive.png"
            alt="FileInNOut 드라이브 화면"
            class="w-full rounded-xl border border-slate-200/50"
          />
        </div>
      </div>
      <div class="md:w-1/2 order-1 md:order-2 space-y-6">
        <span class="text-blue-600 font-bold text-sm uppercase tracking-wider">스마트 드라이브</span>
        <h2 class="text-3xl md:text-4xl font-bold text-slate-900 leading-tight">
          흩어진 파일을<br />한눈에 관리하세요
        </h2>
        <p class="text-lg text-slate-500 leading-relaxed">
          직관적인 인터페이스로 개인 파일부터 팀 공유 파일까지 손쉽게 관리할 수 있습니다. 즐겨찾기, 최근 파일, 강력한
          검색 기능으로 필요한 자료에 즉시 접근하세요.
        </p>
        <ul class="space-y-3 text-slate-600 font-medium">
          <li class="flex items-center gap-3">
            <i class="fa-solid fa-check text-blue-500"></i> 직관적인 폴더 및 대용량 고속 분할 업로드
          </li>
          <li class="flex items-center gap-3">
            <i class="fa-solid fa-check text-blue-500"></i> 팀원 간 간편한 파일 공유 및 공유 저장소 관리
          </li>
          <li class="flex items-center gap-3">
            <i class="fa-solid fa-check text-blue-500"></i> 다양한 파일 형식 미리보기 및 스트리밍
          </li>
        </ul>
      </div>
    </section>

    <section class="py-32 px-6 md:px-12 text-center bg-slate-900 relative overflow-hidden">
      <div
        class="absolute inset-0 opacity-10 bg-[radial-gradient(#3b82f6_1px,transparent_1px)] [background-size:20px_20px]"
      ></div>
      <div class="relative z-10 max-w-3xl mx-auto">
        <h2 class="text-3xl md:text-5xl font-bold text-white mb-6 leading-tight tracking-tight">
          더 이상 여러 도구를<br />오갈 필요가 없습니다.
        </h2>
        <p class="text-lg text-slate-300 mb-10 leading-relaxed">
          FileInNOut 하나로 파일 보관, 암호화 보안, 팀 공유와 채팅을 통합하고,<br class="hidden md:block" />
          가장 생산적인 업무 환경을 경험해보세요.
        </p>

        <RouterLink
          v-if="!isLoggedIn"
          to="/login"
          class="bg-blue-500 text-white px-8 py-4 rounded-xl font-bold text-lg hover:bg-blue-400 transition-all shadow-lg shadow-blue-500/20 active:scale-95"
        >
          무료로 시작하기
        </RouterLink>
        <RouterLink
          v-else
          to="/main/home"
          class="bg-indigo-500 text-white px-8 py-4 rounded-xl font-bold text-lg hover:bg-indigo-400 transition-all shadow-lg shadow-indigo-500/20 active:scale-95"
        >
          드라이브로 이동하기
        </RouterLink>
      </div>
    </section>

    <footer class="py-12 px-6 md:px-12 border-t border-slate-100 text-center md:text-left">
      <div class="max-w-6xl mx-auto flex flex-col md:flex-row justify-between items-center gap-6">
        <div class="flex items-center gap-3">
          <BrandLogoIcon class="w-9 h-9 shrink-0 rounded-[9px] shadow-md shadow-blue-200/80" />
          <p class="font-bold">FileInNOut</p>
        </div>
        <div class="flex gap-6 text-sm text-slate-500 font-medium">
          <a href="#" class="hover:text-blue-600 transition-colors">개인정보처리방침</a>
          <a href="#" class="hover:text-blue-600 transition-colors">이용약관</a>
          <a href="#" class="hover:text-blue-600 transition-colors">문의하기</a>
        </div>
        <p class="text-xs text-slate-400">© 2024 FileInNOut. 모든 권리 보유.</p>
      </div>
    </footer>
  </div>
</template>

<style>
/* Font Awesome CDN을 불러와야 아이콘이 정상적으로 보입니다. */
@import url("https://cdnjs.cloudflare.com/ajax/libs/font-awesome/6.4.2/css/all.min.css");
</style>
