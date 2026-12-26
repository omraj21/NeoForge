package forge.neo.deck;

import forge.deck.Deck;
import forge.deck.DeckBase;
import forge.util.storage.IStorage;

/**
 * <b>Cuando dos nombres de mazo son el mismo fichero.</b>
 *
 * <p>El motor hace el fichero con el nombre del mazo menos algunos caracteres:
 * "Aggro?" y "Aggro" son los dos {@code Aggro.dck}, y en Windows y macOS
 * "aggro" tambien. Comparar solo los nombres dejaba que renombrar, duplicar o
 * guardar un draft pisara otro mazo sin decir nada (26-12-2026).
 *
 * <p>Todo lo que guarde con un nombre nuevo tiene que pasar por aqui. Sin
 * JavaFX: lo usan el PC y Android.
 */
public final class DeckNames {

    private DeckNames() {
    }

    /** Si dos nombres de mazo acaban en el mismo fichero (Windows no distingue mayusculas). */
    public static boolean sameFile(final String a, final String b) {
        return new Deck(a).getBestFileName().equalsIgnoreCase(new Deck(b).getBestFileName());
    }

    /**
     * Si guardar con este nombre caeria en el fichero de otro mazo (o evento)
     * de ese almacen.
     *
     * @param except el que no cuenta, por su nombre exacto: el que se esta
     *               renombrando. Null si cuentan todos.
     */
    public static boolean taken(final IStorage<? extends DeckBase> store, final String name,
                                final String except) {
        for (final DeckBase d : store) {
            if (!d.getName().equals(except) && sameFile(d.getName(), name)) {
                return true;
            }
        }
        return false;
    }

    /** Ese nombre, o "X (2)", "X (3)"... hasta dar con uno que no pise a nadie. */
    public static String free(final IStorage<? extends DeckBase> store, final String name) {
        String free = name;
        for (int n = 2; taken(store, free, null); n++) {
            free = name + " (" + n + ")";
        }
        return free;
    }
}
