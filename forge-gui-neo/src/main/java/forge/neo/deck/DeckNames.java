package forge.neo.deck;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;

import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckBase;
import forge.deck.DeckSection;
import forge.deck.io.DeckSerializer;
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

    /**
     * Un nombre que viene de fuera (una web, una lista, otro jugador), hecho
     * seguro como fichero en cualquier sistema. El motor no quita la barra
     * invertida, que en Windows separa carpetas: un mazo llamado "..\..\x" se
     * guardaba fuera de la suya (26-12-2026).
     *
     * <p>Los signos que el motor SI quita del fichero se quedan en el nombre,
     * como hasta ahora. Por eso al final se mira el fichero que sale: "C:ON" es
     * CON.dck, reservado en Windows, y "???" se queda en nada.
     */
    public static String clean(final String name) {
        String clean = (name == null ? "" : name).replaceAll("[\\\\/]", " ")
                .replaceAll("[\\x00-\\x1f\\x7f]", "").replaceAll("^[. ]+", "");
        // Cien letras; y 240 bytes, porque Linux y Android cuentan bytes (una
        // letra china son tres) y dejan 255 con el " (2)" y el ".dck".
        clean = clean.substring(0, Math.min(clean.length(), 100));
        while (!clean.isEmpty() && (Character.isHighSurrogate(clean.charAt(clean.length() - 1)) // medio emoji
                || clean.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 240)) {
            clean = clean.substring(0, clean.length() - 1);
        }
        clean = clean.replaceAll("[. ]+$", "");

        // Con un "_" delante porque, de un nombre sin nada, el motor da la fecha.
        final String file = new Deck("_" + clean).getBestFileName().substring(1);
        if (file.matches("[. ]*")) {
            return "Deck";
        }
        return file.split("\\.", 2)[0].trim().matches("(?i)(con|prn|aux|nul|(com|lpt)[1-9])")
                ? "_" + clean : clean;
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

    /**
     * Ese nombre, o "X (2)", "X (3)"... hasta dar con uno que no pise a nadie. Sale
     * como lo guarda el motor: "AC/DC" es "AC_DC", y un draft recien guardado se
     * buscaba con la barra y no estaba (26-12-2026).
     */
    public static String free(final IStorage<? extends DeckBase> store, final String name) {
        final String base = new Deck(name).getName();
        String free = base;
        for (int n = 2; taken(store, free, null); n++) {
            free = base + " (" + n + ")";
        }
        return free;
    }

    /**
     * Si ese fichero tiene el mazo ENTERO: acaba en salto de linea y, leido por
     * el motor, da el mismo nombre y el mismo total de cartas.
     *
     * <p>Hay que leerlo porque el motor no avisa: con el disco lleno escribe un
     * trozo, o nada, y no lanza ningun error; y su almacen apunta el mazo en la
     * lista ANTES de escribirlo, asi que {@code contains} dice siempre que si.
     * Se compara el total y no seccion por seccion porque al cargar un mazo el
     * motor puede pasar cartas de una a otra.
     */
    public static boolean written(final File f, final Deck d) {
        try {
            final byte[] bytes = Files.readAllBytes(f.toPath());
            if (bytes.length == 0 || bytes[bytes.length - 1] != '\n') {
                return false;
            }
            final Deck saved = DeckSerializer.fromFile(f);
            return saved != null && saved.getName().equals(d.getName()) && total(saved) == total(d);
        } catch (final IOException | RuntimeException e) {
            return false;
        }
    }

    private static int total(final Deck d) {
        int cards = 0;
        for (final Map.Entry<DeckSection, CardPool> section : d) {
            cards += section.getValue().countAll();
        }
        return cards;
    }
}
