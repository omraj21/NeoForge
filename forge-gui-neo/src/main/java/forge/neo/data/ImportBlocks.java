package forge.neo.data;

import java.io.File;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;

import forge.neo.ascent.AscentRun;

/**
 * Los ajustes que solo valen juntos: la run de Ascenso, su reto, cada draft,
 * sellado y torneo (que ademas son una carpeta de mazos) y cada temporada. Al
 * importar entran como estan en el zip, sin restos de los de antes, o no entra
 * ninguno. Clave a clave salian partidas que nadie habia jugado: la run de uno
 * con la vida de la del otro, o un draft con ocho rivales de dos mesas
 * (26-12-2026).
 *
 * <p>Una clase nueva de partida, o una clave nueva de una de estas, se anade
 * aqui; las de la run, en {@link AscentRun.Keys}.
 *
 * <p>Las campanyas de la Quest no son ajustes sino ficheros, y con Anadir les pasa
 * lo mismo: {@link #campaigns}.
 */
final class ImportBlocks {

    private static final String RUN = "ascent";
    private static final String CHALLENGE = "ascentChallenge.";
    private static final String DRAFT = "draft";
    private static final String TOURNAMENT = "tournament";
    private static final List<String> EVENTS = Arrays.asList(DRAFT, "sealed", TOURNAMENT);
    private static final String SEASON = "season.";
    private static final String SEASONS = "seasons";
    private static final String SEASONS_MADE = "seasons.made";

    private static final String CURRENT = "Current";

    /**
     * Por como acaban: los nombres llevan puntos, y un draft se puede llamar
     * "Liga 1.5.wins". La lista de temporadas y cual tenias a medias van solas.
     */
    private static final Pattern KEY = Pattern.compile("(?s)"
            + "((?:draft|sealed)\\..+)\\.(?:wins|losses|split|arena|pods|label|seats|season)"
            + "|(tournament\\..+)\\.(?:format|roundCount|pending|round\\.\\d+)"
            + "|(season\\..+)\\.(?:number|total|spec|product|seats|events|d\\d+\\.(?:power|you))"
            + "|seasons(?:\\.made)?|(?:draft|sealed|tournament)Current");

    private static final Pattern FOLDER = Pattern.compile("(?s)" + NeoBackup.DATA
            + "decks/((?:draft|sealed|tournament)/[^/]+)/.+");

    /** {@code ForgeConstants.QUEST_SAVE_DIR}, que esta en el motor: una campanya es su ".dat" de ahi. */
    private static final String SAVES = "quest/saves/";
    private static final String SAVE = ".dat";
    private static final String COPY = SAVE + ".bak";

    private final boolean add;
    private final boolean decks;
    private final Properties mine;
    private final Properties theirs;

    /** Los bloques que entran: "draft.Mi. liga", "season.s1"... */
    private final Set<String> in = new HashSet<>();
    /** Con Anadir, las carpetas ("draft/Mi. liga") y los ficheros de la run que no entran. */
    private final Set<String> skipped = new HashSet<>();
    /** Los drafts, sellados y torneos que ya tenia. Solo con Anadir. */
    private final Set<String> have = new HashSet<>();
    /** Con Anadir, los ficheros del zip de las campanyas que entran. */
    private final Set<String> whole = new HashSet<>();
    /** Con Anadir, los ficheros del jugador de otras que se llamaban como esas y borro. */
    private final List<File> leftovers = new ArrayList<>();

    /** Los ajustes, {@code null} los dos si el zip no los trae. {@code entries}: por su nombre con "/". */
    ImportBlocks(final File root, final NeoBackup.Mode mode, final ImportZip z, final Map<String, ZipEntry> entries,
                 final Properties mine, final Properties theirs) throws IOException {
        this.add = mode == NeoBackup.Mode.ADD;
        this.mine = mine;
        this.theirs = theirs;
        final Set<String> folders = new LinkedHashSet<>();
        boolean any = false;
        for (final String name : entries.keySet()) {
            any |= name.startsWith(NeoBackup.DATA + "decks/");
            if (folderOf(name) != null) {
                folders.add(folderOf(name));
            }
        }
        this.decks = any;
        if (add) {
            campaigns(root, entries.keySet());
        }
        final Set<String> theirEvents = events(root, z, entries, folders);
        if (theirs == null) {
            return;
        }
        if (!add) {
            for (final String k : theirs.stringPropertyNames()) {
                final String b = blockOf(k);
                // Un draft sin su carpeta son restos.
                if (covers(b) && !EVENTS.contains(b.split("\\.", 2)[0])) {
                    in.add(b);
                }
            }
            return;
        }
        final List<String> run = runFiles();
        if (runEnters(root, z, entries, run)) {
            in.add(RUN);
        } else {
            skipped.addAll(run);
        }
        final Set<String> blocks = new HashSet<>();
        for (final String k : mine.stringPropertyNames()) {
            blocks.add(blockOf(k));
        }
        if (!blocks.contains(CHALLENGE)) {
            in.add(CHALLENGE);
        }
        for (final String id : list(theirs, SEASONS)) {
            if (covers(SEASON + id) && theirs.getProperty(SEASON + id + ".spec") != null && !blocks.contains(SEASON + id)
                    && !list(mine, SEASONS).contains(id) && allNew(id, theirEvents)) {
                in.add(SEASON + id);
            }
        }
    }

    /** Un zip sin mazos no dice nada de los drafts, los torneos ni las temporadas: se quedan los suyos. */
    private boolean covers(final String block) {
        return block != null && (decks || block.equals(RUN) || block.equals(CHALLENGE));
    }

    /** Decide los drafts, los sellados y los torneos, y devuelve todos los del zip. */
    private Set<String> events(final File root, final ImportZip z, final Map<String, ZipEntry> entries,
                               final Set<String> folders) throws IOException {
        if (add && decks) {
            for (final String kind : EVENTS) {
                final File[] dirs = new File(root, "decks/" + kind).listFiles();
                for (final File f : dirs == null ? new File[0] : dirs) {
                    final File human = new File(f, "human.dck");
                    if (human.isFile()) {
                        have.add(event(kind + "/" + f.getName(), Files.readAllBytes(human.toPath())));
                    }
                }
            }
        }
        final Set<String> theirEvents = new HashSet<>();
        for (final String folder : folders) {
            final ZipEntry human = entries.get(NeoBackup.DATA + "decks/" + folder + "/human.dck");
            final String event = human == null ? null : event(folder, z.read(human));
            // Tambien por el nombre: con el suyo en otra carpeta, le cambiaria los resultados.
            if (add && (has(new File(root, "decks/" + folder)) || have.contains(event))) {
                skipped.add(folder);
            } else if (event != null) {
                in.add(event);
            }
            theirEvents.add(event);
        }
        return theirEvents;
    }

    /** Si ya tiene esa carpeta. Vacia no cuenta: es lo que queda de uno borrado. */
    private static boolean has(final File folder) {
        final String[] kids = folder.list();
        if (kids == null) {
            return ImportJournal.exists(folder);
        }
        for (final String k : kids) {
            if (NeoBackup.wanted(k)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Como se llama en las claves lo que hay en esa carpeta. Un torneo, como la
     * carpeta ("Torneo 1"): su {@code human.dck} se llama como el mazo que elegiste.
     */
    private static String event(final String folder, final byte[] human) {
        final int slash = folder.indexOf('/');
        final String kind = folder.substring(0, slash);
        final String name = kind.equals(TOURNAMENT) ? "" : deckName(new String(human, StandardCharsets.UTF_8));
        return kind + "." + (name.isEmpty() ? folder.substring(slash + 1) : name);
    }

    /** El "Name=" de un mazo, leido como lo lee el motor, que aqui no esta. */
    private static String deckName(final String deck) {
        String name = "";
        boolean metadata = false;
        for (final String raw : deck.split("[\r\n]+")) {
            final String line = raw.trim();
            if (line.startsWith("[") && line.endsWith("]")) {
                metadata = line.equals("[metadata]");
            } else if (metadata && !line.startsWith("#")) {
                final String[] kv = line.split("=", 2);
                if (kv[0].trim().equalsIgnoreCase("Name")) {
                    name = kv.length < 2 ? "" : kv[1].trim();
                }
            }
        }
        return name;
    }

    /**
     * Los ficheros de la run del zip, como los llama el motor: su mazo y, si
     * tenia un premio sin elegir, la copia de como estaba al ganarlo
     * ({@code AscentDecks.keepCopy}).
     */
    private List<String> runFiles() {
        final List<String> out = new ArrayList<>();
        final String name = theirs.getProperty("ascent.deck", "").replaceAll("[/:*?\"<>|]", "");
        if (!name.isEmpty()) {
            for (final String extension : new String[] {".dck", ".premio"}) {
                final String file = NeoBackup.normal(NeoBackup.DATA + "decks/ascenso/" + name + extension);
                if (file != null) {
                    out.add(file);
                }
            }
        }
        return out;
    }

    private boolean runEnters(final File root, final ImportZip z, final Map<String, ZipEntry> entries,
                              final List<String> files) throws IOException {
        // discard() deja "active=false": no tener claves no es lo mismo que no tener run.
        if (active(mine) || !active(theirs)) {
            return false;
        }
        for (final String f : files) {
            final File own = new File(root, f.substring(NeoBackup.DATA.length()));
            final ZipEntry e = entries.get(f);
            // Con otro mazo del mismo nombre, la run seguiria con el que no es.
            if (ImportJournal.exists(own) && (e == null || !own.isFile()
                    || !Arrays.equals(Files.readAllBytes(own.toPath()), z.read(e)))) {
                return false;
            }
        }
        return true;
    }

    private static boolean active(final Properties p) {
        return Boolean.parseBoolean(p.getProperty("ascent.active"));
    }

    /** Si cada draft de la temporada entra, o no esta en ningun lado: los borrados siguen en su lista. */
    private boolean allNew(final String season, final Set<String> theirEvents) {
        for (final String e : list(theirs, SEASON + season + ".events")) {
            final String draft = DRAFT + "." + e;
            if (!in.contains(draft) && (theirEvents.contains(draft) || have.contains(draft))) {
                return false;
            }
        }
        return true;
    }

    /** Con Anadir: si ese fichero es de algo que no entra. */
    boolean skips(final String entry) {
        return skipped.contains(entry) || skipped.contains(folderOf(entry));
    }

    /** Con Anadir: si es de una campanya que entra. Lo que haya con ese nombre es un resto de otra. */
    boolean enters(final String entry) {
        return whole.contains(entry);
    }

    /** Lo del jugador que hay que apartar para que una campanya no entre mezclada con otra. */
    List<File> leftovers() {
        return leftovers;
    }

    /**
     * Una campanya entra con todos sus ficheros o con ninguno: el juego recupera una
     * estropeada de su ".dat.bak", y con el de otra le daria al jugador la de otra
     * (26-12-2026). Va por el nombre y no por una lista de extensiones, que con la
     * siguiente se quedaria corta.
     */
    private void campaigns(final File root, final Set<String> entries) {
        final File saves = new File(root, SAVES);
        final String folder = NeoBackup.DATA + SAVES;
        final Set<String> files = new LinkedHashSet<>();
        for (final String e : entries) {
            // Las carpetas de dentro no son de ninguna: el motor no las mira.
            if (e.startsWith(folder) && e.indexOf('/', folder.length()) < 0) {
                files.add(e.substring(folder.length()));
            }
        }
        // En Windows, en macOS y en Android "ana.torneo" es de "Ana". Se nota en el zip
        // que se esta importando, que siempre esta.
        final boolean anyCase = new File(root, NeoBackup.PENDING.toUpperCase(Locale.ROOT)).exists();
        final Map<String, String> incoming = new TreeMap<>(
                anyCase ? String.CASE_INSENSITIVE_ORDER : Comparator.<String>naturalOrder());
        for (final String f : files) {
            if (f.endsWith(SAVE)) {
                final String name = f.substring(0, f.length() - SAVE.length());
                incoming.putIfAbsent(name, name);
            }
        }
        for (final String f : files) {
            final String name = campaignOf(f, saves, incoming);
            final String same = name == null ? null : incoming.get(name);
            // Si trae "Ana" y "ana", aqui serian la misma: entra la primera.
            if (name != null && (hasSave(saves, name)
                    || same != null && !same.equals(name) && files.contains(name + SAVE))) {
                skipped.add(folder + f);
            } else if (same != null) {
                whole.add(folder + f);
            }
        }
        final File[] mine = saves.listFiles();
        for (final File f : mine == null ? new File[0] : mine) {
            final String name = campaignOf(f.getName(), saves, incoming);
            // Lo que no va en la copia previa se queda: puede ser lo unico que hay de la suya.
            if (name != null && incoming.containsKey(name) && !hasSave(saves, name)
                    && !f.isDirectory() && NeoBackup.wanted(f.getName())) {
                leftovers.add(f);
            }
        }
    }

    /**
     * De que campanya es ese fichero, o {@code null}. Los nombres llevan puntos:
     * "Ana.B.torneo" es de "Ana.B" si la hay, en el zip o en el disco, y si no de "Ana".
     */
    private static String campaignOf(final String file, final File saves, final Map<String, String> incoming) {
        if (file.endsWith(COPY)) {
            return file.substring(0, file.length() - COPY.length());
        }
        for (int dot = file.lastIndexOf('.'); dot > 0; dot = file.lastIndexOf('.', dot - 1)) {
            final String name = file.substring(0, dot);
            if (incoming.containsKey(name) || hasSave(saves, name)) {
                return name;
            }
        }
        return null;
    }

    private static boolean hasSave(final File saves, final String campaign) {
        return ImportJournal.exists(new File(saves, campaign + SAVE));
    }

    /** Si esa clave es de un bloque, y no se funde suelta. */
    static boolean owns(final String key) {
        return blockOf(key) != null;
    }

    /** Pone en los ajustes del jugador los bloques que entran, enteros. Con Reemplazar no queda ninguno suyo. */
    void merge(final Properties out) {
        for (final String k : out.stringPropertyNames()) {
            if (add ? in.contains(blockOf(k)) : covers(blockOf(k))) {
                out.remove(k);
            }
        }
        for (final String k : theirs.stringPropertyNames()) {
            if (in.contains(blockOf(k))) {
                out.setProperty(k, theirs.getProperty(k));
            }
        }
        if (add && decks) {
            addSeasons(out);
            addCurrent(out);
        }
    }

    private void addSeasons(final Properties out) {
        for (final String id : list(theirs, SEASONS)) {
            if (in.contains(SEASON + id) && !list(out, SEASONS).contains(id)) {
                final String now = out.getProperty(SEASONS, "");
                out.setProperty(SEASONS, now.isEmpty() ? id : now + "," + id);
            }
        }
        final int made = number(theirs, SEASONS_MADE);
        if (made > number(out, SEASONS_MADE)) {
            out.setProperty(SEASONS_MADE, String.valueOf(made));
        }
        for (final String k : theirs.stringPropertyNames()) {
            final String b = blockOf(k);
            if (k.endsWith(".season") && in.contains(b)) {
                // Sin su temporada, un draft normal. Si es uno que borro de una suya, sigue en ella.
                final String season = SEASON + out.getProperty(k);
                if (out.getProperty(season + ".spec") == null
                        || !list(out, season + ".events").contains(b.substring(b.indexOf('.') + 1))) {
                    out.remove(k);
                }
            }
        }
    }

    /** Cual tenia a medias: la suya, y si no tenia, la del zip. A un torneo no se llega de otra forma. */
    private void addCurrent(final Properties out) {
        for (final String kind : EVENTS) {
            final String event = theirs.getProperty(kind + CURRENT);
            if (in.contains(kind + "." + event) && !have.contains(kind + "." + mine.getProperty(kind + CURRENT))) {
                out.setProperty(kind + CURRENT, event);
            }
        }
    }

    /** De que bloque es una clave, o {@code null} si va suelta. */
    private static String blockOf(final String key) {
        if (AscentRun.Keys.contains(key)) {
            return RUN;
        }
        if (key.startsWith(CHALLENGE)) {
            return CHALLENGE;
        }
        final Matcher m = KEY.matcher(key);
        if (!m.matches()) {
            return null;
        }
        for (int i = 1; i <= m.groupCount(); i++) {
            if (m.group(i) != null) {
                return m.group(i);
            }
        }
        return key;
    }

    /** La carpeta de un draft, un sellado o un torneo en la que esta una entrada del zip, o {@code null}. */
    private static String folderOf(final String entry) {
        final Matcher m = FOLDER.matcher(entry);
        return m.matches() ? m.group(1) : null;
    }

    /** Separados por comas; los nombres de draft, ademas, como en una direccion web. */
    private static List<String> list(final Properties p, final String key) {
        final List<String> out = new ArrayList<>();
        for (final String s : p.getProperty(key, "").split(",")) {
            if (!s.isEmpty()) {
                out.add(decode(s));
            }
        }
        return out;
    }

    private static String decode(final String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (final UnsupportedEncodingException | IllegalArgumentException e) {
            return s;
        }
    }

    private static int number(final Properties p, final String key) {
        try {
            return Integer.parseInt(p.getProperty(key, "0").trim());
        } catch (final NumberFormatException e) {
            return 0;
        }
    }
}
