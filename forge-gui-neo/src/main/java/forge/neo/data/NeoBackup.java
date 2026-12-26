package forge.neo.data;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.SyncFailedException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * <b>Tus datos en un zip: exportar, e importar en otro sitio.</b>
 *
 * <p>Pedido en Discord el 30-09-2026: <i>"an import/export system in game ...
 * where you can copy old data for updates or between platforms? Rather than
 * manually going into files ... And it would also keep track of correct art
 * style / foil"</i>. El arte y el foil ya van dentro de cada {@code .dck}
 * (edicion, numero de arte y la marca de foil por carta), asi que basta con
 * llevarse los ficheros enteros.
 *
 * <p><b>Pura</b> (sin JavaFX, sin nada que Android 8 no tenga): la usan el
 * escritorio y Android por el jar, y es lo que hace posible pasar los datos
 * de uno a otro. Las dos plataformas tienen la misma carpeta de datos
 * ({@code CarpetaPublica.kt}: "datos\ del PC y Documents/NeoForge del movil
 * son la misma carpeta"), menos la Aventura, que cada una guarda en un sitio:
 * por eso en el zip va aparte ({@code adventure/}) y cada una la escribe donde
 * la lee ({@link Places}).
 *
 * <p><b>Importar no se hace con el juego abierto.</b> Con los mazos, la Quest
 * y los ajustes cargados, al cerrarse el juego los volveria a guardar ENCIMA
 * de lo importado. Asi que {@link #stage} solo deja el zip preparado, y
 * {@link #applyPending} lo aplica en el siguiente arranque, antes de que el
 * motor lea nada — como la mudanza de carpeta de Android. Y antes de tocar
 * nada, una copia de lo que habia ({@code neo/backups}): importar se deshace.
 * Si falla o se corta a la mitad se deshace solo ({@link ImportJournal}).
 */
public final class NeoBackup {

    private NeoBackup() {
    }

    /** Version del formato del zip. */
    public static final int FORMAT = 1;
    static final String MANIFEST = "neoforge-backup.properties";
    static final String DATA = "data/";
    static final String ADVENTURE = "adventure/";

    /** Que se lleva. La musica solo si se pide: pesa mucho. */
    public enum Group {
        DECKS("decks/"),
        QUEST("quest/"),
        ADVENTURE_SAVES(),
        ACHIEVEMENTS("achievements/"),
        PUZZLES("puzzle/"),
        TOURNAMENT("tournament/"),
        LOOK("neo/avatars/", "neo/playmats/", "neo/sleeves/"),
        /** La partida de Rogue Commander: la guarda el motor ({@code RogueIO}). */
        ROGUE("rogue-commander/"),
        /** Los cubos traidos de CubeCobra. */
        CUBES("neo/cubes/"),
        /** Los perfiles de la IA del jugador. */
        AI_PROFILES("neo/ai/"),
        SETTINGS("preferences/neo.properties"),
        MUSIC("neo/music/", "custom/");

        final List<String> paths;

        Group(final String... paths) {
            this.paths = Arrays.asList(paths);
        }
    }

    /**
     * Donde vive cada cosa en ESTE dispositivo.
     *
     * @param root      la carpeta de datos (la de Forge: decks, quest, preferences...)
     * @param adventure la de las partidas de la Aventura en este dispositivo
     */
    public static final class Places {
        public final File root;
        public final File adventure;

        public Places(final File root, final File adventure) {
            this.root = root;
            this.adventure = adventure;
        }
    }

    public enum Mode {
        /** Lo que ya tienes no se toca: solo entra lo que falta. */
        ADD,
        /** Queda como en el zip (lo tuyo va antes a una copia). */
        REPLACE
    }

    /** Lo que trae un zip (o lo que se ha exportado): cuantos ficheros de cada grupo. */
    public static final class Summary {
        public final Map<Group, Integer> counts = new EnumMap<>(Group.class);
        public int decks;
        public String version = "";
        public String platform = "";
        public String date = "";
        public boolean valid;

        public int total() {
            int n = 0;
            for (final int c : counts.values()) {
                n += c;
            }
            return n;
        }

        public int count(final Group g) {
            final Integer c = counts.get(g);
            return c == null ? 0 : c;
        }
    }

    // ==================================================================
    // Exportar

    /**
     * Mete en {@code zip} los datos de {@code places}. La musica solo si
     * {@code music}. {@code version} y {@code platform} van al manifest para
     * ensenyarlos al importar.
     */
    public static Summary export(final Places places, final File zip, final boolean music,
                                 final String version, final String platform) throws IOException {
        final Set<Group> groups = new HashSet<>(Arrays.asList(Group.values()));
        if (!music) {
            groups.remove(Group.MUSIC);
        }
        return export(places, zip, groups, version, platform);
    }

    static Summary export(final Places places, final File zip, final Set<Group> groups,
                          final String version, final String platform) throws IOException {
        final Summary s = new Summary();
        s.version = version == null ? "" : version;
        s.platform = platform == null ? "" : platform;
        s.date = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(new Date());
        final File parent = zip.getAbsoluteFile().getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        final File tmp = new File(zip.getPath() + ".tmp");
        try (FileOutputStream file = new FileOutputStream(tmp);
             ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(file))) {
            for (final Group g : Group.values()) {
                if (!groups.contains(g)) {
                    continue;
                }
                int n = 0;
                if (g == Group.ADVENTURE_SAVES) {
                    n += addTree(out, places.adventure, ADVENTURE, s);
                } else {
                    for (final String p : g.paths) {
                        final File f = new File(places.root, p);
                        if (p.endsWith("/")) {
                            n += addTree(out, f, DATA + p, s);
                        } else if (f.isFile()) {
                            addFile(out, f, DATA + p);
                            n++;
                        }
                    }
                }
                s.counts.put(g, n);
            }
            // El manifest, al final: ya se sabe cuanto hay.
            final Properties m = new Properties();
            m.setProperty("format", String.valueOf(FORMAT));
            m.setProperty("version", s.version);
            m.setProperty("platform", s.platform);
            m.setProperty("date", s.date);
            m.setProperty("decks", String.valueOf(s.decks));
            for (final Map.Entry<Group, Integer> e : s.counts.entrySet()) {
                m.setProperty("group." + e.getKey().name(), String.valueOf(e.getValue()));
            }
            out.putNextEntry(new ZipEntry(MANIFEST));
            final Writer w = new OutputStreamWriter(out, StandardCharsets.UTF_8);
            m.store(w, "Neo Forge");
            w.flush();
            out.closeEntry();
            out.finish();
            out.flush();
            try {
                file.getFD().sync(); // al importar, esta copia es lo que queda de lo de antes
            } catch (final SyncFailedException e) {
                // hay discos de red que no lo admiten
            }
        } catch (final IOException | RuntimeException e) {
            tmp.delete(); // con el disco lleno, lo que deja a medias lo dejaria lleno
            throw e;
        }
        if (zip.exists() && !zip.delete()) {
            throw new IOException("no se puede sustituir " + zip);
        }
        if (!tmp.renameTo(zip)) {
            throw new IOException("no se puede escribir " + zip);
        }
        s.valid = true;
        return s;
    }

    private static int addTree(final ZipOutputStream out, final File dir, final String prefix,
                               final Summary s) throws IOException {
        if (dir == null || !dir.isDirectory()) {
            return 0;
        }
        int n = 0;
        final File[] kids = dir.listFiles();
        if (kids == null) {
            return 0;
        }
        Arrays.sort(kids);
        for (final File k : kids) {
            if (k.isDirectory()) {
                n += addTree(out, k, prefix + k.getName() + "/", s);
            } else if (wanted(k.getName()) && !deviceOnly(prefix + k.getName())) {
                addFile(out, k, prefix + k.getName());
                n++;
                if (k.getName().toLowerCase(Locale.ROOT).endsWith(".dck")) {
                    s.decks++;
                }
            }
        }
        return n;
    }

    /**
     * Lo de ESTE dispositivo que no se lleva: la configuracion de la Aventura
     * (ventana, pantalla completa, escala), como las claves de DEVICE_KEYS.
     */
    static boolean deviceOnly(final String zipName) {
        return (ADVENTURE + "settings.json").equals(zipName);
    }

    /** Lo que nunca va: registros, cerrojos, basura del sistema y lo apartado. */
    static boolean wanted(final String name) {
        final String n = name.toLowerCase(Locale.ROOT);
        return !n.endsWith(".log") && !n.endsWith(".lock") && !n.equals("thumbs.db")
                && !n.equals(".ds_store") && !n.equals("icon\r") && !n.endsWith(".tmp") && !setAside(name);
    }

    /**
     * Un fichero del jugador que el juego aparto en este equipo: lo ilegible
     * ({@code .broken-<fecha>}) y lo de una importacion ({@link ImportJournal}).
     * Como no va en ninguna copia, Reemplazar no lo puede quitar.
     */
    private static boolean setAside(final String name) {
        return name.endsWith(ImportJournal.ASIDE) || name.matches("(?s).*\\.broken-[0-9-]+");
    }

    private static void addFile(final ZipOutputStream out, final File f, final String name) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
            copy(in, out);
        }
        out.closeEntry();
    }

    // ==================================================================
    // Mirar un zip antes de importarlo

    /** Lo que trae; {@code valid} a false si no es una copia de Neo Forge. */
    public static Summary inspect(final File zip) {
        final Summary s = new Summary();
        try (ZipFile z = new ZipFile(zip)) {
            final ZipEntry e = z.getEntry(MANIFEST);
            if (e == null) {
                return s;
            }
            final Properties m = new Properties();
            try (Reader r = new InputStreamReader(z.getInputStream(e), StandardCharsets.UTF_8)) {
                m.load(r);
            }
            s.version = m.getProperty("version", "");
            s.platform = m.getProperty("platform", "");
            s.date = m.getProperty("date", "");
            s.decks = parse(m.getProperty("decks"));
            for (final Group g : Group.values()) {
                final String v = m.getProperty("group." + g.name());
                if (v != null) {
                    s.counts.put(g, parse(v));
                }
            }
            s.valid = parse(m.getProperty("format")) >= 1;
        } catch (final IOException | RuntimeException e) {
            s.valid = false;
        }
        return s;
    }

    private static int parse(final String v) {
        try {
            return v == null ? 0 : Integer.parseInt(v.trim());
        } catch (final NumberFormatException e) {
            return 0;
        }
    }

    // ==================================================================
    // Importar: se prepara ahora, se aplica al arrancar

    static final String PENDING = "neo/import-pendiente.zip";
    static final String PENDING_MODE = "neo/import-pendiente.modo";
    static final String RESULT = "neo/import-resultado.properties";
    static final String BACKUPS = "neo/backups";

    /** Deja {@code zip} listo para aplicarse en el siguiente arranque. */
    public static void stage(final File root, final File zip, final Mode mode) throws IOException {
        final File dest = new File(root, PENDING);
        dest.getParentFile().mkdirs();
        // El modo antes que el zip, y sin el zip de otra vez: si se corta aqui,
        // el siguiente arranque no puede reemplazar con uno que era para anyadir.
        dest.delete();
        try (Writer w = new OutputStreamWriter(new FileOutputStream(new File(root, PENDING_MODE)),
                StandardCharsets.UTF_8)) {
            w.write(mode.name());
        }
        try (InputStream in = new BufferedInputStream(new FileInputStream(zip));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
            copy(in, out);
        }
    }

    /** Si hay algo que hacer al arrancar: un zip, o una importacion que se quedo a medias. */
    public static boolean hasPending(final File root) {
        return new File(root, PENDING).isFile() || ImportJournal.exists(new File(root, ImportJournal.FILE));
    }

    /**
     * Por aqui las pruebas hacen fallar o cortan la importacion: se llama antes de
     * cada cambio en los datos del jugador, y despues de escribir cada entrada.
     */
    static class Probe {
        void at(final String step) throws IOException {
        }
    }

    /** Un "no" con motivo. Sale tal cual en la ventana: por eso no va en ningun idioma. */
    private static final class Refused extends IOException {
        Refused(final String why) {
            super(why);
        }

        @Override
        public String toString() {
            return getMessage();
        }
    }

    /**
     * Lo que hay que hacer en el arranque, ANTES de que el motor o los ajustes
     * lean nada. No lanza nunca: un fallo aqui no puede dejar el juego sin
     * abrir. Lo que haya pasado queda en {@link #takeResult}.
     */
    public static void applyPending(final Places places) {
        applyPending(places, new Probe());
    }

    static void applyPending(final Places places, final Probe probe) {
        try {
            final ImportJournal old = ImportJournal.read(places.root);
            if ((old == null || finish(places, old, probe)) && new File(places.root, PENDING).isFile()) {
                importPending(places, probe);
            }
        } catch (final RuntimeException | Error e) {
            // Aqui no se deshace nada: queda el diario, y lo hace el siguiente arranque.
            System.err.println("[neo] importar: " + e);
        }
    }

    /** Termina lo que otro arranque dejo a medias. {@code false}: hoy no se importa nada. */
    private static boolean finish(final Places places, final ImportJournal old, final Probe probe) {
        final Properties result = new Properties();
        if (old.isStarted()) {
            old.undo(probe);
            result.setProperty("error", "interrupted");
            report(places.root, result);
        } else if (old.isDone()) {
            final File pending = new File(places.root, PENDING);
            final boolean another = pending.isFile() && !old.isMine(pending);
            if (old.clean(probe)) {
                return true;
            }
            if (another) {
                // Lo apartado sigue ahi: no hay donde apartar lo de ahora.
                discardPending(places.root);
                result.setProperty("error", "interrupted: " + new File(places.root, ImportJournal.FILE));
                report(places.root, result);
            }
        }
        // Y si el diario no se entiende no se toca nada, ni el zip: lo cuenta takeResult.
        return false;
    }

    private static void importPending(final Places places, final Probe probe) {
        final File pending = new File(places.root, PENDING);
        final File modeFile = new File(places.root, PENDING_MODE);
        final Properties result = new Properties();
        ImportJournal done = null;
        try {
            Mode mode = Mode.ADD;
            if (modeFile.isFile()) {
                try (Reader r = new InputStreamReader(new FileInputStream(modeFile), StandardCharsets.UTF_8)) {
                    final char[] buf = new char[32];
                    final int n = r.read(buf);
                    if (n > 0 && "REPLACE".equals(new String(buf, 0, n).trim())) {
                        mode = Mode.REPLACE;
                    }
                }
            }
            final Summary incoming = inspect(pending);
            if (!incoming.valid) {
                throw new Refused("not-a-backup");
            }
            final Work work = prepare(places, pending, mode);
            // 1. La copia de lo que se va a tocar: de los grupos que trae. Cuando ya se
            // sabe que se puede importar: solo se guardan cinco, y repetir una que no
            // se puede acabaria echando la buena.
            final Set<Group> touched = new HashSet<>(incoming.counts.keySet());
            touched.addAll(work.groups);
            final File backups = new File(places.root, BACKUPS);
            final String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
            final File safety = new File(backups, "antes-de-importar-" + stamp + ".zip");
            export(places, safety, touched, "", "backup");
            pruneBackups(backups, 5);
            result.setProperty("backup", safety.getAbsolutePath());
            // 2. Y el zip.
            apply(places, pending, mode, work, probe);
            done = work.journal;
            result.setProperty("mode", mode.name());
            result.setProperty("written", String.valueOf(work.written));
            result.setProperty("kept", String.valueOf(work.kept));
            result.setProperty("decks", String.valueOf(incoming.decks));
            result.setProperty("from", incoming.platform);
            result.setProperty("version", incoming.version);
        } catch (final IOException | RuntimeException | Error e) {
            result.setProperty("error", String.valueOf(e));
        }
        report(places.root, result);
        if (done != null) {
            done.clean(probe);
        } else if (!ImportJournal.exists(new File(places.root, ImportJournal.FILE))) {
            // Un zip que falla no puede volver a intentarse en cada arranque.
            discardPending(places.root);
        }
    }

    private static void discardPending(final File root) {
        new File(root, PENDING).delete();
        new File(root, PENDING_MODE).delete();
    }

    private static void report(final File root, final Properties result) {
        final File out = new File(root, RESULT);
        try {
            SafeFiles.store(result, out, "Neo Forge");
        } catch (final IOException e) {
            out.delete(); // sin resultado el juego abre igual, pero el de otra vez enganyaria
        }
    }

    /**
     * Lo que paso en la ultima importacion, una vez (se borra al leerlo), o
     * {@code null} si no hubo ninguna. Con {@code partial}, los datos no han
     * vuelto del todo a su sitio: hay que cerrar el juego y abrirlo otra vez.
     */
    public static Properties takeResult(final File root) {
        final File f = new File(root, RESULT);
        Properties p = null;
        if (f.isFile()) {
            try {
                p = SafeFiles.load(f);
            } catch (final IOException e) {
                p = new Properties();
                p.setProperty("error", String.valueOf(e));
            }
            f.delete();
        }
        // Lo dice el diario y no el resultado: con el disco lleno, el resultado
        // tampoco se ha podido escribir.
        final ImportJournal journal = ImportJournal.read(root);
        if (journal != null && !journal.isDone()) {
            p = p == null ? new Properties() : p;
            p.setProperty("partial", "true");
            if (p.getProperty("error") == null) {
                p.setProperty("error", "interrupted");
            }
            if (p.getProperty("backup") == null) {
                p.setProperty("backup", new File(root, BACKUPS).getAbsolutePath());
            }
        }
        return p;
    }

    /** Todo lo que va a hacer una importacion, decidido antes de tocar nada. */
    private static final class Work {
        /** De los que el zip trae algo de verdad, y no los que nombra su manifest. */
        final Set<Group> groups = EnumSet.noneOf(Group.class);
        /** Lo que se escribe: el nombre en el zip y donde va. */
        final Map<String, File> files = new HashMap<>();
        /** Los ajustes ya fundidos, o {@code null} si el zip no trae. */
        Properties settings;
        ImportJournal journal;
        int written;
        /** Lo que ya habia y se deja (modo ADD). */
        int kept;
    }

    private static final Pattern CONTROL = Pattern.compile("\\p{Cntrl}");

    /** Mira el zip entero y decide. Si algo no cuadra lanza, y no ha cambiado nada. */
    private static Work prepare(final Places places, final File zip, final Mode mode) throws IOException {
        final Work w = new Work();
        final Set<File> created = new LinkedHashSet<>();
        try (ZipFile z = new ZipFile(zip)) {
            // Por su nombre con "/": hay que verlos todos antes de decidir ninguno.
            final Map<String, ZipEntry> entries = new LinkedHashMap<>();
            final java.util.Enumeration<? extends ZipEntry> all = z.entries();
            while (all.hasMoreElements()) {
                final ZipEntry e = all.nextElement();
                final String name = e.getName();
                // Un salto de linea partiria el diario. "Icon\r" es de macOS, va en
                // copias de antes y no se escribe nunca.
                if (CONTROL.matcher(name).find() && !name.endsWith("/Icon\r")) {
                    throw new Refused("damaged-backup: " + CONTROL.matcher(name).replaceAll("?"));
                }
                if (!e.isDirectory() && destination(places, name) != null) {
                    entries.put(normal(name), e);
                    w.groups.add(groupOf(name));
                }
            }
            final ZipEntry settings = entries.remove(DATA + Group.SETTINGS.paths.get(0));
            final Properties mine = settings == null ? null : currentSettings(places.root);
            final Properties theirs = settings == null ? null : settingsIn(z, settings);
            final ImportBlocks blocks = new ImportBlocks(places.root, mode, z, entries, mine, theirs);
            if (settings != null) {
                w.settings = mergeSettings(mine, theirs, mode, blocks);
            }
            for (final Map.Entry<String, ZipEntry> e : entries.entrySet()) {
                final String name = e.getValue().getName();
                final File dest = destination(places, name);
                if (mode == Mode.ADD && (blocks.skips(e.getKey()) || ImportJournal.exists(dest))) {
                    w.kept++;
                    continue;
                }
                w.files.put(name, dest);
                if (mode == Mode.ADD) {
                    created.add(dest);
                }
            }
        }
        final List<File> replaced = new ArrayList<>();
        for (final Group g : w.groups) {
            for (final File f : where(places, g)) {
                // Sin diario no se sabe de que es, y puede ser lo unico que quede.
                if (ImportJournal.exists(ImportJournal.aside(f))) {
                    throw new Refused("interrupted: " + ImportJournal.aside(f));
                }
                if (mode == Mode.REPLACE || g == Group.SETTINGS) {
                    replaced.add(f);
                }
            }
        }
        w.journal = ImportJournal.of(places.root, zip, created, replaced);
        return w;
    }

    /** Donde guarda este dispositivo un grupo: lo que Reemplazar sustituye entero. */
    private static List<File> where(final Places places, final Group g) {
        final List<File> out = new ArrayList<>();
        if (g == Group.ADVENTURE_SAVES) {
            out.add(places.adventure);
        }
        for (final String p : g.paths) {
            out.add(new File(places.root, p));
        }
        if (g == Group.SETTINGS) {
            out.add(settingsBackup(places.root));
        }
        return out;
    }

    /** O queda todo hecho y en el disco, o lanza y queda todo como estaba. */
    private static void apply(final Places places, final File zip, final Mode mode, final Work w,
                              final Probe probe) throws IOException {
        try {
            w.journal.start(probe);
            w.journal.setAside(probe);
            if (w.settings != null) {
                // En la copia tambien: con la de antes, unos ajustes que se rompieran
                // en la primera sesion volverian a la run y los drafts de antes.
                for (final File f : where(places, Group.SETTINGS)) {
                    f.getParentFile().mkdirs();
                    probe.at("settings " + f);
                    SafeFiles.store(w.settings, f, "Neo Forge");
                }
                w.written++;
            }
            unpack(zip, mode, w, probe);
            if (mode == Mode.REPLACE) {
                for (final Group g : w.groups) {
                    for (final File f : where(places, g)) {
                        keepOwn(ImportJournal.aside(f), f, g == Group.ADVENTURE_SAVES ? ADVENTURE : "", probe);
                    }
                }
            }
            w.journal.done(probe);
        } catch (final IOException | RuntimeException e) {
            w.journal.undo(probe);
            throw e;
        }
    }

    private static void unpack(final File zip, final Mode mode, final Work w, final Probe probe) throws IOException {
        try (ZipFile z = new ZipFile(zip)) {
            final java.util.Enumeration<? extends ZipEntry> all = z.entries();
            while (all.hasMoreElements()) {
                final ZipEntry e = all.nextElement();
                final File dest = w.files.get(e.getName());
                if (dest == null) {
                    continue;
                }
                // Otra vez: en Windows "Elfos.dck" y "elfos.dck" son el mismo.
                if (mode == Mode.ADD && ImportJournal.exists(dest)) {
                    w.kept++;
                    continue;
                }
                try (InputStream in = z.getInputStream(e)) {
                    write(in, dest);
                }
                w.written++;
                probe.at("written " + e.getName());
            }
        }
    }

    /** Al volver esta en el disco: lo que sustituye se borra fiandose de eso. */
    private static void write(final InputStream in, final File dest) throws IOException {
        dest.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(dest)) {
            copy(in, out);
            out.getFD().sync();
        }
    }

    /**
     * Lo que es de este equipo y no va en ninguna copia sigue donde estaba: la
     * configuracion de la Aventura y lo que el juego aparto por ilegible.
     */
    private static void keepOwn(final File old, final File now, final String prefix, final Probe probe)
            throws IOException {
        final File[] kids = ImportJournal.isFolder(old) ? old.listFiles() : null;
        if (kids == null) {
            return;
        }
        for (final File k : kids) {
            final File dest = new File(now, k.getName());
            if (ImportJournal.isFolder(k)) {
                keepOwn(k, dest, prefix + k.getName() + "/", probe);
            } else if ((setAside(k.getName()) || deviceOnly(prefix + k.getName())) && !ImportJournal.exists(dest)) {
                probe.at("own " + dest);
                try (InputStream in = new FileInputStream(k)) {
                    write(in, dest);
                }
            }
        }
    }

    /**
     * Donde va una entrada del zip, o {@code null} si no es de un grupo
     * conocido o se sale de su carpeta ("zip slip": {@code ../../algo}, ver
     * {@link #normal}). Sin seguir enlaces: si el jugador tiene su carpeta de
     * mazos enlazada a otro sitio, es ahi donde los quiere.
     */
    static File destination(final Places places, final String name) {
        final String n = normal(name);
        final Group g = groupOf(name);
        if (g == null || !wanted(n.substring(n.lastIndexOf('/') + 1)) || deviceOnly(n)) {
            return null;
        }
        final File base = g == Group.ADVENTURE_SAVES ? places.adventure : places.root;
        return new File(base, n.substring(n.indexOf('/') + 1)).getAbsoluteFile();
    }

    /** De que grupo es una entrada del zip, o {@code null} si de ninguno. */
    private static Group groupOf(final String name) {
        final String n = normal(name);
        if (n == null) {
            return null;
        }
        if (n.startsWith(ADVENTURE)) {
            return Group.ADVENTURE_SAVES;
        }
        for (final Group g : Group.values()) {
            for (final String p : g.paths) {
                if (p.endsWith("/") ? n.startsWith(DATA + p) : n.equals(DATA + p)) {
                    return g;
                }
            }
        }
        return null;
    }

    /**
     * El nombre de una entrada con "/", o {@code null} si es una ruta absoluta,
     * con letra de unidad o con algun ".." por el medio. Va ANTES de mirar el
     * grupo: "neo/avatars/../otra-cosa" empieza como uno y no lo es.
     */
    static String normal(final String name) {
        final String n = name.replace('\\', '/');
        for (final String part : n.split("/", -1)) {
            // Windows quita los puntos y los espacios del final: ".. " tambien sube.
            if (part.replace('.', ' ').trim().isEmpty()) {
                return null;
            }
        }
        // Solo al principio de la ruta: un Mac guarda con ":" la barra de una
        // carpeta que se llame "U/R", y esos mazos no se pueden perder.
        final String path = n.substring(n.indexOf('/') + 1);
        return drive(n) || drive(path) ? null : n;
    }

    private static boolean drive(final String path) {
        return path.length() > 1 && path.charAt(1) == ':' && Character.isLetter(path.charAt(0));
    }

    /**
     * Las claves de {@code neo.properties} que son de ESTE dispositivo y no
     * se traen de otro: la escala de un PC no le sirve a un movil. Todo lo
     * demas (la run de Ascenso, los desbloqueos, tus ajustes de partida) si.
     * La zona de ampliar de la mano de Android y su aviso tambien son del
     * aparato: en un plegable se pone en el centro de un lado y en un movil en
     * una esquina (decision 192 de Android, 01-10-2026). Y la orientacion de la
     * mesa (decision 193): un movil en vertical, una tablet en horizontal.
     */
    static final Set<String> DEVICE_KEYS = new HashSet<>(Arrays.asList(
            "uiScale", "fullscreen", "hoverZoom", "textZoom", "soundVolume", "musicVolume",
            "touchHand", "neo.adventure.process", "language", "handZoomCorner", "handZoomHint", "tableOrientation",
            "promptPosition", "promptCollapsed"));

    /**
     * Los ajustes se funden clave a clave: con ADD entran solo las que no
     * tienes; con REPLACE, todas. Las del dispositivo ({@link #DEVICE_KEYS})
     * no entran NUNCA: con ADD tambien, porque un movil que no tenia "language"
     * (usaba el del sistema) se quedaba con el idioma del PC (probado en el
     * emulador, 30-09-2026). Las de una partida (una run, un draft, una
     * temporada), todas o ninguna: {@link ImportBlocks}.
     */
    private static Properties mergeSettings(final Properties mine, final Properties theirs, final Mode mode,
                                            final ImportBlocks blocks) {
        final Properties merged = new Properties();
        merged.putAll(mine);
        for (final String k : theirs.stringPropertyNames()) {
            if (!DEVICE_KEYS.contains(k) && !ImportBlocks.owns(k)
                    && (mode == Mode.REPLACE || merged.getProperty(k) == null)) {
                merged.setProperty(k, theirs.getProperty(k));
            }
        }
        blocks.merge(merged);
        return merged;
    }

    /**
     * Los del zip. Por bytes, como los guarda NeoSettings (ISO-8859-1 con
     * escapes). Con un Reader UTF-8 "Evasion" con acento salia rota, tambien en
     * el nombre de la clave, y el draft o el torneo con ese nombre no se
     * encontraba (26-12-2026).
     */
    private static Properties settingsIn(final ZipFile z, final ZipEntry e) throws IOException {
        final Properties p = new Properties();
        p.load(new ByteArrayInputStream(read(z, e)));
        return p;
    }

    /** Un fichero pequenyo del zip, a la memoria. */
    static byte[] read(final ZipFile z, final ZipEntry e) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = z.getInputStream(e)) {
            copy(in, out);
        }
        return out.toByteArray();
    }

    /** Los del jugador, leidos como al arrancar: si falta el fichero, los de la copia. */
    private static Properties currentSettings(final File root) throws IOException {
        final File main = new File(root, Group.SETTINGS.paths.get(0));
        final File from = ImportJournal.exists(main) ? main : settingsBackup(root);
        if (!ImportJournal.exists(from)) {
            return new Properties();
        }
        try {
            return SafeFiles.load(from);
        } catch (final IOException e) {
            // Fundir sobre unos vacios perderia los suyos. El juego los recupera el solo
            // al abrir, y entonces se puede volver a importar.
            throw new Refused("unreadable: " + from);
        }
    }

    /** La copia que guarda NeoSettings al lado. */
    private static File settingsBackup(final File root) {
        return new File(root, Group.SETTINGS.paths.get(0) + ".bak");
    }

    private static void pruneBackups(final File dir, final int keep) {
        final File[] all = dir.listFiles((d, n) -> n.startsWith("antes-de-importar-") && n.endsWith(".zip"));
        if (all == null || all.length <= keep) {
            return;
        }
        Arrays.sort(all);
        for (int i = 0; i < all.length - keep; i++) {
            all[i].delete();
        }
    }

    private static void copy(final InputStream in, final OutputStream out) throws IOException {
        final byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
    }

    /** Los grupos que se ensenyan al importar, en orden. */
    public static List<Group> shownGroups() {
        return new ArrayList<>(Arrays.asList(Group.DECKS, Group.QUEST, Group.ADVENTURE_SAVES,
                Group.ACHIEVEMENTS, Group.PUZZLES, Group.TOURNAMENT, Group.LOOK, Group.ROGUE, Group.CUBES,
                Group.AI_PROFILES, Group.SETTINGS, Group.MUSIC));
    }
}
