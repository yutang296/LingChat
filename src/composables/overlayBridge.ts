import { watch } from "vue";
import { invoke } from "@tauri-apps/api/core";
import router from "../router";
import pinia from "../stores";
import { useSettingsStore } from "../stores/modules/settings";

/**
 * 把「是否该显示悬浮桌宠 / 缩放」写进 data_dir/overlay_state.json。
 *
 * 规则：进入 /pet（桌宠页）就开，离开就关 —— 复用已有的入口，
 * 不再另造一个开关。桌面端也会写这个文件，没有副作用。
 */

let installed = false;

async function push(enabled: boolean) {
  try {
    const settings = useSettingsStore(pinia);
    const payload = {
      enabled,
      scale: settings.pet?.scale ?? 1,
      emotion: "",
      text: "",
    };
    await invoke("overlay_state_write", { json: JSON.stringify(payload) });
  } catch (e) {
    // 桌面端没有这个命令时静默失败，不影响正常使用
  }
}

export function installOverlayBridge() {
  if (installed) return;
  installed = true;

  watch(
    () => router.currentRoute.value.path,
    (path) => {
      void push(path === "/pet");
    },
    { immediate: true }
  );

  const settings = useSettingsStore(pinia);
  watch(
    () => settings.pet?.scale,
    () => {
      if (router.currentRoute.value.path === "/pet") {
        void push(true);
      }
    }
  );
}
