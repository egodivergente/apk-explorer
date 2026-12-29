# APK Explorer para agentes de IA (MCP)

Claude Code, Codex, Cursor o cualquier cliente [MCP](https://modelcontextprotocol.io) pueden usar APK Explorer para recorrer tus apps en el móvil, mirar cada pantalla con sus botones, textos y medidas, y hacer una auditoría visual. [Read this in English](MCP.en.md).

El servidor corre **en el móvil, dentro de la app instalada**, con el mismo motor, las mismas reglas de seguridad y la misma pantalla virtual que la app. No abre puertos ni usa Internet: habla solo con el proceso que lo arranca, por su entrada y su salida.

## Qué necesitas

- **APK Explorer 1.1.0 o posterior** instalada, en Android 14 o posterior ([descargar](https://github.com/egodivergente/apk-explorer/releases/latest)).
- **Desde el ordenador:** ADB con la depuración USB o inalámbrica autorizada. Para el lanzador, Python 3.8 o posterior, sin más dependencias. No hace falta Shizuku.
- **Desde el propio móvil:** [Termux](https://termux.dev) y `rish` de [Shizuku](https://shizuku.rikka.app/), para agentes que corren en Termux.

## Instalarlo como plugin

El plugin trae el servidor y una guía de auditoría, para que baste con pedir «audita el diseño de mi app». Necesita Python 3.8 o posterior (en Termux, `pkg install python`).

**Claude Code** (2.1.275 o posterior):

```
/plugin install apk-explorer --marketplace egodivergente/apk-explorer
```

**Codex:**

```
codex plugin marketplace add egodivergente/apk-explorer
codex plugin add apk-explorer@egodivergente
```

**Antigravity CLI**, en el ordenador o en Termux:

```
agy plugin install https://github.com/egodivergente/apk-explorer/tree/main/plugins/apk-explorer
```

Abre una sesión nueva del agente y pídele la auditoría. El servidor arranca aunque no haya móvil: lo busca al usar la primera herramienta y, si falta algo, el agente te dice qué. En el ordenador usa ADB; en Termux, `rish` ([cómo prepararlo](#en-termux)).

### Permitir más apps o elegir el móvil

Sin tocar nada, el agente solo puede explorar apps depurables. Para añadir otras, crea `~/.config/apk-explorer/config.json`, que vale para todos los agentes de ese equipo:

```json
{ "allow": ["com.miempresa.app"], "serial": "SERIAL" }
```

Las dos opciones son opcionales; `serial` solo hace falta con varios móviles por ADB, y `ANDROID_SERIAL` o `--serial` ganan a lo que ponga aquí. También admite `allow_any`, `lang`, `adb` y `rish`. Se lee al conectar con el móvil: después de cambiarlo, abre una sesión nueva. En Claude Code puedes ponerlo en los ajustes del plugin, con `/plugin configure apk-explorer@egodivergente`.

## Configurar solo el servidor

Para otros clientes MCP, o si prefieres no usar el plugin. Descarga este repositorio y usa el lanzador `pc/apk_explorer_mcp.py`.

Comprueba la conexión antes de configurar el agente:

```
python pc/apk_explorer_mcp.py --check
```

Responde con el móvil, la versión, qué apps se pueden explorar y las 16 herramientas.

**Claude Code:**

```
claude mcp add apk-explorer -- python /ruta/apk-explorer/pc/apk_explorer_mcp.py
```

**Codex** (`~/.codex/config.toml`):

```toml
[mcp_servers.apk-explorer]
command = "python"
args = ["/ruta/apk-explorer/pc/apk_explorer_mcp.py"]
```

**Cursor, Claude Desktop y otros** (`mcpServers` en JSON):

```json
{
  "mcpServers": {
    "apk-explorer": {
      "command": "python",
      "args": ["/ruta/apk-explorer/pc/apk_explorer_mcp.py", "--allow", "com.miempresa.app"]
    }
  }
}
```

Con varios móviles conectados, añade `--serial SERIAL` (o define `ANDROID_SERIAL`). Respuestas en un idioma fijo: `--lang es` o `--lang en`.

**Sin Python**, el cliente puede arrancar el servidor con ADB directamente:

```json
"command": "adb",
"args": ["shell", "-T", "CLASSPATH=$(pm path com.egodivergente.apkexplorer | head -n1 | cut -d: -f2) app_process / com.egodivergente.apkexplorer.Mcp --allow com.miempresa.app"]
```

### En Termux

Sin ordenador, con `rish` de Shizuku. Para el plugin bastan los dos primeros pasos:

1. En Shizuku, en el apartado de apps de terminal, exporta `rish` y `rish_shizuku.dex`. Cópialos a `$PREFIX/bin`, cambia `PKG` por `com.termux` dentro de `rish` y deja el dex de solo lectura: `chmod 400 $PREFIX/bin/rish_shizuku.dex`.
2. La primera vez que uses `rish`, Shizuku pregunta en pantalla si deja entrar a Termux.
3. Comprueba la conexión y configura el agente con el lanzador:

```
python apk_explorer_mcp.py --check
```

```json
"command": "python",
"args": ["/ruta/a/apk_explorer_mcp.py", "--allow", "com.miempresa.app"]
```

En Termux, el lanzador usa `rish` sin que se lo pidas si lo encuentra y no has elegido un móvil por ADB; `--rish` lo fuerza.

Arranca el servidor siempre con el lanzador, no con `rish -c` a secas. Sin terminal, `rish` (visto con Shizuku 13.6 en Android 17) saca parte de las respuestas por su salida de errores y desordena las largas, y si se cierra de golpe deja el servidor encendido en el móvil. El lanzador abre `rish` en un terminal, donde todo llega en orden, y para el servidor si el lanzador desaparece.

## Qué apps puede explorar

Por defecto, **solo las apps depurables**: las que estás desarrollando. Cualquier otra la tienes que nombrar tú, en la configuración o al arrancar el servidor con `--allow com.paquete.app` (se repite o se separa con comas); `--allow-any` abre todas. Ninguna herramienta del servidor lo cambia: si pide una app no permitida, recibe una negativa que le dice que te lo pida.

La misma regla vale para leer: las capturas de una sesión solo llegan al agente si su app está permitida en ese momento.

Esto frena un error del agente o una instrucción inyectada en lo que lee. No protege de alguien que ya tenga una shell en tu móvil, ni de un agente al que dejes editar tus archivos de configuración sin preguntar.

## Herramientas

| Herramienta | Para qué |
|---|---|
| `list_apps` | Apps que se pueden explorar (`all=true`: todas, con su permiso). |
| `explore` | Recorrido automático en una pantalla virtual mientras sigues usando el móvil. Devuelve un `session_id` al momento. |
| `status` | Estado de la sesión; con `wait_seconds` (hasta 55) espera a que termine. |
| `stop` | Para la sesión y conserva lo capturado. |
| `observe` + `capture` | Sesión manual: tú navegas en la pantalla principal y el agente captura cuando se lo pides. |
| `list_screens` | Capturas en orden: número, título, sección y camino que llevó a cada una. |
| `get_screen` | Una captura como imagen (JPEG o PNG, tamaño máximo opcional) y sus controles y textos con límites en px y tamaño en dp. |
| `get_overview` | Hasta 9 capturas numeradas en una sola imagen. |
| `replay` | Repite un recorrido terminado sobre la versión instalada ahora, para comparar antes y después: con el `session_id` de referencia o con el `agent.json` de un ZIP exportado. |
| `start_audit`, `get_audit`, `compare_audits` | [Auditoría completa](#auditoría-completa): incidencias, medidas y comparación. |
| `export` | ZIP de la sesión en el móvil, con el mismo formato que la app, listo para `adb pull`. |
| `list_sessions`, `delete_session` | Sesiones guardadas y borrado. |

Flujo típico: `list_apps`, `explore`, `status` con `wait_seconds=50` hasta que termine, `get_overview` y `get_screen` en las que interesen. Para comparar tras un cambio: instala la nueva versión, `replay` con el `session_id` de referencia, exporta las dos sesiones y compáralas con [`pc/visual_audit.py`](pc/AGENT_USAGE.md).

## Auditoría completa

Un recorrido que además mide y analiza. Qué mide y sus límites, en [AUDITS.md](AUDITS.md).

- **`start_audit`**: `mode` `explore` pulsa solo, con las mismas reglas que `explore`, y admite `max_captures`; `observe` es para que navegues tú, sin máximo; `replay` repite una sesión o el `agent.json` de un ZIP, y con `rounds` la repite varias veces para ver si la memoria crece. Se sigue con `status`.
- **`get_audit`**: el resumen (`summary`), las incidencias (`issues`, con filtro por severidad, área o identificador) o cada archivo técnico.
- **`compare_audits`**: qué es nuevo, qué sigue y qué se resolvió. Con `issue_id` responde solo por una. `sin_comprobar` significa que no se volvió a pasar por ese sitio, no que esté arreglado.

El ciclo de un arreglo, si el agente tiene el código y tu permiso para cambiarlo: `start_audit`; `get_audit` de la incidencia, con sus pasos y pruebas; buscar el sitio en el código; arreglarlo en una rama aparte; instalar la nueva compilación; `start_audit` con `replay` sobre la primera sesión, y `compare_audits` con su `issue_id`. Este servidor no toca código, no instala y no publica. `pc/audit.py locate` y `prepare` ayudan con la búsqueda y la rama.

## Privacidad y límites

- El recorrido usa la app instalada **con tus datos y tu sesión**. Evita comprar, enviar, borrar, interruptores y campos de texto, pero ninguna regla es perfecta: usa una cuenta de prueba si dentro hay algo importante.
- Los campos de texto y las contraseñas se tapan de negro antes de guardar. **El resto de lo visible no se oculta, y cada imagen que pide el agente llega a su proveedor de IA.**
- Una sesión cada vez por móvil, también frente a la app: la segunda recibe un aviso y no toca nada.
- `explore` y `replay` funcionan con la pantalla del móvil apagada, porque el recorrido va en una pantalla virtual. Si la app que se audita está abierta en la pantalla principal, no empiezan. `observe` necesita la pantalla encendida y a la persona delante.
- Las sesiones de los agentes van en `/data/local/tmp/apk-explorer-agent/`, aparte de las de la app y de las de `explorer.py`. Se guardan las 10 últimas; `delete_session` borra una.
- Arranca el servidor siempre de la misma forma (ADB, o `rish` sin root): con root, sus carpetas pueden quedar fuera del alcance de ADB.
- `max_screens` admite cualquier número entero desde 1: el recorrido se para justo ahí, cuando no queda nada que explorar o tras 8 minutos o 160 acciones seguidas sin una pantalla nueva. La sesión manual (`observe`) no tiene máximo. La cobertura siempre es parcial.

## Sin MCP

El mismo motor, de una vez y en JSON, para scripts o agentes sin MCP:

```
python pc/explorer.py --inspect com.miempresa.app --json
```

Detalles y repetición de recorridos en [pc/AGENT_USAGE.md](pc/AGENT_USAGE.md).
