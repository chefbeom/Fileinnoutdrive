import { createRouter, createWebHistory } from "vue-router";
import { useAuthStore } from "@/stores/useAuthStore.js";
import NotFound from "@/views/NotFound.vue";

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: "/",
      name: "intro",
      component: () => import("../views/IntroduceView.vue"),
      meta: { title: "소개 - FileInNOut", requiresAuth: false },
    },
    {
      path: "/login",
      name: "login",
      component: () => import("../views/user/LoginView.vue"),
      meta: { title: "로그인", requiresAuth: false },
    },
    {
      path: "/signup",
      name: "signup",
      component: () => import("../views/user/SignUpView.vue"),
      meta: { title: "회원가입", requiresAuth: false },
    },
    {
      path: "/payment",
      name: "payment",
      component: () => import("../views/PaymentView.vue"),
      meta: { title: "요금제", requiresAuth: false },
    },
    {
      path: "/main",
      name: "main",
      redirect: "/main/home",
      component: () => import("../views/MainView.vue"),
      meta: { requiresAuth: true },
      children: [
        {
          path: "home",
          name: "home",
          component: () => import("../views/dashboard/HomeView.vue"),
          meta: { title: "홈", requiresAuth: true },
        },
        {
          path: "favorites",
          name: "favoriteFile",
          component: () => import("../views/dashboard/FavoriteFileView.vue"),
          meta: { title: "즐겨찾기", requiresAuth: true },
        },
        {
          path: "secret-favorites",
          name: "secretFavorites",
          component: () => import("../views/dashboard/SecretFavoritesView.vue"),
          meta: { title: "비밀 즐겨찾기", requiresAuth: true },
        },
        {
          path: "media",
          name: "media",
          component: () => import("../views/dashboard/MediaView.vue"),
          meta: { title: "미디어 스트리밍", requiresAuth: true },
        },
        {
          path: "photos",
          name: "photos",
          component: () => import("../views/dashboard/PhotosView.vue"),
          meta: { title: "사진첩", requiresAuth: true },
        },
        {
          path: "secret-media",
          name: "secretMedia",
          component: () => import("../views/dashboard/SecretMediaView.vue"),
          meta: { title: "비밀 미디어", requiresAuth: true },
        },
        {
          path: "secret-photos",
          name: "secretPhotos",
          component: () => import("../views/dashboard/SecretPhotosView.vue"),
          meta: { title: "비밀 사진첩", requiresAuth: true },
        },
        {
          path: "drive",
          name: "drive",
          redirect: { name: "home" },
          meta: { title: "홈", requiresAuth: true },
        },
        {
          path: "shareFile",
          name: "shareFile",
          component: () => import("../views/dashboard/ShareFileView.vue"),
          meta: { title: "공유 문서함", requiresAuth: true },
        },
        {
          path: "recentFile",
          name: "recentFile",
          component: () => import("../views/dashboard/RecentFileView.vue"),
          meta: { title: "최근 문서함", requiresAuth: true },
        },
        {
          path: "trash",
          name: "trash",
          component: () => import("../views/dashboard/TrashView.vue"),
          meta: { title: "휴지통", requiresAuth: true },
        },
        {
          path: "storage",
          name: "storage",
          component: () => import("../views/dashboard/StorageView.vue"),
          meta: { title: "저장용량", requiresAuth: true },
        },
        {
          path: "administrator",
          name: "administrator",
          component: () => import("../views/dashboard/AdministratorView.vue"),
          meta: { title: "관리자 페이지", requiresAuth: true, requiresAdmin: true },
        },
        // /main/* 하위의 잘못된 경로도 404로 보내기
        {
          path: ":pathMatch(.*)*",
          component: NotFound,
          name: "not_found",
          meta: { title: "404 - 페이지를 찾을 수 없습니다", requiresAuth: false },
        },
      ],
    },
    {
      path: "/pay",
      name: "pay",
      component: () => import("../views/Pay.vue"),
      meta: { title: "결제", requiresAuth: true },
    },
    {
      path: "/FindMember",
      name: "FindMember",
      component: () => import("../views/user/FindMember.vue"),
      meta: { title: "회원 찾기", requiresAuth: false },
    },
    {
      path: "/workspace/:pathMatch(.*)*",
      redirect: "/main/home",
    },
    {
      path: "/invite/:pathMatch(.*)*",
      redirect: "/main/home",
    },
    {
      path: "/share-link/:token",
      name: "publicShareLink",
      component: () => import("../views/PublicShareLinkView.vue"),
      meta: { title: "다운로드 링크 공유", requiresAuth: false },
    },
    {
      path: "/:pathMatch(.*)*",
      name: "notFound",
      component: NotFound,
      meta: { title: "404 - 페이지를 찾을 수 없습니다", requiresAuth: false },
    },
  ],
});

const GUEST_ENTRY_ROUTES = new Set(["intro", "login", "signup"]);
const GUEST_REFRESH_FAILED_KEY = "FILEINNOUT_GUEST_REFRESH_FAILED";

const readGuestRefreshFailedHint = () => {
  try {
    return globalThis.sessionStorage?.getItem?.(GUEST_REFRESH_FAILED_KEY) === "1";
  } catch {
    return false;
  }
};

const writeGuestRefreshFailedHint = (failed) => {
  try {
    if (failed) {
      globalThis.sessionStorage?.setItem?.(GUEST_REFRESH_FAILED_KEY, "1");
    } else {
      globalThis.sessionStorage?.removeItem?.(GUEST_REFRESH_FAILED_KEY);
    }
  } catch {
    // ignore storage errors
  }
};

let guestRefreshFailed = readGuestRefreshFailedHint();

router.beforeEach(async (to, from, next) => {
  const authStore = useAuthStore();

  if (authStore.token) {
    guestRefreshFailed = false;
    writeGuestRefreshFailedHint(false);
  } else if (from?.meta?.requiresAuth || readGuestRefreshFailedHint()) {
    guestRefreshFailed = true;
    writeGuestRefreshFailedHint(true);
  }

  // Protected routes and initial entry on guest routes try refresh-token based session restore before redirecting.
  const isGuestEntryRoute = GUEST_ENTRY_ROUTES.has(to.name);
  const needsSession = Boolean(
    to.meta.requiresAuth || to.meta.requiresAdmin || (isGuestEntryRoute && !guestRefreshFailed)
  );
  const isAuthenticated = needsSession
    ? await authStore.ensureSession()
    : authStore.token
      ? true
      : authStore.checkLogin();

  if (needsSession && !isAuthenticated) {
    guestRefreshFailed = true;
    writeGuestRefreshFailedHint(true);
  }

  if (isAuthenticated && isGuestEntryRoute) {
    return next({ name: "home", replace: true });
  }

  const adminEmail = String(authStore.user?.email || "").toLowerCase();
  const adminRole = String(authStore.user?.role || "").toUpperCase();
  const isAdministrator = adminRole.includes("ADMIN") || adminEmail === "administrator@administrator.adm";

  // Navigation guard.
  if (to.meta.requiresAuth) {
    if (!isAuthenticated) {
      return next({ name: "login" });
    }
  }

  if (to.meta.requiresAdmin && !isAdministrator) {
    return next({ name: isAuthenticated ? "home" : "login" });
  }

  next();
});

export default router;
