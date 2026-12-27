# GoPro Cam — AI enhancement modes

## Local mode (private, offline after model download)
- NAFNet SIDD ONNX model runs on-device through ONNX Runtime.
- Existing conservative tone/shadow processing runs locally after denoising.
- Original SD bytes remain untouched; saved output uses the existing EXIF-copy and SHA-256 manifest flow.
- No photo is uploaded in local mode.

## Cloud mode (opt-in, free service subject to limits)
- Uses the public Hugging Face Space `CaiYuanhao/Retinexformer` through its Gradio API.
- API endpoint: `/enhance`.
- Parameters currently selected: `LOL_v1.pth`, gamma 1.0, max edge 1280 px, self-ensemble off, output brightness 1.0.
- Uses the official `@gradio/client` browser package from jsDelivr.
- The user must explicitly check the cloud-upload consent box before the image is sent.
- Image uploads are capped at 15 MB in this UI.
- The app routes cloud traffic over a validated Internet connection (including requesting cellular when available) and restores the GoPro Wi-Fi binding afterwards.
- Cloud output is normalized to JPEG and saved through the same EXIF + SHA-256 path as other edited images.

## Privacy and reliability
- Cloud mode sends the selected photo to Hugging Face. Do not use it for private images unless the user accepts that transfer.
- Hugging Face ZeroGPU availability, queue time and free quotas are controlled by the provider and can change. This is not an unlimited guaranteed free API.
- If cloud mode is unavailable, use Local mode.
- Retinexformer is a low-light enhancement model, not a generative object/face replacement model. Nevertheless, no enhancement model can guarantee pixel-identical faces or perfectly preserve every fine detail; compare the result with the original before saving.
- Real-ESRGAN is intentionally not chained automatically: super-resolution can synthesize texture and is not a faithful restoration step for this app's no-invention requirement.

## Known implementation boundary
- Retinexformer is currently cloud-only in this release. Running it locally on Android would require converting and validating a compatible ONNX/TFLite model and profiling memory/latency on the target phone.
- The local mode is NAFNet + conservative tonal processing, not a multi-network cascade.
