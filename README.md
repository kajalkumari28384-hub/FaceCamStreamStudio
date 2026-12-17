# FaceCam Stream Studio

Lightweight Android app (Kotlin + Jetpack Compose + CameraX) for vertical YouTube Live Streaming:
- **Zero Mic Access:** No `RECORD_AUDIO` permission so YouTube Live keeps 100% mic priority.
- **Adjustable Split Ratio:** One-tap `20/80`, `30/70`, `40/60`, `50/50` presets + smooth `20%–55%` height slider.
- **Free Move, Proportional Resize & Lock/Unlock:** Drag the unlocked FaceCam anywhere on screen, resize the rectangle from the bottom-right corner handle (`⤡`) while keeping the exact same face framing, and tap the **Lock (`🔒`)** button inside the floating Pencil menu to lock it in place and let touches pass through to apps underneath.
- **Floating Screen Annotation Tool:** Draggable middle-right trigger with Arrow, Rectangle, Circle/Oval, Color Switcher (Red, Yellow, Cyan), FaceCam Lock/Unlock, One-Tap Clear All, and Pass-Through mode.
- **Automated APK Build:** Push to `main` (or trigger manually in GitHub Actions) to build `app-debug.apk`.
