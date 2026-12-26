package com.egodivergente.apkexplorer;

import org.junit.Test;
import static org.junit.Assert.*;

/** Control labels typical of AI/media apps that must never be tapped automatically. */
public class PolicyRegressionTest {
    @Test public void controlsThatChangeStateOrLeaveTheAppAreBlocked() {
        String[] blocked = {
            "Hacer una foto", "Grabar audio o dictar", "Hablar en directo", "Parar respuesta", "Enviar mensaje",
            "Modo de razonamiento: Medio", "Quitar 292 de la biblioteca", "Quitar 1 de la biblioteca", "Marcar todo", "Desmarcar", "Seleccionar",
            "Borrar", "Adjuntar · 292", "Al Agente", "Usar en Lienzo", "Exportar 292 en ZIP", "Importar archivos", "Importar desde el dispositivo",
            "Cambiar el nombre", "Cambiar el nombre de la conversación", "Cambiar de proyecto", "Cerrar conversación de la lista; conservar historial",
            "Nueva conversación", "edit · image",
            "Aumentar Presets por modelo", "Reducir presets por modelo", "Restaurar Presets por modelo a sin límite", "Nueva con este contexto",
            "Ámbito Ámbito: Global", "Abrir Flow", "Conectar Google Drive",
            "Favorite", "Ver proyectos en lista", "Ver proyectos en cuadrícula", "Upscale local 2x", "Orden: Más recientes", "Cuadrícula: 5 columnas",
            "Papelera", "Capturar", "Capture", "Modo: Medio", "Calidad de exportación: Alta",
            "Activar tirador", "Desactivar", "Encender", "Turn on handle", "Turn off", "Enable backup", "Disable"
        };
        for (String l : blocked) assertFalse("must be blocked: " + l, ActionPolicy.allowed(l));
    }

    @Test public void navigationRemainsExplorable() {
        String[] allowed = {
            "Conversaciones", "Ver encargos", "Ajustes", "Mostrar pestañas", "Ver cerradas · 5", "Saldo y gasto", "Historial de trabajos",
            "Todos", "Imagen", "Vídeo", "Audio", "Recientes", "Todo", "Generado por la app", "Importado por ti", "Editado en la app",
            "Ver toda la biblioteca", "Volver a la Biblioteca", "Cerrar Muro de resultados", "Cerrar escenario", "Listo", "Cancelar", "Reproducir vídeo", "Bajar al final",
            "General 1 captura Actualizado: 1:26 p. m. Exportado: 1:14 p. m.", "General 1 capture Updated: 1:26 PM", "Informe Última modificación: ayer",
            "Activo App de plantas 3 capturas", "Active Plant app 3 captures", "Actividad"
        };
        for (String l : allowed) assertTrue("must stay allowed: " + l, ActionPolicy.allowed(l));
    }

    @Test public void countsAndDatesDoNotMakeAnotherControl() {
        assertEquals(ActionPolicy.stable("General 0 capturas Actualizado: 25 dic"), ActionPolicy.stable("General 1 captura Actualizado: 1:26 p. m."));
        assertEquals(ActionPolicy.stable("General 2 captures Updated: Dec 25"), ActionPolicy.stable("General 1 capture Updated: 1:26 PM"));
        assertEquals(ActionPolicy.stable("Recibidos (3)"), ActionPolicy.stable("Recibidos (12)"));
        assertNotEquals(ActionPolicy.stable("General 1 captura"), ActionPolicy.stable("Trabajo 1 captura"));
        assertEquals("", ActionPolicy.stable("12"));
    }
}
