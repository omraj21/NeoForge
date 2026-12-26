package forge.neo.deck;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import forge.deck.Deck;
import forge.deck.io.DeckStorage;
import forge.localinstance.properties.ForgeConstants;
import forge.neo.match.NeoFormat;
import forge.util.storage.IStorage;
import forge.util.storage.StorageImmediatelySerialized;

/**
 * Colecciones de mazos: <b>subcarpetas</b> de la carpeta del formato.
 *
 * <p>Pedido en itch.io el 27-09-2026: "Mis mazos / De Forge / De internet" no
 * basta cuando juegas Estandar de ahora y a ratos sets de 2010, y no quieres
 * todo mezclado en la misma pestanya.
 *
 * <p><b>Por que carpetas de verdad y no etiquetas en un fichero nuestro.</b>
 * Forge ya las entiende: {@code decks\commander} y {@code decks\constructed} se
 * cargan con subcarpetas ({@code CardCollections}, {@code withSubFolders=true})
 * y su GUI vieja las ensenya. Asi que una coleccion creada aqui se ve alli, una
 * carpeta que ya tuvieras montada alli aparece aqui sola, y renombrar un mazo
 * no lo saca de su coleccion — con etiquetas por nombre, si.
 *
 * <p><b>Por que no se usa el {@code getFolders()} de Forge.</b> Dos trampas en
 * su {@code StorageImmediatelySerialized}: crear una carpeta
 * ({@code getOrCreateSubfolder}) le pasa el serializador del PADRE, asi que lo
 * que guardes "dentro" se escribe en la carpeta de arriba; y
 * {@code StorageNestedFolders.add} lanza {@code UnsupportedOperationException}.
 * Ademas Brawl, Oathbreaker y Tiny Leaders ni siquiera se cargan con
 * subcarpetas. Aqui cada coleccion es su propio almacen, apuntando a su propia
 * carpeta, y se lee del disco la primera vez que se pide.
 *
 * <p>Los almacenes se guardan en un mapa para que la pantalla de mazos y el
 * constructor miren el MISMO objeto durante la sesion: si cada uno se hiciera
 * el suyo, guardar en uno no se veria en el otro hasta reiniciar.
 */
public final class DeckCollections {

    private DeckCollections() {
    }

    /** Un almacen por carpeta, por ruta absoluta. */
    private static final Map<String, IStorage<Deck>> CACHE = new HashMap<>();

    /** Lo mas largo que se deja poner de nombre: tiene que caber en una pestanya. */
    public static final int MAX_NAME = 32;

    /**
     * Si este formato admite colecciones.
     *
     * <p>Los que guardan mazos sueltos en su propia carpeta. Draft y sellado
     * no: ahi un "mazo" es un evento entero con los siete rivales dentro.
     */
    public static boolean isSupported(final NeoFormat format) {
        return root(format) != null;
    }

    /** La carpeta de mazos del formato, o null si no admite colecciones. */
    private static File root(final NeoFormat format) {
        if (format == null) {
            return null;
        }
        switch (format) {
            case COMMANDER:
            case PREDH:
            case DUEL_COMMANDER:
                return new File(ForgeConstants.DECK_COMMANDER_DIR);
            case ESTANDAR:
                return new File(ForgeConstants.DECK_CONSTRUCTED_DIR);
            case BRAWL:
                return new File(ForgeConstants.DECK_BRAWL_DIR);
            case OATHBREAKER:
                return new File(ForgeConstants.DECK_OATHBREAKER_DIR);
            case TINY_LEADERS:
                return new File(ForgeConstants.DECK_TINY_LEADERS_DIR);
            default:
                return null;
        }
    }

    /** Las colecciones de este formato, por orden alfabetico. */
    public static List<String> list(final NeoFormat format) {
        final List<String> out = new ArrayList<>();
        final File root = root(format);
        final File[] dirs = root == null ? null
                : root.listFiles(f -> f.isDirectory() && !f.isHidden()
                        && !f.getName().startsWith("."));
        if (dirs != null) {
            for (final File d : dirs) {
                out.add(d.getName());
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    /** El almacen de una coleccion, o null si no existe. */
    public static synchronized IStorage<Deck> storage(final NeoFormat format, final String name) {
        final File root = root(format);
        if (root == null || name == null) {
            return null;
        }
        final File dir = new File(root, name);
        if (!dir.isDirectory()) {
            return null;
        }
        return CACHE.computeIfAbsent(dir.getAbsolutePath(),
                k -> new StorageImmediatelySerialized<>(name,
                        new DeckStorage(dir, ForgeConstants.DECK_BASE_DIR)));
    }

    /** Los mazos de una coleccion. */
    public static List<Deck> decks(final NeoFormat format, final String name) {
        final List<Deck> out = new ArrayList<>();
        final IStorage<Deck> s = storage(format, name);
        if (s != null) {
            s.forEach(out::add);
        }
        return out;
    }

    /**
     * Que tiene de malo este nombre para una coleccion, o null si vale.
     *
     * <p>Es un nombre de carpeta: fuera lo que Windows no deja, y fuera lo que
     * ya exista <b>sin mirar mayusculas</b>, porque en Windows "Viejos" y
     * "viejos" son la misma carpeta.
     */
    public static String problem(final NeoFormat format, final String name, final String except) {
        final String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            return "home.collection.error.empty";
        }
        if (n.length() > MAX_NAME || n.startsWith(".") || n.endsWith(".")
                || !n.equals(n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", ""))) {
            return "home.collection.error.chars";
        }
        for (final String other : list(format)) {
            if (other.equalsIgnoreCase(n) && (except == null || !other.equalsIgnoreCase(except))) {
                return "home.collection.error.exists";
            }
        }
        return null;
    }

    /** Crea una coleccion vacia. Devuelve true si ya esta en el disco. */
    public static boolean create(final NeoFormat format, final String name) {
        if (problem(format, name, null) != null) {
            return false;
        }
        final File dir = new File(root(format), name.trim());
        return dir.mkdirs() || dir.isDirectory();
    }

    /** Le cambia el nombre. Los mazos de dentro van con ella. */
    public static synchronized boolean rename(final NeoFormat format, final String from,
                                              final String to) {
        final File root = root(format);
        if (root == null || problem(format, to, from) != null) {
            return false;
        }
        final File src = new File(root, from);
        final File dst = new File(root, to.trim());
        if (!src.isDirectory()) {
            return false;
        }
        // Solo cambian las mayusculas: en Windows es la misma carpeta, y
        // renameTo directo a veces no hace nada. Se pasa por un nombre de paso.
        if (src.getName().equalsIgnoreCase(dst.getName()) && !src.getName().equals(dst.getName())) {
            final File tmp = new File(root, from + ".neo-renombrando");
            if (!src.renameTo(tmp) || !tmp.renameTo(dst)) {
                return false;
            }
        } else if (!src.renameTo(dst)) {
            return false;
        }
        CACHE.remove(src.getAbsolutePath());
        return true;
    }

    /**
     * Borra una coleccion <b>sin borrar ningun mazo</b>: los suyos vuelven a
     * "Mis mazos".
     *
     * <p>Lo que se quita es la carpeta, no lo que hay dentro. Si en "Mis mazos"
     * ya hay uno con el mismo nombre, el que vuelve se trae un " (2)" detras
     * en vez de pisarlo. Devuelve cuantos mazos se han movido, o -1 si algo ha
     * fallado (y entonces la carpeta se queda donde estaba, con el mazo que ha
     * fallado y los que iban detras).
     */
    public static synchronized int delete(final NeoFormat format, final String name) {
        final IStorage<Deck> from = storage(format, name);
        if (from == null) {
            return -1;
        }
        final IStorage<Deck> to = format.storage();
        int moved = 0;
        for (final Deck d : new ArrayList<>(decks(format, name))) {
            if (!addNew(to, new Deck(d, DeckNames.free(to, d.getName())))) {
                return -1;
            }
            from.delete(d.getName());
            moved++;
        }
        final File dir = new File(root(format), name);
        CACHE.remove(dir.getAbsolutePath());
        // Si queda algo que no es un mazo (un fichero de otro programa), la
        // carpeta no se puede borrar: se deja, y se dice que ha fallado.
        return dir.delete() ? moved : -1;
    }

    /**
     * Mueve un mazo a otra coleccion ({@code to == null} = "Mis mazos").
     *
     * <p>Si el mazo no es tuyo (un preconstruido de Forge, uno de internet) no
     * se mueve: se <b>copia</b>, que es lo unico que tiene sentido — el
     * original vuelve a salir en cada arranque.
     *
     * <p>Primero se escribe el nuevo y despues se borra el viejo: al reves, un
     * fallo a mitad dejaria el mazo sin ninguna de las dos copias.
     *
     * @param from la coleccion donde esta ahora, {@code null} para "Mis mazos"
     * @param own  si el mazo es tuyo (si hay que borrar el de origen)
     * @return null si ha ido bien, o la clave de texto del problema
     */
    /**
     * <b>Renombrar un mazo tuyo sin abrir el editor</b> (Discord, 21-11-2026),
     * en su sitio: su coleccion ({@code in}) o "Mis mazos" ({@code in} null).
     * Como "Renombrar" + "Guardar" en el editor ({@code DeckEditor.save}): se
     * guarda con el nombre nuevo en el MISMO almacen y se borra el viejo. La
     * marca de bracket va por nombre: se lleva al nuevo. Si el nombre ya es de
     * otro mazo, NO se pisa. Lo usan el PC ({@code HomeScreen}) y Android.
     *
     * <p>El viejo no se borra hasta haber leido del disco el nuevo, y "otro
     * mazo" es el que da el mismo FICHERO ({@link DeckNames}). Con "zz: A" ->
     * "zz A" decia que si y no quedaba ninguno: el fichero que borraba al final
     * era el que acababa de escribir (26-12-2026).
     *
     * @return null si ha ido bien (o no habia nada que hacer), o la clave de
     *         {@code NeoText} del problema, con el nombre nuevo de argumento
     */
    public static synchronized String renameDeck(final NeoFormat format, final String in,
                                                 final Deck deck, final String name) {
        final String to = name == null ? "" : name.trim();
        if (deck == null || to.isEmpty() || to.equals(deck.getName())) {
            return null;
        }
        final IStorage<Deck> store = in == null ? format.storage() : storage(format, in);
        if (store == null) {
            return "home.collection.error.disk";
        }
        final String from = deck.getName();
        if (DeckNames.taken(store, to, from)) {
            return "deck.rename.taken";
        }
        final Deck renamed = new Deck(deck, to);
        // El motor guarda "AC/DC" como "AC_DC", y quien llama lo busca por el
        // nombre que ha pedido. Se dice que no, como siempre, pero antes de
        // escribir: se quedaba una copia "AC_DC" suelta.
        if (!renamed.getName().equals(to)) {
            return "questPick.rename.invalid";
        }
        final Integer bracket = DeckBracket.marked(format, from);
        if (DeckNames.sameFile(from, to)) {
            if (!rewrite(store, deck, renamed)) {
                return "home.collection.error.save";
            }
        } else if (addNew(store, renamed)) {
            store.delete(from);
        } else {
            return "home.collection.error.save";
        }
        if (bracket != null) {
            DeckBracket.mark(format, from, null);
            DeckBracket.mark(format, to, bracket);
        }
        return null;
    }

    /**
     * Una copia del mazo con otro nombre (Discord, 22-11-2026: <i>"a duplicate
     * button with following rename prompt to duplicate the deck in the current
     * collection"</i>), para probar cambios sin perder el bueno. Va al MISMO
     * almacen si es tuyo ({@code own}); uno de Forge o de internet, a "Mis
     * mazos" del formato, que es donde se puede tocar. Lleva su marca de
     * bracket y sus notas (el comentario viaja con {@code new Deck(deck, to)}).
     * Nunca pisa otro mazo. Devuelve null si ha ido bien, o la clave del
     * problema ({@code deck.rename.taken} con el nombre).
     */
    public static synchronized String duplicateDeck(final NeoFormat format, final String in,
                                                    final boolean own, final Deck deck,
                                                    final String name) {
        final String to = name == null ? "" : name.trim();
        if (deck == null || to.isEmpty()) {
            return "home.collection.error.disk";
        }
        final IStorage<Deck> store = !own || in == null ? format.storage() : storage(format, in);
        if (store == null) {
            return "home.collection.error.disk";
        }
        if (DeckNames.taken(store, to, null)) {
            return "deck.rename.taken";
        }
        final Deck copy = new Deck(deck, to);
        // Lo de "AC/DC", como en renameDeck.
        if (!copy.getName().equals(to)) {
            return "questPick.rename.invalid";
        }
        if (!addNew(store, copy)) {
            return "home.collection.error.save";
        }
        final Integer bracket = DeckBracket.marked(format, deck.getName());
        if (bracket != null) {
            DeckBracket.mark(format, to, bracket);
        }
        return null;
    }

    /** El nombre que se ofrece para la copia: "X (2)", o el siguiente libre. */
    public static synchronized String duplicateName(final NeoFormat format, final String in,
                                                    final boolean own, final Deck deck) {
        final IStorage<Deck> store = !own || in == null ? format.storage() : storage(format, in);
        final String base = deck == null ? "" : deck.getName();
        if (store == null) {
            return base + " (2)";
        }
        // Si ya es una copia ("X (3)"), la siguiente parte de "X", no de "X (3) (2)".
        final String root = base.replaceFirst("\\s\\(\\d+\\)$", "");
        if (!DeckNames.taken(store, root + " (2)", null)) {
            return root + " (2)";
        }
        return DeckNames.free(store, root);
    }

    /**
     * Guarda un mazo nuevo. Si no queda entero en el disco, lo quita y devuelve
     * false: solo con un true se puede borrar el de antes. Mover un mazo o borrar
     * su coleccion se fiaban de {@code contains}, y con el disco lleno lo perdian
     * (26-12-2026).
     */
    private static boolean addNew(final IStorage<Deck> store, final Deck deck) {
        if (write(store, deck)) {
            return true;
        }
        store.delete(deck.getName());
        return false;
    }

    /**
     * Cambia el nombre de un mazo que se queda en SU MISMO fichero ("Aggro" ->
     * "aggro", "Aggro?" -> "Aggro"). Aqui no se puede escribir el nuevo antes de
     * quitar el viejo, asi que primero se guarda una copia al lado
     * ({@code .dck.antes}: el almacen solo lista los {@code .dck}). Si el nuevo
     * no queda entero, todo vuelve a como estaba y devuelve false.
     */
    private static boolean rewrite(final IStorage<Deck> store, final Deck deck, final Deck renamed) {
        final File file = fileOf(store, deck);
        final File before = new File(file.getPath() + ".antes");
        // Un .dck puesto a mano puede no llamarse como su mazo: ese ni se toca.
        final boolean onDisk = file.isFile();
        if (onDisk) {
            try {
                Files.copy(file.toPath(), before.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (final IOException e) {
                System.err.println("[neo] sin copia de " + file.getName() + " no se renombra: " + e);
                before.delete();
                return false;
            }
        }
        final Deck original = store.get(deck.getName());
        store.delete(deck.getName());
        if (write(store, renamed)) {
            if (onDisk) {
                before.delete();
            }
            return true;
        }
        store.delete(renamed.getName());
        try {
            store.add(original);
        } catch (final RuntimeException e) {
            // Solo hacia falta para la lista: el fichero lo devuelve la copia.
            System.err.println("[neo] no se ha podido volver a escribir " + file.getName() + ": " + e);
        }
        if (onDisk) {
            try {
                Files.move(before.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (final IOException e) {
                System.err.println("[neo] el mazo original se ha quedado en " + before + ": " + e);
            }
        }
        return false;
    }

    /** Escribe el mazo y lo vuelve a leer: true solo si esta entero en el disco. */
    private static boolean write(final IStorage<Deck> store, final Deck deck) {
        try {
            store.add(deck);
        } catch (final RuntimeException e) {
            System.err.println("[neo] no se ha podido escribir el mazo \"" + deck.getName() + "\": " + e);
            return false;
        }
        return DeckNames.written(fileOf(store, deck), deck);
    }

    private static File fileOf(final IStorage<Deck> store, final Deck deck) {
        return new File(store.getFullPath(), deck.getBestFileName() + ".dck");
    }

    /**
     * Guarda las notas del mazo en su sitio ({@link DeckNotes}): se le pone el
     * comentario y se vuelve a escribir el {@code .dck} en el mismo almacen.
     * Solo para un mazo tuyo. Devuelve null o la clave del problema.
     */
    public static synchronized String saveNotes(final NeoFormat format, final String in,
                                                final Deck deck, final String notes) {
        if (deck == null) {
            return "home.collection.error.disk";
        }
        final IStorage<Deck> store = in == null ? format.storage() : storage(format, in);
        if (store == null) {
            return "home.collection.error.disk";
        }
        DeckNotes.set(deck, notes);
        store.add(deck);
        return null;
    }

    public static synchronized String move(final NeoFormat format, final Deck deck,
                                           final String from, final boolean own,
                                           final String to) {
        final IStorage<Deck> dst = to == null ? format.storage() : storage(format, to);
        final IStorage<Deck> src = !own ? null
                : from == null ? format.storage() : storage(format, from);
        if (dst == null || deck == null) {
            return "home.collection.error.move";
        }
        if (dst == src) {
            return null;
        }
        if (DeckNames.taken(dst, deck.getName(), null)) {
            return "home.collection.error.taken";
        }
        if (!addNew(dst, new Deck(deck, deck.getName()))) {
            return "home.collection.error.move";
        }
        if (src != null && src.contains(deck.getName())) {
            src.delete(deck.getName());
        }
        return null;
    }
}
