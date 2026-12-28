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

    @Test public void commitmentsAreBlockedHoweverTheyAreWorded() {
        String[] blocked = {
            "Realizar pedido", "Tramitar pedido", "Hacer pedido", "Finalizar compra", "Compra ahora", "Paga ahora", "Pague ahora", "Suscríbete", "Hazte Premium",
            "Envía", "Reenviar", "Elimina", "Borra todo", "Vaciar carrito", "Guárdalo", "Únete", "Regístrate", "Deshacer", "Dejar de seguir",
            "Cancelar pedido", "Cancelar reserva", "Cancelar la cita", "Darse de baja", "Cerrar mi cuenta", "Donar", "Reservar", "Videollamada", "Bizum",
            "Probar gratis", "Prueba 7 días gratis", "Pasar a Pro", "Confirma tu cita",
            "Unsubscribe", "Donate", "Book now", "Book", "Upgrade", "Get Premium", "Try free", "Try it free", "Start free trial", "Place order", "Cancel booking",
            "Forward", "Repost", "Unfollow", "Withdraw", "Undo", "Sync now", "Rate us",
            "Sí", "Yes", "OK", "OK OK", "Sí, borrar", "Continuar", "Continuar con Google", "Continue", "Continue as Ana",
            "Supprimer", "Löschen", "Jetzt kaufen", "Acquista ora", "Excluir"
        };
        for (String l : blocked) assertFalse("must be blocked: " + l, ActionPolicy.allowed(l));
    }

    @Test public void placesNamedAfterAnActionRemainExplorable() {
        String[] allowed = {
            "Compras", "Mis compras", "Mis pedidos", "Reservas", "Descargas", "Llamadas", "Suscripciones", "Guardados", "Archivados", "Ajustes generales", "Iniciales", "Facturación",
            "Página 2", "Siguiente", "Entendido", "Más acciones", "Cómo usar ?", "Captura rápida y gestos", "Texto", "Número", "Selección", "Captura 1 Retocar la lista de hoy 1",
            "Orders", "Subscriptions", "Shared with me", "Heart rate", "Places", "Done", "Next", "Skip", "Cancel"
        };
        for (String l : allowed) assertTrue("must stay allowed: " + l, ActionPolicy.allowed(l));
    }

    @Test public void jsonFilesNeverMakeTheArchiveInvalid() throws Exception {
        org.json.JSONObject small = new org.json.JSONObject().put("a", 1).put("events", new org.json.JSONArray().put("x"));
        assertEquals(small.toString(2), new String(ActionPolicy.fitting(small, "events"), java.nio.charset.StandardCharsets.UTF_8));

        org.json.JSONArray many = new org.json.JSONArray();
        for (int i = 0; i < 220000; i++) many.put(new org.json.JSONObject().put("message", "Pantalla visitada número " + i));
        org.json.JSONObject large = new org.json.JSONObject().put("screens", new org.json.JSONArray().put("s1")).put("events", many).put("edges", new org.json.JSONArray().put("e1"));
        byte[] fit = ActionPolicy.fitting(large, "events", "edges");
        assertTrue(fit.length <= ActionPolicy.MAX_JSON_BYTES);
        org.json.JSONObject read = new org.json.JSONObject(new String(fit, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(1, read.getJSONArray("screens").length());
        assertEquals(1, read.getJSONArray("edges").length());
        assertEquals(0, read.getJSONArray("events").length());
        assertTrue(read.getString("truncated").startsWith("events"));

        assertNull(ActionPolicy.fitting(new org.json.JSONObject().put("screens", many), "events"));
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
