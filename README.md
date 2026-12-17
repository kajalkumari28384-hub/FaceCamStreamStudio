# FaceCam Stream Studio

Lightweight Android app (Kotlin + Jetpack Compose + CameraX) for vertical YouTube Live Streaming:
- **Zero Mic Access:** No `RECORD_AUDIO` permission so YouTube Live keeps 100% mic priority.
- **Adjustable Split Ratio:** One-tap `20/80`, `30/70`, `40/60`, `50/50` presets + smooth `20%–55%` height slider.
- **On-Frame Controls:**
  - Top-Left **Lock/Unlock (`🔒`/`🔓`)** directly on the FaceCam frame (when locked, touches pass through to apps behind it and frame cannot move/crop).
  - Top-Right **Pencil (`✎`)** directly on the FaceCam frame to launch/toggle the floating Annotation Tool without returning to the app.
- **4-Side Edge Crop + Proportional Resize (Unlocked Only):**
  - Drag the 4 edge bars (Top, Bottom, Left, Right) to crop/trim any side of the frame cleanly.
  - Drag the bottom-right `⤡` corner handle to return to normal proportional resize.
  - Drag anywhere on the frame to move it; 2-finger pinch to zoom.
- **Automated APK Build:** Push to `main` (or trigger manually in GitHub Actions) to build `app-debug.apk`.
