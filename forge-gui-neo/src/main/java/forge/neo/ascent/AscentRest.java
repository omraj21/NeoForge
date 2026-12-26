package forge.neo.ascent;

/**
 * La regla del descanso, sin pantalla para poder comprobarla: <b>se usa una sola
 * vez</b>.
 *
 * <p>Hasta el 26-12-2026 el nodo se daba por resuelto al SALIR de la pantalla.
 * En Commander, que quita dos cartas, quitabas la primera, le dabas a Volver y
 * te curabas tambien; o cerrabas el juego y volvias a empezar. Ahora se gasta
 * justo antes de quitar la primera.
 */
public final class AscentRest {

    private final Runnable onFirstUse;
    private boolean used;

    /** @param onFirstUse lo que da el nodo por resuelto; se llama una sola vez */
    public AscentRest(final Runnable onFirstUse) {
        this.onFirstUse = onFirstUse;
    }

    /** Se gasta el descanso. Desde la segunda vez no hace nada. */
    public void use() {
        if (used) {
            return;
        }
        used = true;
        onFirstUse.run();
    }

    /** Si todavia se puede volver a elegir entre curarse y quitar una carta. */
    public boolean canGoBack() {
        return !used;
    }
}
