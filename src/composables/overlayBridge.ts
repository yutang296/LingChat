import { watch } from "vue";
import { invoke } from "@tauri-apps/api/core";
import pinia from "../stores";
import { useSettingsStore } from "../stores/modules/settings";
import { useGameStore } from "../stores/modules/game";

/**
 * 把桌宠状态写进 data_dir/overlay_state.json，供 Android 原生悬浮窗轮询。
 *
 * 字段：
 *   enabled  —— 是否启用悬浮桌宠（设置里那个开关，默认开）
 *   scale    —— 复用已有的 pet.scale（长按菜单里的 小/中/大 也写这个值）
 *   emotion  —— 当前表情名，对应 avatar/<表情>.webp
 *   text     —— 最新一句台词，悬浮窗会冒气泡
 *
 * 注意：这里**不再**按路由判断开关。之前按 /pet 判断，导致在聊天页时写入
 * enabled:false，悬浮窗刚画出来就被收掉（表现为闪 0.1 秒）。
 */

let installed = false;

export async function pushOverlayState() {
  try {
    const settings = useSettingsStore(pinia);
    const game: any = useGameStore(pinia);
    const pet: any = settings.pet;
    const enabled = pet?.overlayEnabled !== false;
    const role: any = game.gameRoles?.[game.mainRoleId];
    const last: any = game.dialogHistory?.[game.dialogHistory.length - 1];
    const payload = {
      enabled,
      scale: settings.pet?.scale ?? 1,
      emotion: last?.emotion || role?.emotion || "",
      text: enabled ? last?.content ?? "" : "",
    };
    await invoke("overlay_state_write", { json: JSON.stringify(payload) });
  } catch (e) {
    // 桌面端或命令不可用时静默失败
  }
}

export function installOverlayBridge() {
  if (installed) return;
  installed = true;

  const settings = useSettingsStore(pinia);
  const game: any = useGameStore(pinia);

  watch(
    () => {
      const last: any = game.dialogHistory?.[game.dialogHistory.length - 1];
      const role: any = game.gameRoles?.[game.mainRoleId];
      return [
        last?.content ?? "",
        last?.emotion ?? role?.emotion ?? "",
        settings.pet?.scale ?? 1,
        (settings.pet as any)?.overlayEnabled !== false,
      ];
    },
    () => {
      void pushOverlayState();
    },
    { immediate: true, deep: false }
  );
}
