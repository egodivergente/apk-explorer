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
            "Papelera"
        };
        for (String l : blocked) assertFalse("must be blocked: " + l, ActionPolicy.allowed(l));
    }

    @Test public void navigationRemainsExplorable() {
        String[] allowed = {
            "Conversaciones", "Ver encargos", "Ajustes", "Mostrar pestañas", "Ver cerradas · 5", "Saldo y gasto", "Historial de trabajos",
            "Todos", "Imagen", "Vídeo", "Audio", "Recientes", "Todo", "Generado por la app", "Importado por ti", "Editado en la app",
            "Ver toda la biblioteca", "Volver a la Biblioteca", "Cerrar Muro de resultados", "Cerrar escenario", "Listo", "Cancelar", "Reproducir vídeo", "Bajar al final"
        };
        for (String l : allowed) assertTrue("must stay allowed: " + l, ActionPolicy.allowed(l));
    }
}
