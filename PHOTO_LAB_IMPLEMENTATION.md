# GoPro Cam — Laboratorio fotográfico fiel

## Implementación NAFNet

La rama incorpora NAFNet SIDD width-32 mediante ONNX Runtime Android.

- Modelo: `nafnet-sidd-w32.onnx`
- Origen: `tomfl/obscura-models` (conversión ONNX del checkpoint oficial NAFNet SIDD width-32).
- Licencia declarada: MIT; conservar atribución a Megvii Research / NAFNet.
- Tamaño esperado: 117,085,438 bytes.
- SHA-256 verificado: `092dc37894ee36f3ceef1359f73b0e566a24c9194138458cfd92b56d8f74647a`.
- Entrada/salida: float32 NCHW RGB [0,1], dimensiones múltiplos de 16.
- Inferencia por bloques 512×512 con solapamiento para reducir artefactos en bordes.
- El modelo se descarga solo después de pulsar el botón explícito; las fotografías nunca se envían a la nube.

## Flujo de uso

1. Conectar GoPro y abrir Galería de tarjeta SD.
2. Seleccionar una foto JPG.
3. Descargar NAFNet (~117 MB) una sola vez. La descarga usa una red con Internet, incluso si el proceso está enlazado al Wi-Fi local de GoPro.
4. Ejecutar Mejora con IA.
5. Comparar la vista previa con el original.
6. Guardar el resultado en `Pictures/GoPro/Enhanced`.

## Fidelidad y limitaciones

- No se utilizan difusión, face swap, face restoration, inpainting ni generación de objetos.
- El modelo reduce ruido; no puede recuperar información que el sensor no capturó.
- Se mezcla el resultado neuronal con el original con intensidad ajustable (25–65%).
- Se aplica una curva tonal suave después de la inferencia para levantar sombras con protección de luces.
- La salida conserva dimensiones y geometría de la fuente.
- El original de la tarjeta SD nunca se modifica.
- No se debe considerar la restauración como evidencia forense: todo denoiser puede alterar píxeles.

## Compatibilidad

La inferencia usa ONNX Runtime Android CPU. El primer uso puede tardar, especialmente en imágenes grandes; el procesamiento por tiles limita memoria. La aceleración NNAPI no está activada hasta medir compatibilidad y calidad en el dispositivo objetivo.

## Nube opcional

No hay proveedor de nube habilitado. La implementación actual es local tras la descarga inicial del modelo. No contiene API keys ni sube fotografías.

## Optimizaciones de v1.3

- La sesión ONNX se conserva en memoria durante la vida del proceso; no se vuelve a cargar el modelo para cada foto.
- Se verifica SHA-256 una vez por proceso, no en cada imagen.
- Los bloques 512×512 se combinan mediante límites calculados a partir del solapamiento para evitar huecos y sobreescrituras.
- La entrada IA usa el JPEG original descargado de la cámara, sin una recompresión intermedia desde Canvas.
- La interfaz muestra avance porcentual durante descarga y procesamiento.
- El guardado corre en un hilo de trabajo y muestra estado indeterminado mientras MediaStore codifica/escribe el JPEG.
- La exposición se adapta a la mediana de luminancia de la imagen con una curva suave que protege las altas luces.
- Se aplica realce de borde limitado sobre píxeles existentes; no se crean objetos ni texturas.
- La vista previa se reduce para la interfaz; el archivo guardado conserva la resolución procesada original.
