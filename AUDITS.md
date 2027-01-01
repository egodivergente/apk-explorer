# Auditoría completa

Reproduce un problema de una app, enseña dónde está y comprueba si el arreglo funcionó. Se puede lanzar desde la app, desde un agente de IA o desde el ordenador; el resultado es el mismo. [Read this in English](AUDITS.en.md).

> Necesita la compilación 12 o posterior. La 1.1.0 que se descarga todavía no la incluye; llegará con la próxima versión.

| Desde | Cómo | Qué añade |
|---|---|---|
| La app | Explorar, **Auditoría completa** | Visor con capas, mapa, cronología y comparación. |
| Un agente (MCP) | `start_audit`, `get_audit`, `compare_audits` | [Herramientas](MCP.md#auditoría-completa). |
| El ordenador | `python pc/audit.py` | Código fuente, escenarios y AWS Device Farm. |

## Qué mide y qué no

Solo mide mientras dura la auditoría y no cambia ningún ajuste del móvil ni pide un servicio de Accesibilidad. Antes de empezar dice qué se puede medir en ese móvil; lo que falta consta en el resultado con su motivo.

| Medida | Fuente | Límite |
|---|---|---|
| Recortes, solapes, desbordes, alineación, márgenes, tamaño táctil, nombres, contraste, dependencia del color | Imagen y árbol de cada captura | Son candidatos con su confianza. Si faltan datos, no se señala nada. |
| Respuesta de cada acción | Tiempo entre miradas al árbol | No es el reloj de la app. |
| Arranque | Android, al abrirla en frío | Uno por auditoría o ronda. |
| CPU y memoria (PSS) de la app | `/proc` y `dumpsys meminfo` | Solo los procesos de la app. |
| Fotogramas | `dumpsys gfxinfo` | Solo lo que dibuja Android; en la pantalla virtual el ritmo puede variar. |
| Memoria que crece | Repetir el recorrido varias rondas | Es un indicio de fuga, no una prueba. |
| Cierres, bloqueos y excepciones | Registro de la app y motivos de cierre de Android | El mensaje se guarda reducido: sin textos entre comillas, números, direcciones, rutas ni claves. Van unidos a la última acción por tiempo: no prueba que la causara. |
| Batería y segundo plano | `dumpsys battery` y `activity` | La batería es de todo el móvil. La energía de la app solo se ve desenchufado. |
| Contenido web | Versión del WebView y su registro | Sin inspeccionar por dentro: eso depende de que la app lo permita. |
| Sobredibujado | `audit.py overdraw` | Exige un ajuste global: solo en un emulador o móvil de pruebas. |

En automático escribes cuántas capturas guardar como máximo; si capturas tú, no hay máximo. La cobertura siempre es parcial: «sin comprobar» no es «arreglado».

## El ciclo desde el ordenador

Hace falta Python 3.10, ADB y, en el móvil, una APK Explorer que ya tenga Auditoría completa (compilación 12 o posterior). Solo se auditan apps depurables, salvo que añadas `--allow PAQUETE`.

```
python pc/audit.py run com.miempresa.app --serial SERIE --max 40 --out antes
python pc/audit.py show antes
python pc/audit.py show antes --issue I-1a2b3c4d
python pc/audit.py locate antes I-1a2b3c4d --project ~/miapp
python pc/audit.py prepare antes I-1a2b3c4d --project ~/miapp --allow-changes
```

`locate` solo lee: busca las líneas de la traza, los identificadores y los textos del control. `prepare` crea una rama `arreglo/…` en una copia de trabajo aparte, y solo con `--allow-changes`; no toca lo que tengas a medias, ni confirma, ni sube, ni publica nada.

Con el arreglo hecho y la nueva compilación instalada:

```
python pc/audit.py run --repeat antes --serial SERIE --out despues
python pc/audit.py verify antes despues I-1a2b3c4d
python pc/audit.py compare antes despues
```

- `verify` dice si la incidencia sigue, ya no aparece o no se pudo comprobar porque no se volvió a pasar por ese sitio.
- `compare` separa lo nuevo, lo que sigue y lo resuelto, las cifras que cambian más que el ruido y las diferencias de entorno. Si el móvil o las condiciones no son las mismas, lo avisa.
- `--rounds 5` con `--repeat` repite la ruta cinco veces para ver si la memoria crece.
- `antes` y `despues` pueden ser carpetas o ZIP exportados desde la app con datos técnicos.
- Todas las órdenes admiten `--json`. Terminan en 0 si va bien, 1 si algo falló y 2 si hay regresiones o la incidencia sigue.

## Escenarios

Cambian ajustes del dispositivo, así que **solo funcionan en un emulador, en la granja o en un móvil de pruebas** que nombres con `--test-device SERIE`. Un móvil con cuentas se rechaza siempre: parece personal. Lo que se cambia se anota antes y se devuelve al terminar, también si algo falla; si se corta el cable, `audit.py restore --serial SERIE` lo devuelve después.

```
python pc/audit.py scenarios com.miempresa.app --serial emulator-5554
python pc/audit.py run --repeat antes --serial emulator-5554 --scenario letra_maxima --out letra
python pc/audit.py events com.miempresa.app --serial emulator-5554 --here
python pc/audit.py overdraw com.miempresa.app --serial emulator-5554 --here
```

- **Condiciones** (`--scenario`), puestas durante toda la auditoría: `letra_grande`, `letra_maxima`, `densidad_alta`, `densidad_baja`, `derecha_a_izquierda`, `animaciones_lentas`, `tema_oscuro`, `tema_claro`, `red_lenta` (solo emulador) y `sin_red`.
- **Eventos** (`events`), en la pantalla principal: `pausa`, `recreacion`, `muerte_del_proceso`, `rotacion`, `tamano_pantalla`, `cambio_de_tema`, `cambio_de_letra` y `sin_red_y_vuelta`. Para cada uno dice si la app conserva la pantalla, lo escrito y lo marcado. Con `--here` parte de donde está la app: llévala antes a un formulario a medias. «pierde» es un indicio, porque algunas apps lo hacen a propósito.
- **Sobredibujado** (`overdraw`): cuántas veces se pinta cada punto de la pantalla que se ve.

El árabe de `derecha_a_izquierda` se aplica solo a tu app y hace falta Android 13. Si la app no está traducida, se ve en su idioma, pero con el diseño invertido si lo admite.

## Móviles físicos en AWS Device Farm

La misma auditoría en móviles que no tienes. Usa las credenciales de AWS de tu ordenador y `boto3`; la app Android no lleva ninguna ni tiene permiso de Internet. **`plan` no envía nada y `submit` no arranca sin el código que da `plan`.**

```
export APK_EXPLORER_FARM_PROFILE=mi-perfil APK_EXPLORER_FARM_PROJECT=mi-proyecto
python pc/audit.py farm devices
python pc/audit.py farm plan com.miempresa.app --app app-debug.apk --engine apk-explorer.apk --device "Google Pixel 9 Pro XL" --minutes 20 --max 15
python pc/audit.py farm submit (lo mismo) --record envio.json --confirm CODIGO --no-private-data
python pc/audit.py farm status envio.json
python pc/audit.py farm fetch envio.json --out granja --against antes
python pc/audit.py farm clean envio.json
```

- Se envían tu APK, la de APK Explorer, estos scripts y el recorrido. Al repetir una ruta viajan los nombres de sus controles; no viajan capturas ni registros. `--no-private-data` es tu declaración de que la app no lleva cuentas, claves ni datos de nadie.
- `plan` da el máximo de minutos y de dinero. Primero se gasta la prueba gratuita; si no llega, `submit` pide además `--accept-cost`. El precio por minuto es orientativo (0,17 $): compruébalo en la [página de precios de AWS](https://aws.amazon.com/device-farm/pricing/) y cámbialo con `--price`.
- La red lenta se elige con `--network` y es de la granja: no toca el móvil. `--event` añade eventos y `--scenario`, una condición.
- `fetch` deja una carpeta por móvil, con el mismo formato que una auditoría local, y la compara. `clean` borra de AWS los archivos enviados; los resultados del envío siguen en Device Farm hasta que los borres allí.
- AWS vuelve a firmar las APK: lo que dependa de tu firma (inicio de sesión con Google, por ejemplo) puede fallar allí y no en tu móvil.

**Sin probar en vivo todavía:** ningún envío real se ha hecho con esta herramienta. Están comprobados contra AWS la lista de móviles, el plan, la lectura de un envío anterior y el formato de las peticiones; falta ver una auditoría completa en un móvil de la granja.

## El ZIP para agentes

Al exportar con datos técnicos, además de las imágenes que elijas:

| Archivo | Qué lleva |
|---|---|
| `REPORT.md` | El resumen para leer. |
| `issues.json` | Incidencias con identificador estable, severidad, confianza, pasos, lo esperado (si hay una regla), lo observado, pruebas y límites. |
| `interactions.json`, `navigation.json` | Qué se pulsó, qué pasó y el mapa entre pantallas. |
| `performance.json`, `errors.json`, `accessibility.json` | Las medidas, los errores de la app y los avisos de cada captura. |
| `environment.json` | App, móvil, pantalla, idioma, letra, tema y condiciones. |
| `agent.json`, `route.json` | El índice y el recorrido para repetirlo. |

Cada archivo lleva su versión (`schema`) y los tiempos van desde el inicio de la sesión. No incluye lo que escribes, el registro en bruto, datos de otras apps ni nada de las pantallas que dejas fuera. Los ZIP anteriores se siguen leyendo.
