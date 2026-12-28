# APK Explorer en Google Play

Todo lo que pide Play Console, en el orden en que lo pide. Los textos y las imágenes de la ficha están en [`fastlane/metadata/android`](../fastlane/metadata/android), en español y en inglés.

## Crear la app

| Campo | Valor |
| --- | --- |
| Nombre | El de `title.txt` |
| Idioma predeterminado | Español (España) |
| Tipo | Aplicación, gratis |
| Categoría | Herramientas |
| Paquete | `com.egodivergente.apkexplorer` |
| Web | <https://github.com/egodivergente/apk-explorer> |
| Privacidad | <https://egodivergente.com/apk-explorer/privacidad/> |

### Firma

El APK de GitHub ya está en manos de usuarios con esta firma:

`f3d4d7aa99ac62547c0835b5f0f6365fa54f7f166540e3860d65b1f6155d86a3` (SHA-256 del certificado)

Al crear la primera versión, en «Firma de aplicaciones», hay que elegir **usar mi propia clave** y subir la misma. Si Google genera otra, quien tenga la versión de GitHub no podrá actualizar desde Play sin desinstalar. Esta elección no se puede deshacer.

## Contenido de la aplicación

| Apartado | Respuesta |
| --- | --- |
| Acceso a la app | **Restringido**: necesita Shizuku. Pegar las instrucciones de abajo |
| Anuncios | No contiene anuncios |
| Clasificación | Utilidad. «No» a todas las preguntas de contenido |
| Público objetivo | 18 años o más |
| Seguridad de los datos | No recopila ni comparte datos |
| ID de publicidad | No lo usa |
| Funciones financieras y de salud | Ninguna |
| App gubernamental o de noticias | No |

APK Explorer no declara el permiso de Internet, así que no puede enviar nada por su cuenta. Las capturas se quedan en el móvil hasta que la persona exporta el ZIP.

### Instrucciones para quien revisa la app

Sin esto, la revisión se queda en la pantalla que pide Shizuku.

> APK Explorer inspects the design of an app on your phone. It needs Shizuku, a free app that grants shell access after the user starts it. No account is needed.
>
> 1. Install Shizuku from Google Play: `moe.shizuku.privileged.api`.
> 2. Turn on Developer options and Wireless debugging in Android settings.
> 3. In Shizuku, choose "Start via Wireless debugging", tap "Pairing", type the code Android shows, then tap "Start".
> 4. Open APK Explorer and tap "Allow" when Shizuku asks.
> 5. Choose any installed app and tap "Automatic run", then "Start". Allow notifications: that is where the button to stop is. The run opens on a virtual screen while you keep using the phone.
> 6. Open "Results" to see the captures, or "Review and export" to choose which ones go into the ZIP.

## Servicio en primer plano

### `specialUse`: los controles de la sesión

- **Caso de uso**: controles, en la notificación y en un botón flotante opcional, para una inspección que la persona ha iniciado.
- **Qué hace**: mientras dura la sesión, la notificación y el botón flotante permiten capturar la pantalla actual y detener la inspección sin volver a APK Explorer. Empieza cuando la persona pulsa el botón y termina con la sesión. Ningún otro tipo de servicio describe estos controles.
- **Si se aplaza**: la persona ya está en la otra app y no tendría con qué capturar.
- **Si se interrumpe**: la sesión sigue sin una forma visible de detenerla.
- **Vídeo**: <https://egodivergente.com/apk-explorer/play/controles.mp4>

La misma respuesta en inglés:

> Controls, in the notification and in an optional floating button, for an inspection the user has started. While the session lasts, they let the user capture the current screen and stop the inspection without going back to APK Explorer. It starts when the user taps the button and ends with the session. No other service type describes these controls. *If deferred*, the user is already in the other app and has nothing to capture with. *If interrupted*, the session goes on with no visible way to stop it.

### `mediaProjection`: el vídeo que pide la persona

- **Caso de uso**: grabar un vídeo corto, sin sonido, de la app que la persona está inspeccionando.
- **Qué hace**: empieza al tocar tres veces el botón flotante, después de que Android pida permiso y la persona elija la app. Se ve «REC» con la duración. Termina con un toque, a los 3 minutos o al acabar la sesión. El tipo solo se usa mientras dura la grabación.
- **Si se aplaza**: se pierde lo que la persona quería grabar.
- **Si se interrumpe**: el vídeo se detiene y se guarda hasta ahí.

Falta grabar el vídeo de demostración que pide Play para este tipo.

## Publicar una versión

1. Subir `versionCode` y `versionName` en `app/build.gradle`, anotar el cambio en [`CHANGELOG.md`](../../CHANGELOG.md) y escribir `changelogs/<versionCode>.txt` en los dos idiomas (500 caracteres como máximo).
2. `./gradlew ciRelease` genera el AAB para Play y `./gradlew ciReleaseApk` el APK para GitHub. Los dos pasan antes las pruebas y lint.
3. Firmar con la clave de siempre y comprobar el certificado.
4. En Play Console: primero prueba interna; después, producción. Subir también `mapping.txt` para que los fallos lleguen legibles.

Las cuentas personales creadas después del 13 de noviembre de 2023 necesitan una prueba cerrada con 12 personas durante 14 días seguidos antes de pedir el acceso a producción.
