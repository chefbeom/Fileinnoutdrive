import "./assets/main.css";
import "./assets/theme.css";

import { createApp } from "vue";
import { createPinia } from "pinia";

import App from "./App.vue";
import router from "./router/index.js";
import { initTheme } from "./utils/theme.js";

initTheme();

const app = createApp(App);

app.use(createPinia());
app.use(router);

// 서비스 워커 등록
if ("serviceWorker" in navigator) {
  window.addEventListener("load", () => {
    navigator.serviceWorker
      .register("/sw.js")
      .then((registration) => {
        if (import.meta.env.DEV)
          console.debug("ServiceWorker registration successful with scope: ", registration.scope);
        registration.update().catch(() => {});
      })
      .catch((error) => {
        if (import.meta.env.DEV) console.debug("ServiceWorker registration failed: ", error);
      });
  });

  let refreshing = false;
  navigator.serviceWorker.addEventListener("controllerchange", () => {
    if (refreshing) return;
    refreshing = true;
    window.location.reload();
  });
}

app.mount("#app");
