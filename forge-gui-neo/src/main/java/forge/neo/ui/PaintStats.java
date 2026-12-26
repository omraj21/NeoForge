package forge.neo.ui;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;

/**
 * <b>Lo que cuesta repintar la mesa</b>, medido: con {@code -Dneo.paintStats=true}
 * escribe al cerrarse una linea
 * {@code [paintStats] applies=N repaint=N/M ms refresh=N/M ms worst=M ms cpu=M ms}:
 * <ul>
 *   <li><b>applies</b>: cambios de la partida volcados en la mesa
 *       ({@code TableBinder.apply}).</li>
 *   <li><b>repaint</b>: veces que se han repintado todos los campos
 *       ({@code TableScreen.repaintFields}) y su tiempo.</li>
 *   <li><b>refresh</b>: cartas refrescadas FUERA de esos repintados (la mano, la
 *       zona de mando, una imagen que llega) y su tiempo. Las de dentro ya
 *       estan en {@code repaint}.</li>
 *   <li><b>worst</b>: lo mas que han sumado los dos en un solo apply.</li>
 *   <li><b>cpu</b>: lo que ha trabajado el hilo de JavaFX, en todo, del primer
 *       apply al ultimo.</li>
 * </ul>
 *
 * <p>Todos los tiempos son de CPU de ese hilo y no de reloj: el reloj cuenta
 * tambien lo que el hilo espera a otros programas, y dos medidas de lo mismo no
 * se parecerian. Y como solo pinta el, los contadores van sin sincronizar.
 *
 * <p>Salio (26-12-2026) de ver que cada cambio repinta todos los campos una vez
 * por jugador, sin que nadie supiera lo que cuesta. Sin la bandera no hace nada.
 */
public final class PaintStats {

    /** Quien llama lo mira antes: apagado, medir es comprobar esto y nada mas. */
    public static final boolean ON = Boolean.getBoolean("neo.paintStats");

    private static final ThreadMXBean THREADS = ON ? ManagementFactory.getThreadMXBean() : null;

    private static int applies;
    private static int repaints;
    private static int refreshes;
    private static long repaintTime;
    private static long refreshTime;
    private static long worst;
    private static long firstApply;
    private static long lastApply;

    private static boolean applying;
    private static long inThisApply;
    private static boolean repainting;

    static {
        if (ON) {
            Runtime.getRuntime().addShutdownHook(new Thread(PaintStats::print, "paint-stats"));
        }
    }

    private PaintStats() {
    }

    public static void applyStarts() {
        if (applies++ == 0) {
            firstApply = now();
        }
        applying = true;
        inThisApply = 0;
    }

    public static void applyEnds() {
        applying = false;
        worst = Math.max(worst, inThisApply);
        lastApply = now();
    }

    /** @return desde cuando, para {@link #repaintEnds} */
    public static long repaintStarts() {
        repainting = true;
        return now();
    }

    public static void repaintEnds(final long since) {
        repainting = false;
        repaints++;
        repaintTime += spent(since);
    }

    /**
     * @return desde cuando, para {@link #refreshEnds}; -1 si no se cuenta: dentro
     *         de un repintado, que ya la cuenta, o antes de haber mesa (los menus)
     */
    public static long refreshStarts() {
        return repainting || applies == 0 ? -1 : now();
    }

    public static void refreshEnds(final long since) {
        if (since >= 0) {
            refreshes++;
            refreshTime += spent(since);
        }
    }

    private static long now() {
        return THREADS.getCurrentThreadCpuTime();
    }

    private static long spent(final long since) {
        final long time = now() - since;
        if (applying) {
            inThisApply += time;
        }
        return time;
    }

    private static void print() {
        System.out.printf(java.util.Locale.ROOT,
                "[paintStats] applies=%d repaint=%d/%.0f ms refresh=%d/%.0f ms worst=%.1f ms cpu=%.0f ms%n",
                applies, repaints, repaintTime / 1e6, refreshes, refreshTime / 1e6, worst / 1e6,
                (lastApply - firstApply) / 1e6);
    }
}
