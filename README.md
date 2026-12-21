# APK Explorer

[![Descargas](https://img.shields.io/github/downloads/egodivergente/apk-explorer/total)](https://github.com/egodivergente/apk-explorer/releases)

**Recorre tus apps Android, captura sus pantallas y llévate el resultado ordenado para revisarlo.** Gratis, de código abierto, local y sin cuentas.

Nació para revisar el diseño de mis propias apps: ver todas sus pantallas de un vistazo, compararlas antes y después de un cambio y detectar lo que falla. Sirve igual para QA, para documentar una app o para preparar capturas de una ficha de tienda.

Hay dos formas de usarlo:

| | Qué es | Cómo se maneja |
|---|---|---|
| **[App Android](android/README.md)** | Observa la app que tú navegas y captura con un botón de la notificación. Pinta de negro los campos de texto antes de guardar, te deja revisar y quitar capturas, y compara el antes y el después. | Desde el móvil, con [Shizuku](https://shizuku.rikka.app/). |
| **[Herramienta de PC](pc/README.md)** | Explora una APK por ADB, genera una galería HTML y un mapa de navegación, y puede renderizar pantallas Compose y XML desde el código. Pensada también para agentes de IA. | Desde Windows o Linux, con Python y ADB. |

## Descargar

**La APK está en [Releases](https://github.com/egodivergente/apk-explorer/releases).** Requiere Android 14 o superior y Shizuku. Google Play: próximamente.

> **Estado:** versión preliminar (0.5.0-preview). Cubre parte de cada app, no toda: las pantallas con Canvas, juegos, gestos especiales o contenido dependiente del servidor pueden necesitar recorridos propios. Las capturas pueden mostrar datos privados: revísalas antes de compartirlas.

## Mejor con NoteShot

**[NoteShot](https://github.com/egodivergente/noteshot-app)** deja marcar imágenes con flechas, marcos y notas y las exporta en un ZIP con un `LEEME-PARA-IA.md` listo para dárselo a un agente de IA. El flujo: capturas las pantallas con APK Explorer, abres las imágenes del ZIP compartiéndolas con NoteShot y señalas lo que falla. Un botón directo «Enviar a NoteShot» desde APK Explorer está pendiente.

## Privacidad

Todo ocurre en tu dispositivo o en tu equipo. No hay servidores ni cuentas, y las capturas no se envían a ningún sitio. La app protege los campos de texto, pero **no oculta el resto del contenido visible**: revisa las imágenes antes de compartirlas.

## Licencia

MIT. Hecho por [egodivergente](https://github.com/egodivergente) · [egodivergente.com](https://egodivergente.com)
