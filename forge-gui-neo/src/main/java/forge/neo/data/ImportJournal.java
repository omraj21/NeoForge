package forge.neo.data;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * <b>El diario de una importacion</b>: para deshacerla entera si falla, tambien
 * si el juego se cierra a la mitad (26-12-2026).
 *
 * <p>Se escribe una vez, ANTES de tocar nada, con todo lo que se va a tocar. Lo
 * que se sustituye no se borra: se aparta al lado con {@link #ASIDE} en el
 * nombre, y deshacer es devolverle el suyo. Es instantaneo, no necesita sitio en
 * el disco y trae de vuelta todo, tambien lo que la copia en zip deja fuera.
 *
 * <p>Deshacer y limpiar se pueden cortar en cualquier punto y repetir desde el
 * principio: el resultado es el mismo. Si se cambia algo aqui, esa es la regla.
 *
 * <pre>
 * started                    o "done": acabo bien y solo queda limpiar
 * root C:\NeoForge\datos\    donde estaban los datos
 * zip 48213 1766778000000    tamanyo y fecha del zip que se importaba
 * file ...\decks\a.dck       fichero nuevo
 * existed ...\decks          se sustituye, y existia
 * absent ...\neo\cubes       se sustituye, y no existia
 * folder ...\decks\x         carpeta nueva: al deshacer se quita si queda vacia
 * end                        sin esta linea esta cortado, y no se toca nada
 * </pre>
 *
 * <p>En las rutas, un salto de linea va como {@code %0A} y un {@code %} como
 * {@code %25}: en Linux y en macOS el nombre de un mazo puede llevar los dos.
 */
final class ImportJournal {

    static final String FILE = "neo/import-en-curso";
    static final String ASIDE = ".before-import";

    private static final String STARTED = "started";
    private static final String DONE = "done";
    private static final String ROOT = "root ";
    private static final String ZIP = "zip ";
    private static final String END = "end";
    private static final String NEW_FILE = "file";
    private static final String EXISTED = "existed";
    private static final String ABSENT = "absent";
    private static final String NEW_FOLDER = "folder";

    private static final class Item {
        final String kind;
        final File file;

        Item(final String kind, final File file) {
            this.kind = kind;
            this.file = file;
        }
    }

    private final File root;
    private String zip;
    /** Lo que dice el del disco, o {@code null} si no se entiende. */
    private String state;
    private List<Item> items = new ArrayList<>();

    private ImportJournal(final File root) {
        this.root = root.getAbsoluteFile();
    }

    // ==================================================================
    // Uno nuevo

    /**
     * El de una importacion que va a empezar, todavia sin escribir.
     *
     * @param created  los ficheros que no existen y va a crear
     * @param replaced lo que va a sustituir entero, exista o no
     */
    static ImportJournal of(final File root, final File zip, final Iterable<File> created,
                            final Iterable<File> replaced) {
        final ImportJournal j = new ImportJournal(root);
        j.zip = id(zip);
        final Set<File> folders = new LinkedHashSet<>();
        for (final File f : created) {
            j.items.add(new Item(NEW_FILE, f.getAbsoluteFile()));
            missingParents(f, folders);
        }
        for (final File f : replaced) {
            j.items.add(new Item(exists(f) ? EXISTED : ABSENT, f.getAbsoluteFile()));
            missingParents(f, folders);
        }
        // Las de mas adentro primero: al deshacer, la de fuera ya esta vacia.
        final List<File> deepest = new ArrayList<>(folders);
        deepest.sort((a, b) -> b.getPath().length() - a.getPath().length());
        for (final File f : deepest) {
            j.items.add(new Item(NEW_FOLDER, f));
        }
        return j;
    }

    private static void missingParents(final File f, final Set<File> out) {
        File dir = f.getAbsoluteFile().getParentFile();
        while (dir != null && !exists(dir) && out.add(dir)) {
            dir = dir.getParentFile();
        }
    }

    /** A partir de aqui, si se corta, el siguiente arranque lo deshace. */
    void start(final NeoBackup.Probe probe) throws IOException {
        // Una ruta que no se volviera a leer igual no se podria deshacer.
        final String text = text(STARTED);
        if (!text.equals(new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8))) {
            throw new IOException("no se puede apuntar la ruta " + root);
        }
        probe.at("start");
        write(STARTED);
    }

    /** Aparta lo que se va a sustituir. Donde habia una carpeta queda otra, vacia. */
    void setAside(final NeoBackup.Probe probe) throws IOException {
        for (final Item i : items) {
            if (i.kind.equals(EXISTED)) {
                final boolean folder = i.file.isDirectory();
                probe.at("aside " + i.file);
                rename(i.file, aside(i.file));
                if (folder && !i.file.mkdir()) {
                    throw new IOException("no se puede crear " + i.file);
                }
            }
        }
    }

    /** Todo esta escrito y en el disco: a partir de aqui ya no se deshace. */
    void done(final NeoBackup.Probe probe) throws IOException {
        try {
            probe.at("done");
            write(DONE);
        } catch (final IOException e) {
            // En una carpeta de red puede dar error y haberse escrito. Si se deshiciera y
            // se cortara, el siguiente arranque leeria "done" y borraria lo apartado.
            final ImportJournal now = read(root);
            if (now == null || !now.isDone()) {
                throw e;
            }
        }
    }

    // ==================================================================
    // El que dejo otro arranque

    /** El que haya en el disco, o {@code null} si no hay ninguno. */
    static ImportJournal read(final File root) {
        final ImportJournal j = new ImportJournal(root);
        final File file = new File(j.root, FILE);
        if (!exists(file)) {
            return null;
        }
        try {
            j.parse(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).split("\n", -1));
        } catch (final IOException | RuntimeException e) {
            System.err.println("[neo] no se entiende " + file + ": " + e);
        }
        return j;
    }

    private void parse(final String[] lines) throws IOException {
        final int end = lines.length - 2; // tras el ultimo salto de linea queda una vacia
        if (end < 3 || !END.equals(lines[end]) || !lines[end + 1].isEmpty()
                || !(STARTED.equals(lines[0]) || DONE.equals(lines[0]))
                || !lines[1].startsWith(ROOT) || !lines[2].startsWith(ZIP)) {
            throw new IOException("esta cortado");
        }
        final String before = unescape(lines[1].substring(ROOT.length()));
        final boolean windows = before.endsWith("\\"); // en los demas, una barra asi es parte del nombre
        zip = lines[2].substring(ZIP.length());
        for (int n = 3; n < end; n++) {
            final String[] item = lines[n].split(" ", 2);
            final String kind = item[0];
            if (item.length < 2 || !(kind.equals(NEW_FILE) || kind.equals(EXISTED) || kind.equals(ABSENT)
                    || kind.equals(NEW_FOLDER))) {
                throw new IOException("linea desconocida: " + lines[n]);
            }
            // La carpeta portable se puede haber movido, o el USB tener hoy otra letra.
            final String path = unescape(item[1]);
            final boolean ours = path.startsWith(before);
            if (!ours && !before.equals(folder(root))) {
                throw new IOException("no se sabe donde esta ahora " + path);
            }
            final String inside = ours ? path.substring(before.length()) : null;
            items.add(new Item(kind, !ours ? new File(path)
                    : new File(root, windows ? inside.replace('\\', '/') : inside)));
        }
        state = lines[0];
    }

    boolean isStarted() {
        return STARTED.equals(state);
    }

    boolean isDone() {
        return DONE.equals(state);
    }

    /** Si es el zip que se importaba, y no otro que el jugador haya preparado despues. */
    boolean isMine(final File other) {
        return id(other).equals(zip);
    }

    private static String id(final File zip) {
        return zip.length() + " " + zip.lastModified();
    }

    // ==================================================================
    // Deshacer y limpiar

    /**
     * Lo deja todo como estaba. Si algo no se deja, sigue con lo demas y queda el
     * diario: el siguiente arranque lo reintenta.
     */
    void undo(final NeoBackup.Probe probe) {
        final List<Item> left = new ArrayList<>();
        final List<Item> folders = new ArrayList<>();
        for (final Item i : items) {
            if (i.kind.equals(NEW_FOLDER)) {
                if (!i.file.delete() && exists(i.file)) {
                    folders.add(i);
                }
                continue;
            }
            try {
                undo(i, probe);
            } catch (final IOException | RuntimeException e) {
                System.err.println("[neo] no ha vuelto a su sitio " + i.file + ": " + e);
                left.add(i);
            }
        }
        final boolean staged = remove(NeoBackup.PENDING, probe) & remove(NeoBackup.PENDING_MODE, probe);
        if (left.isEmpty() && staged && remove(FILE, probe)) {
            return;
        }
        // Solo lo que falta: lo que ya ha vuelto lo va a usar el jugador, y
        // deshacerlo otra vez borraria lo que haya hecho mientras tanto.
        left.addAll(folders);
        items = left;
        try {
            probe.at("rewrite");
            write(STARTED);
        } catch (final IOException e) {
            System.err.println("[neo] " + e); // vale el que hay
        }
    }

    private static void undo(final Item i, final NeoBackup.Probe probe) throws IOException {
        final File aside = aside(i.file);
        if (i.kind.equals(NEW_FILE)) {
            delete(i.file, probe);
        } else if (exists(aside)) {
            delete(i.file, probe);
            probe.at("back " + i.file);
            rename(aside, i.file);
        } else if (i.kind.equals(ABSENT)) {
            delete(i.file, probe);
        }
        // Si no, existia y no hay nada apartado: no se llego a mover, o ya ha vuelto.
    }

    /**
     * Borra lo que sobra cuando ha acabado bien: el zip, lo apartado y, lo ultimo,
     * el diario. {@code false} si queda algo; el siguiente arranque lo reintenta.
     */
    boolean clean(final NeoBackup.Probe probe) {
        boolean clean = true;
        final File pending = new File(root, NeoBackup.PENDING);
        if (!pending.exists() || isMine(pending)) {
            clean = remove(NeoBackup.PENDING, probe) & remove(NeoBackup.PENDING_MODE, probe);
        }
        for (final Item i : items) {
            if (i.kind.equals(EXISTED)) {
                clean &= remove(aside(i.file), probe);
            }
        }
        return clean && remove(FILE, probe);
    }

    private boolean remove(final String name, final NeoBackup.Probe probe) {
        return remove(new File(root, name), probe);
    }

    private static boolean remove(final File f, final NeoBackup.Probe probe) {
        try {
            delete(f, probe);
            return true;
        } catch (final IOException e) {
            System.err.println("[neo] " + e);
            return false;
        }
    }

    // ==================================================================
    // Ficheros

    static File aside(final File f) {
        return new File(f.getPath() + ASIDE);
    }

    private static void rename(final File from, final File to) throws IOException {
        // Linux pisaria sin avisar lo que hubiera. Y ATOMIC_MOVE para que nunca
        // copie: a medio copiar, un corte dejaria la carpeta partida en dos.
        if (exists(to)) {
            throw new IOException("ya existe " + to);
        }
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE);
    }

    /** Lo borra con todo lo de dentro, sin entrar en los enlaces. Si no esta, nada. */
    private static void delete(final File f, final NeoBackup.Probe probe) throws IOException {
        if (!exists(f)) {
            return;
        }
        final File[] kids = isFolder(f) ? f.listFiles() : null;
        if (kids != null) {
            for (final File k : kids) {
                delete(k, probe);
            }
        }
        probe.at("delete " + f);
        if (f.delete()) {
            return;
        }
        // Windows no borra un fichero de solo lectura.
        final BasicFileAttributes a = attributes(f);
        if (a != null && !a.isDirectory() && !a.isSymbolicLink()) {
            f.setWritable(true);
        }
        if (!f.delete() && exists(f)) {
            throw new IOException("no se puede borrar " + f);
        }
    }

    /** Tambien es {@code true} para un enlace que no lleva a ninguna parte: es del jugador. */
    static boolean exists(final File f) {
        return f.exists() || attributes(f) != null;
    }

    /** Una carpeta de verdad, y no un enlace a una: lo que hay al otro lado no es de aqui. */
    static boolean isFolder(final File f) {
        final BasicFileAttributes a = attributes(f);
        if (a == null || !a.isDirectory()) {
            return false;
        }
        if (!a.isOther()) {
            return true;
        }
        // En Windows puede ser una union, que lleva a otra carpeta, o una normal
        // dentro de OneDrive, que las marca igual pero no llevan a ningun sitio.
        try {
            return f.toPath().toRealPath().equals(
                    f.getAbsoluteFile().getParentFile().toPath().toRealPath().resolve(f.getName()));
        } catch (final IOException | InvalidPathException e) {
            return false;
        }
    }

    private static BasicFileAttributes attributes(final File f) {
        try {
            return Files.readAttributes(f.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (final IOException | InvalidPathException e) {
            return null;
        }
    }

    /** Acabada en separador, para que "datos2" no parezca dentro de "datos". */
    private static String folder(final File f) {
        return f.getPath().endsWith(File.separator) ? f.getPath() : f.getPath() + File.separator;
    }

    private String text(final String as) {
        final StringBuilder s = new StringBuilder();
        s.append(as).append('\n').append(ROOT).append(escape(folder(root))).append('\n');
        s.append(ZIP).append(zip).append('\n');
        for (final Item i : items) {
            s.append(i.kind).append(' ').append(escape(i.file.getPath())).append('\n');
        }
        return s.append(END).append('\n').toString();
    }

    private static String escape(final String path) {
        return path.replace("%", "%25").replace("\n", "%0A");
    }

    /** En este orden: al reves, el "%250A" de un "%0A" acabaria en un salto de linea. */
    private static String unescape(final String path) {
        return path.replace("%0A", "\n").replace("%25", "%");
    }

    private void write(final String as) throws IOException {
        SafeFiles.write(new File(root, FILE), text(as).getBytes(StandardCharsets.UTF_8));
    }
}
