# 姿勢骨架包（2026-12-19，杏奈教材 DWPose 抽取）

55 張可用骨架圖（99 張教材抽取，偵測器對動畫綠幕小人成功率約一半，空骨架已剔除）。
表情變體（pet_idle_*）姿勢與 idle 相同、共用一張骨架即可，不必逐張。
用途：ControlNet OpenPose 控制圖。雷姆套骨架即可站同姿勢，不用重出姿勢圖。
用法：ComfyUI LoadImage 載入骨架圖 -> ControlNetApply（OpenPose 模型，strength 0.8-1.0）-> KSampler。
注意：骨架比例是杏奈的，角色比例不同時可等比例縮放；睡姿/趴姿為橫式。
檔名即姿勢名，_pose.png 結尾。抽取工具 DWPreprocessor（detect hand/body/face，resolution 1024）；
第二輪以去背白底裁切放大重抽，救回 18 張。
