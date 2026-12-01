import api from "@/plugins/axiosinterceptor.js";

const VAPID_PUBLIC_KEY = import.meta.env.VITE_WEB_PUSH_PUBLIC_KEY || "";

const urlBase64ToUint8Array = (base64String) => {
  const padding = "=".repeat((4 - (base64String.length % 4)) % 4);
  const base64 = (base64String + padding).replace(/-/g, "+").replace(/_/g, "/");
  const rawData = window.atob(base64);
  return Uint8Array.from([...rawData].map((char) => char.charCodeAt(0)));
};

const subscribeWebPush = async () => {
  if (!("serviceWorker" in navigator) || !("PushManager" in window) || !("Notification" in window)) {
    return null;
  }
  if (!VAPID_PUBLIC_KEY) {
    console.info("Web push registration skipped because VITE_WEB_PUSH_PUBLIC_KEY is not configured.");
    return null;
  }

  try {
    const permission = await Notification.requestPermission();
    if (permission !== "granted") return null;
    const registration = await navigator.serviceWorker.register("/sw.js");
    let subscription = await registration.pushManager.getSubscription();
    if (!subscription) {
      subscription = await registration.pushManager.subscribe({
        userVisibleOnly: true,
        applicationServerKey: urlBase64ToUint8Array(VAPID_PUBLIC_KEY),
      });
    }
    const subscriptionJson = subscription.toJSON();
    const response = await api.post("/notification/subscribe", {
      endpoint: subscriptionJson.endpoint,
      keys: subscriptionJson.keys,
    });
    if (import.meta.env.DEV) console.debug("알림 구독 성공");
    return response.data;
  } catch (error) {
    console.error("알림 구독 실패:", error);
    throw error;
  }
};

const unsubscribeWebPush = async () => {
  try {
    const response = await api.post("/notification/unsubscribe");
    return response.data;
  } catch (error) {
    console.error("푸시 구독 비활성화 실패:", error);
    throw error;
  }
};

const getNotifications = async () => {
  try {
    const response = await api.get("/notification/list");
    return response.data;
  } catch (error) {
    console.error("알림 목록 조회 실패:", error);
    throw error;
  }
};

const markNotificationAsRead = async ({ id = null, uuid = null } = {}) => {
  try {
    const response = await api.patch("/notification/read", { id, uuid });
    return response.data;
  } catch (error) {
    console.error("알림 읽음 처리 실패:", error);
    throw error;
  }
};

const deleteNotification = async ({ id = null, uuid = null } = {}) => {
  try {
    const response = await api.delete("/notification", { data: { id, uuid } });
    return response.data;
  } catch (error) {
    console.error("알림 삭제 실패:", error);
    throw error;
  }
};

export default {
  subscribeWebPush,
  unsubscribeWebPush,
  getNotifications,
  markNotificationAsRead,
  deleteNotification,
};
