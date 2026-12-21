# APK Explorer para Android

Parte Android de [APK Explorer](../README.md): inspecciona tus apps desde el propio móvil
con [Shizuku](https://shizuku.rikka.app/) y exporta las capturas en un ZIP para revisarlas,
compartirlas o anotarlas con [NoteShot](https://github.com/egodivergente/noteshot-app).
Todo es local: sin cuenta y sin servidores.

**Requisitos:** Android 14 o superior (minSdk 34) y Shizuku en marcha.

## Funciones (0.5.1-preview)

Resumen del código fuente actual (versionName `0.5.1-preview`, versionCode 7).
Esta sección describe las funciones y sus límites. La verificación de cada compilación
se documenta por separado.

- **Solo observar** (acción principal de Explorar): tú navegas por la app en la
  pantalla principal y Explorer no abre, reinicia ni pulsa nada. Requiere Shizuku.
- **Capturas por notificación**: durante la observación, la notificación ofrece
  **Capturar** y **Terminar**. Se rechaza la captura si la app no está en pantalla,
  no está activa, otra app está delante o la tapa; el informe cuenta las capturas
  pedidas y rechazadas. Una observación manual no tiene recorrido que repetir.
- **Recorrido automático de pruebas**: sigue disponible como opción secundaria,
  en pantalla virtual.
- **Sesiones validadas**: cada ZIP guardado o importado pasa por un validador
  (rutas, tamaños, paquete, estado y ruta repetible) antes de usarse.
- **Historial**: **Sesiones guardadas** en Resultados y Comparar, para elegir la
  sesión del después o una referencia.
- **Revisión antes de exportar**: **Revisar y exportar** permite ver las capturas,
  quitar las marcadas con posibles datos personales e incluir o no árboles y
  recorrido (desactivable; pueden contener texto privado).
- **Comparación**: **Ver antes y después** entre la referencia y otra sesión guardada.
  Con capturas manuales no hay recorrido con el que alinear pantallas.

### Advertencias

- Las pruebas automáticas actúan sobre la app instalada y **comparten su sesión y
  sus datos** (cuenta iniciada, ajustes, contenido). No se restauran datos ni
  contenido remoto. La cobertura es parcial.
- **Privacidad**: antes de guardar se pintan de negro los campos de texto, las
  contraseñas y las ventanas ajenas que cubren la app. **El resto del contenido
  visible y no editable no se enmascara**: imágenes y XML pueden contener nombres,
  mensajes u otros datos tuyos o de terceros. La exportación no oculta ni difumina:
  revisa siempre imágenes y XML antes de compartir.
- **Temporales del motor**: el motor (shell vía Shizuku) escribe en
  `/data/local/tmp/apk-explorer/` y los conserva para poder recuperar la última
  sesión. Esa ruta es accesible por ADB y Shizuku. Esta documentación no afirma que
  se borren.
- **Sesiones anteriores**: se intenta importar `inspection.zip` y `baseline.zip`
  sin borrar los originales. Si una sesión antigua no cumple los límites del nuevo
  validador (por ejemplo, un `agent.json` de más de 1 MB), puede no aparecer en el
  historial; el archivo original se conserva. Revisa el resultado antes de borrar nada.
- Los resultados se guardan en el dispositivo. La app declara `allowBackup=false`,
  pero algunos fabricantes pueden permitir la transferencia directa de datos entre
  dispositivos. No se ha configurado una exclusión explícita de esa transferencia.
- Las medidas anteriores reducen riesgos, pero **no garantizan seguridad ni
  privacidad totales**.

## Compilar

```
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

JDK 17 y Android SDK 35. La APK de la última [release](https://github.com/egodivergente/apk-explorer/releases) se firma con la clave de egodivergente.
