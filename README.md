# APK Explorer

[![Versión](https://img.shields.io/github/v/release/egodivergente/apk-explorer?label=versi%C3%B3n)](https://github.com/egodivergente/apk-explorer/releases/latest)
[![Descargas](https://img.shields.io/github/downloads/egodivergente/apk-explorer/total?label=descargas)](https://github.com/egodivergente/apk-explorer/releases)
[![Licencia MIT](https://img.shields.io/badge/licencia-MIT-blue)](LICENSE)

**Recorre tus apps Android, captura sus pantallas y llévate el resultado ordenado para revisarlo.** Gratis, de código abierto, local y sin cuentas. [Read this in English](README.en.md).

<p>
  <img src="android/fastlane/metadata/android/es-ES/images/phoneScreenshots/1-resultados.png" width="24%" alt="Resultados de un recorrido">
  <img src="android/fastlane/metadata/android/es-ES/images/phoneScreenshots/2-galeria.png" width="24%" alt="Galería con las pantallas de una app">
  <img src="android/fastlane/metadata/android/es-ES/images/phoneScreenshots/3-comparar.png" width="24%" alt="La misma pantalla antes y después">
  <img src="android/fastlane/metadata/android/es-ES/images/phoneScreenshots/4-exportar.png" width="24%" alt="Revisión de las capturas antes de exportar">
</p>

Nació para revisar el diseño de mis propias apps: ver todas sus pantallas de un vistazo, compararlas antes y después de un cambio y detectar lo que falla. Sirve igual para hacer pruebas, documentar una app o preparar las capturas de una ficha de tienda.

Hay tres formas de usarlo:

| | Qué hace | Desde dónde |
|---|---|---|
| **[App Android](android/README.md)** | Captura mientras navegas tú, o recorre la app sola en una pantalla virtual. Guarda cada sesión, compara el antes y el después y exporta un ZIP que revisas antes. Con **Auditoría completa** busca fallos y los mide. | El móvil, con [Shizuku](https://shizuku.rikka.app/). |
| **[Herramienta de PC](pc/README.md)** | Explora una APK por ADB, genera una galería HTML y un mapa de navegación, y puede dibujar pantallas Compose y XML desde el código. También [reproduce un fallo y comprueba su arreglo](AUDITS.md). | Windows o Linux, con Python y ADB. |
| **[Agentes de IA (plugin y MCP)](MCP.md)** | Claude Code, Codex, Cursor u otro agente recorre tus apps con el motor de la app, mira cada captura con sus botones y medidas, y hace una auditoría visual. Por defecto, solo de las apps que estás desarrollando. | ADB desde el ordenador, o Termux en el móvil. |

El plugin para agentes se instala con una orden: `/plugin install apk-explorer --marketplace egodivergente/apk-explorer` en Claude Code. [Codex, Antigravity y los demás](MCP.md#instalarlo-como-plugin).

> La **Auditoría completa**, el botón flotante, la captura larga, el vídeo y las capturas sin límite ya están en el código, pero aún no en la 1.1.0 que se descarga. Llegarán con la próxima versión.

## Descargar

**La APK está en la [última versión](https://github.com/egodivergente/apk-explorer/releases/latest).** Android 14 o superior y Shizuku. Google Play: próximamente.

Qué cambia en cada versión: [CHANGELOG](CHANGELOG.md).

## Mejor con NoteShot

**[NoteShot](https://github.com/egodivergente/noteshot-app)** marca imágenes con flechas, marcos y notas y las exporta en un ZIP listo para un agente de IA. Exporta las pantallas con APK Explorer, descomprime el ZIP, comparte las imágenes con NoteShot y señala lo que falla.

## Privacidad

Todo ocurre en tu móvil o en tu equipo. La app Android no tiene permiso de Internet, y las capturas solo salen de ahí cuando tú las exportas. Antes de guardar tapa de negro los campos de texto y las contraseñas, pero **no oculta el resto del contenido visible**: revisa las imágenes antes de compartirlas.

[Política de privacidad completa](https://egodivergente.com/apk-explorer/privacidad/).

## Licencia

[MIT](LICENSE). Hecho por [egodivergente](https://github.com/egodivergente) · [egodivergente.com](https://egodivergente.com)
