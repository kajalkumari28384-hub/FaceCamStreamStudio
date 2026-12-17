# FaceCam Stream Studio

Lightweight, battery-optimized Android app (Kotlin + Jetpack Compose + CameraX) for vertical YouTube Live Streaming:
- **Zero Mic Access:** No `RECORD_AUDIO` permission so YouTube Live keeps 100% mic priority.
- **Battery Saver Camera Engine:** Caps CameraX preview to crisp 720p @ 24–30 FPS and uses `PixelFormat.OPAQUE` to avoid GPU alpha-blending overhead and prevent OS transparency dimming.
- **Adjustable Split Ratio:** One-tap `20/80`, `30/70`, `40/60`, `50/50` presets + smooth `20%–55%` height slider.
- **Compact Corner Controls (Flush Fit):**
  - Top-Left compact **Lock/Unlock (`🔒`/`🔓`)** button right on the FaceCam corner (100% full camera opacity when locked).
  - Top-Right compact **Pencil (`✎`)** button to launch/toggle the floating Annotation Tool.
- **4-Side Outer-Edge Crop + Proportional Resize (Unlocked Only):**
  - Ultra-thin edge crop bars flush on the outer border (never intrude into your face).
  - Compact bottom-right `⤡` corner handle returns to normal proportional resize.
