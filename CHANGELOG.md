# Cambios

Versiones de la app Android. La herramienta de PC y el plugin para agentes se publican con el código.

## 1.2.0 (2026-12-30)

- **Auditoría completa**, un botón nuevo en Explorar. Recorre la app sola, contigo al mando o repitiendo una ruta, y saca una lista de incidencias por severidad y pantalla. Qué mide y qué no, en [AUDITS.md](AUDITS.md).
  - Cada incidencia trae sus pasos, la captura, lo que se esperaba, lo que se vio y cuánta seguridad hay. Se puede repetir, comparar con otra auditoría y exportar.
  - Encima de la captura se ven los límites de los controles y las incidencias, y se simulan tres tipos de daltonismo y la visión en gris, sin tocar la imagen original. Los vídeos se ven a cámara lenta.
  - Mapa de pantallas, zonas pulsadas y cronología. Un punto exacto solo se enseña cuando se conoce; si no, se marca el centro del control.
  - Respuesta de cada acción, arranque, CPU, memoria, fotogramas, cierres, bloqueos y errores de la app. Solo mide mientras dura y no cambia ajustes del móvil.
  - Si la detienes, se guarda y se analiza lo que haya.
- Los agentes también auditan: `start_audit`, `get_audit` y `compare_audits` en el [servidor MCP](MCP.md#auditoría-completa).
- `pc/audit.py`, para el ordenador: repite una auditoría, dice si una incidencia está arreglada, busca su sitio en el código, prueba la app con otra letra, tema, red o idioma en un emulador o móvil de pruebas, y prepara la misma auditoría en móviles de AWS Device Farm. No envía nada a AWS sin confirmarlo.
- El ZIP con datos técnicos trae `issues.json`, `performance.json`, `navigation.json`, `errors.json`, `accessibility.json` y `environment.json`. Los ZIP anteriores se siguen leyendo.
- **Capturar mientras navego** tiene un botón flotante. Arrástralo si estorba; lleva la cuenta de capturas, no sale en las imágenes y desaparece al acabar la sesión.
  - **Un toque** guarda la pantalla, siempre, aunque sea igual que la anterior. Antes una pantalla repetida se descartaba.
  - **Dos toques** hacen una captura larga: APK Explorer desplaza el contenido hacia abajo desde donde estás y lo une en una sola imagen. Se para al final, cuando no puede unir un tramo con seguridad o cuando vuelves a tocar, y guarda hasta donde llegó.
  - **Tres toques** graban un vídeo MP4 sin sonido de la app. Android te pide elegirla cada vez. Un toque lo detiene y lo guarda; la sesión sigue.
  - **Mantenerlo pulsado** abre el menú: «Finalizar y guardar» u «Ocultar botón», que lo quita sin cerrar la sesión. Para recuperarlo, usa la notificación.
- Las capturas largas y los vídeos salen en la galería y en la exportación. Los vídeos vienen sin marcar: míralos antes de incluirlos.
- El ZIP con datos técnicos trae un registro de lo que se pulsó y qué pasó después, en `interactions.json` y resumido en `REPORT.md`. Lo llevan el recorrido automático y las sesiones manuales, sin tener que capturar antes y después.
  - Distingue si cambia de pantalla, se abre un panel, cambia la selección o el contenido, se desplaza, sale un error o no se ve ningún cambio. Cuando no se puede saber, lo dice y da el motivo.
  - En una sesión manual solo constan los toques que la app comunica a Android; hay apps que no comunican ninguno. No hace falta activar nada en Accesibilidad.
  - No guarda lo que escribes ni sale en la exportación sin datos técnicos. De las pantallas que dejas fuera no se dice nada.
- El botón necesita el permiso «Mostrar sobre otras aplicaciones»; sin él, la notificación sirve para capturar y terminar, como antes, pero no hay captura larga ni vídeo.
- **Límites según el modo.** Al capturar tú, con el botón o la notificación, no hay máximo: imágenes, capturas largas y vídeos se suman hasta que pulsas «Finalizar y guardar». En el recorrido automático escribes el máximo que quieras (8, 15, 125…) en lugar de elegir entre 6, 12 y 20, y se respeta también al reanudar y desde MCP. Si falta espacio en el móvil, se avisa y se conserva lo guardado.
- **Recuperar y guardar.** Si una sesión de **Capturar mientras navego** se corta antes de guardarse, por ejemplo porque Android cierra Shizuku, Explorar te ofrece recuperarla al volver a conectar: capturas, capturas largas, vídeos y el registro de lo pulsado hasta la última. Cada captura queda a salvo en cuanto se confirma. No sirve para sesiones que se cortaron con una versión anterior, y de una auditoría cortada se recuperan las capturas, no el análisis.
- Con el botón flotante, la app elegida se abre sola al empezar.
- Al terminar una captura manual ya no queda la notificación, y cerrar APK Explorer desde recientes también la termina y guarda.
- El recorrido automático ya no corta las letras de las apps hechas con React Native: la pantalla virtual usa la densidad del móvil. Las capturas siguen midiendo 720×1600.
- El recorrido automático se atasca menos: abandona una ruta de «Atrás» que deja de funcionar, prueba antes los controles que aún no ha pulsado y anota como bucle los intentos repetidos que no llevan a ningún sitio.
- `explorer.py --virtual` usa también la densidad del móvil si no indicas `--virtual-size`; ahí las capturas salen al tamaño real de esa pantalla, por ejemplo 1264×2800 a 560 ppp.

## Plugin para agentes 1.0.0

- Un plugin para Claude Code, Codex y Antigravity CLI con el servidor y una guía de auditoría visual. Funciona con APK Explorer 1.1.0, desde el ordenador o desde Termux. Cómo instalarlo, en [MCP.md](MCP.md#instalarlo-como-plugin).
- El servidor del plugin arranca aunque no haya móvil conectado y lo busca al usar la primera herramienta.
- El lanzador usa `rish` solo en Termux y admite un archivo de configuración con las apps permitidas.

## 1.1.0 (2026-12-27)

- APK Explorer se puede usar desde agentes de IA (Claude Code, Codex, Cursor u otro cliente MCP): listan tus apps, lanzan un recorrido o una observación, ven cada captura con sus botones, textos y medidas, y exportan el ZIP. Se arranca con `adb` desde el ordenador o con Termux y `rish` en el propio móvil. Cómo configurarlo, en [MCP.md](MCP.md).
- Por defecto un agente solo puede explorar apps depurables, las que estás desarrollando. Cualquier otra la tienes que nombrar tú al arrancarlo, con `--allow`.
- Las sesiones de los agentes van en su propia carpeta, sin mezclarse con las de la app; el móvil guarda las 10 últimas.
- La app y un agente ya no pueden lanzar un recorrido a la vez: el segundo recibe un aviso y no toca nada.
- `explorer.py --inspect` y `replay_capture.py` usan la app instalada en el móvil, sin compilar nada en el ordenador.
- El recorrido automático sigue aunque bloquees el móvil o se apague la pantalla: antes se cortaba a las pocas capturas.

## 1.0.1 (2026-12-26)

- Girar el móvil ya no cierra la galería, la comparación ni la revisión antes de exportar: conservas el sitio y lo que habías elegido.
- La galería aprovecha el ancho en horizontal, y la revisión deja sitio a las capturas.
- El aviso «Todo listo» se cierra si terminas la captura sin haber abierto la app.

## 1.0.0 (2026-12-26)

Primera versión estable.

- En español e inglés, según el idioma del móvil.
- La app te guía para instalar, iniciar y permitir Shizuku.
- El recorrido automático llega más lejos: entra en los menús pequeños, no se corta si la app abre otra y retoma el camino cuando un botón tarda en aparecer.
- El recorrido evita también activar, desactivar y encender cosas, y reconoce muchas más formas de comprar, enviar, borrar o aceptar («Compra ahora», «Suscríbete», «Tramitar pedido», «Continuar»).
- El recorrido automático pide permiso para enseñar su notificación, con el botón para detenerlo.
- Las capturas sin título toman el nombre del botón que las abrió.
- Repetir un recorrido guarda las mismas pantallas que la referencia y te lleva a Comparar.
- La galería enseña las pantallas en cuadrícula, a buen tamaño, y la comparación indica qué lado es el antes y cuál el después.
- Puedes borrar una sesión suelta o todo de una vez; se borra también la copia de trabajo que queda fuera de la app.
- Enlace a la política de privacidad y exclusión de las copias de seguridad y de la transferencia entre móviles.
- Icono redibujado, nítido a cualquier tamaño.
- Preparada para Android 16.

## 0.5.2-preview (2026-12-22)

- Icono más grande.
- Enlace a NoteShot en «Acerca de».

## 0.5.1-preview (2026-12-21)

- Nuevo icono y nueva paleta.

## 0.5.0-preview (2026-12-21)

- Primera versión pública: captura manual desde la notificación, recorrido automático, comparación y exportación en ZIP.
