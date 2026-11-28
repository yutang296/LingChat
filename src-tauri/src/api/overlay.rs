use crate::api::data_dir;

/// 把桌宠状态写到 `data_dir/overlay_state.json`。
///
/// Android 原生悬浮窗（OverlayPetService）每 1.2 秒读一次这个文件，
/// 用它决定：显示/隐藏、缩放、当前表情、要不要冒气泡。
/// 用文件而不是 IPC，是为了绕开「原生服务 ↔ WebView」的桥接复杂度。
#[tauri::command]
pub fn overlay_state_write(json: String) -> Result<(), String> {
    let dir = data_dir();
    std::fs::create_dir_all(&dir).map_err(|e| format!("创建 data 目录失败: {e}"))?;
    std::fs::write(dir.join("overlay_state.json"), json)
        .map_err(|e| format!("写入 overlay_state.json 失败: {e}"))
}
