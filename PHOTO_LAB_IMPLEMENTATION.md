# GoPro Cam — Laboratorio fotográfico fiel

## Estado de esta rama

Esta rama prepara la base de integración sin alterar `main`.

- Dependencia ONNX Runtime Android añadida.
- Clase `LocalAiEnhancer` para detectar y copiar un modelo ONNX desde assets.
- La integración no contiene un modelo entrenado ni ejecuta inferencia todavía.
- No se ha activado ningún servicio en la nube ni se envían fotos fuera del dispositivo.
- La galería SD sigue usando los endpoints GoPro ya presentes en `index.html`.

## Modelo que falta

Añadir un modelo de restauración/denoise compatible en:

`app/src/main/assets/nafnet_denoise_256.onnx`

Contrato que debe validarse antes de habilitar inferencia:
- entrada float32 NCHW: [1, 3, 256, 256]
- salida float32 NCHW: [1, 3, 256, 256]
- RGB normalizado a [0, 1]
- modelo de denoise/restauración, no difusión, face restoration, inpainting ni super-resolution generativa.

No se debe renombrar un checkpoint PyTorch (.pth) a .onnx: requiere exportación real y validación numérica. NAFNet publica implementaciones y checkpoints, pero el exportador ONNX y el modelo concreto deben probarse con fotos GoPro antes de distribuir el APK.

## Política de fidelidad

1. Original inmutable; toda salida se guarda como archivo nuevo.
2. Sin face swap, face restoration, inpainting, diffusion ni generación de objetos.
3. No se promete recuperación de información que el sensor no capturó.
4. Intensidad conservadora y vista comparativa.
5. La opción nube será opt-in, apagada por defecto y requerirá endpoint HTTPS y consentimiento explícito. No incluir claves API dentro del APK.

## Próximos pasos técnicos

1. Implementar listado paginado de `gpMediaList` y miniaturas por carpeta/archivo.
2. Añadir lectura y decodificación nativa para no transportar fotos completas como Base64 por el puente JavaScript.
3. Exportar un checkpoint NAFNet denoise a ONNX y validar dimensiones, rango, calidad y consumo de memoria.
4. Implementar inferencia por mosaicos (tiles) para fotos de resolución completa.
5. Añadir aceleración por hardware solo después de medir el rendimiento en el teléfono destino.
6. Añadir proveedor nube opcional detrás de una interfaz separada, sin fallback automático.

## Dependencia y compatibilidad

ONNX Runtime Android se integra desde Maven. La primera validación debe usar CPU para resultados reproducibles; el proveedor NNAPI no se activa automáticamente porque su rendimiento depende del dispositivo y Android lo ha marcado como obsoleto.
