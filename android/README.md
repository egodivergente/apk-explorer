# APK Explorer para Android

La app Android de [APK Explorer](../README.md): captura las pantallas de tus apps desde el propio móvil con [Shizuku](https://shizuku.rikka.app/) y exporta un ZIP para revisarlas, compartirlas o anotarlas con [NoteShot](https://github.com/egodivergente/noteshot-app).

**Requisitos:** Android 14 o superior y Shizuku en marcha. La app te guía para instalarla e iniciarla. En español e inglés.

> La **Auditoría completa**, el botón flotante, la captura larga, el vídeo y las capturas sin límite ya están en el código, pero aún no en la 1.1.0 que se descarga. Llegarán con la próxima versión.

## Qué hace

- **Capturar mientras navego:** tú te mueves por la app y tocas el botón flotante en cada pantalla que quieras. Un toque captura, dos hacen una captura larga desplazando el contenido, tres graban un vídeo sin sonido y mantenerlo pulsado abre el menú para terminar o esconder el botón. Si no permites mostrarlo sobre otras aplicaciones, usa **Capturar** en la notificación; la captura larga y el vídeo necesitan el botón. APK Explorer no pulsa nada: solo desplaza, y solo en la captura larga. Si la app no está delante o algo la tapa, no captura.
- **Recorrido automático:** abre la app en una pantalla virtual y pulsa menús, pestañas y detalles por su cuenta, mientras tú sigues usando el móvil. Evita comprar, enviar, borrar y cambiar ajustes. Antes de empezar escribes cuántas capturas guardar como máximo: cualquier número entero desde 1. Se detiene justo ahí, cuando no quedan acciones seguras o cuando deja de avanzar: 18 acciones exploratorias, 160 acciones u 8 minutos seguidos sin una pantalla nueva.
- **Auditoría completa:** un recorrido, automático o contigo al mando, que además busca fallos de diseño, accesibilidad, navegación y rendimiento, y te da una lista con sus pasos y pruebas ([qué mide](../AUDITS.md)).
- **Resultados:** una galería por sesión y un historial con todas las sesiones guardadas.
- **Comparar:** marca una sesión como referencia, repite el mismo recorrido tras actualizar la app y mira cada pantalla antes y después.
- **Revisar y exportar:** eliges qué capturas salen, con aviso en las que pueden llevar datos personales. Los datos técnicos (textos de pantalla y recorrido) son opcionales.
- **Borrar:** una sesión suelta desde su historial, o todo de una vez desde el menú.

## Qué debes saber

- El recorrido automático usa la app instalada, **con tu sesión y tus datos**, y la abre desde el principio: guarda antes lo que tengas a medias. Ninguna regla es perfecta: si dentro hay algo importante, usa una cuenta de prueba.
- Reconoce los botones delicados por su texto, en español e inglés. En una app en otro idioma, usa **Capturar mientras navego**.
- La captura larga une dos tramos solo si ve las mismas filas en ambos. Con contenido que cambia solo, listas que cargan despacio o muchas filas iguales se para antes y guarda lo que lleva. El tope son 20 000 píxeles de alto.
- Para grabar, elige en Android «Una sola aplicación» y la misma app de la sesión: si compartes toda la pantalla, el vídeo se rechaza. Dura 3 minutos como mucho, se para al girar el móvil y no lleva sonido. Las pantallas que una app protege salen en negro.
- No llega a todo. Los juegos, los lienzos propios, los gestos especiales y lo que depende de un servidor pueden quedar fuera.
- Antes de guardar tapa de negro los campos de texto, las contraseñas y las ventanas de otras apps. **El resto de lo que se ve no se oculta**: revisa las imágenes antes de compartirlas.
- Mientras hay una sesión en marcha, el motor trabaja en `/data/local/tmp/apk-explorer/`, una carpeta a la que llegan ADB y Shizuku. La última sesión se queda ahí para poder recuperarla y se elimina al borrarla en la app, o en cuanto se vuelva a conectar Shizuku.
- Los agentes de IA pueden usar el mismo motor por ADB o Termux ([MCP.md](../MCP.md)). Sus sesiones van en `/data/local/tmp/apk-explorer-agent/`, aparte de las tuyas, y nunca hay dos recorridos a la vez: si uno está en marcha, el otro recibe un aviso.
- La app no tiene permiso de Internet y queda fuera de las copias de seguridad y de la transferencia a otro móvil.

## Compilar

JDK 17 y Android SDK 36. Java, sin más dependencias que Shizuku.

```
./gradlew ciReleaseApk
```

| Tarea | Qué hace |
|---|---|
| `ciReleaseApk` | Pruebas unitarias, lint y APK compactada con R8, sin firmar. |
| `ciRelease` | Pruebas unitarias, lint y el paquete AAB para Google Play, sin firmar. |

La ficha de Google Play y sus declaraciones están en [`fastlane/`](fastlane/metadata/android) y [`docs/google-play.md`](docs/google-play.md).
