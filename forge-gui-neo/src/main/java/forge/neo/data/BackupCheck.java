package forge.neo.data;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Exportar e importar tus datos ({@link NeoBackup}) sin ventana y sin tocar
 * los datos de verdad: todo en carpetas temporales. {@code run.cmd backupcheck}.
 *
 * <p>Lo que se comprueba es lo que haria dano si fallara: que al exportar no
 * falte nada ni sobre (registros, musica sin pedirla), que un zip no pueda
 * escribir fuera de la carpeta de datos, que "Anadir" no pise lo tuyo, que
 * "Reemplazar" deje el dispositivo como el zip pero con SU escala y SU volumen,
 * que antes de tocar nada quede la copia, y que un zip pendiente se borre
 * aunque falle (si no, se reintentaria en cada arranque).
 */
public final class BackupCheck {

    private BackupCheck() {
    }

    private static int passed;
    private static int failed;

    public static void run() {
        passed = 0;
        failed = 0;
        // -Dneo.backup.real=<zip>: exporta TUS datos de verdad (solo lee) y
        // dice que ha metido. Para ver tamanyos y cuentas reales.
        final String real = System.getProperty("neo.backup.real");
        if (real != null && !real.trim().isEmpty()) {
            try {
                final long t0 = System.nanoTime();
                final NeoBackup.Summary s = NeoBackup.export(DataPlaces.desktop(), new File(real), false,
                        forge.neo.NeoVersion.neoVersion(), DataPlaces.platform());
                System.out.printf(Locale.ROOT, "  datos reales: %s -> %s (%d KB, %.1f s)%n",
                        DataPlaces.desktop().root, real, new File(real).length() >> 10,
                        (System.nanoTime() - t0) / 1e9);
                System.out.println("  mazos " + s.decks + ", por grupo " + s.counts);
            } catch (final IOException e) {
                System.out.println("  [MAL]  exportar los datos reales: " + e);
            }
        }
        try {
            runChecks();
        } catch (final IOException | RuntimeException e) {
            check(false, "", "ha reventado: " + e);
            e.printStackTrace();
        }
        System.out.printf(Locale.ROOT, "%n  %d bien, %d mal%n", passed, failed);
        if (failed > 0) {
            throw new IllegalStateException(failed + " comprobacion(es) de exportar/importar han fallado");
        }
    }

    private static void runChecks() throws IOException {
        final File tmp = Files.createTempDirectory("neo-backupcheck").toFile();
        try {
            // --- El PC de origen ------------------------------------------
            final File a = new File(tmp, "pc");
            final NeoBackup.Places pa = new NeoBackup.Places(a, new File(a, "neo/adventure/Forge/adventure"));
            write(a, "decks/commander/Atraxa.dck", "[metadata]\nName=Atraxa\n[Commander]\n1 Atraxa, Grand Unifier|ONE|1 (F)\n");
            write(a, "decks/commander/Coleccion X/Zinnia.dck", "[metadata]\nName=Zinnia\n");
            write(a, "decks/constructed/Elfos.dck", "[metadata]\nName=Elfos\n");
            write(a, "quest/saves/Mi quest.dat", "quest");
            write(pa.adventure, "Shandalar/slot1.sav", "aventura");
            write(pa.adventure, "settings.json", "{\"fullscreen\":true}");
            write(a, "achievements/constructed.xml", "<a/>");
            write(a, "neo/sleeves/funda.png", "png");
            write(a, "neo/music/cancion.mp3", "musica");
            write(a, "neo/neo.log", "registro");
            write(a, "preferences/forge.preferences", "no-va");
            writeProps(a, "preferences/neo.properties",
                    "uiScale", "1.5", "ascent.active", "true", "aiProfile", "Reckless", "language", "en-US",
                    "playerName", "Ñandú 日本", "nota.Evasión", "sí");

            final File zip = new File(tmp, "NeoForge-datos.zip");
            final NeoBackup.Summary out = NeoBackup.export(pa, zip, false, "1.0.8", "windows");
            final NeoBackup.Summary in = NeoBackup.inspect(zip);
            check(in.valid, "el zip se reconoce como copia de Neo Forge", "el zip no se reconoce");
            check(in.decks == 3, "3 mazos, tambien el de la coleccion (" + in.decks + ")", "mazos: " + in.decks);
            check(in.count(NeoBackup.Group.ADVENTURE_SAVES) == 1 && in.count(NeoBackup.Group.QUEST) == 1,
                    "la partida de la Aventura y la de la Quest van dentro", "falta Quest o Aventura");
            check("1.0.8".equals(in.version) && "windows".equals(in.platform),
                    "el manifest dice version y plataforma", "manifest: " + in.version + "/" + in.platform);
            check(!names(zip).contains("data/neo/neo.log"), "los registros no van", "se ha colado un registro");
            check(!names(zip).contains("adventure/settings.json"),
                    "la configuracion de la Aventura de este dispositivo no va", "se ha colado adventure/settings.json");
            check(!names(zip).contains("data/preferences/forge.preferences"),
                    "las preferencias de Forge no van (llevan rutas de este equipo)", "se ha colado forge.preferences");
            check(!names(zip).contains("data/neo/music/cancion.mp3") && in.count(NeoBackup.Group.MUSIC) == 0,
                    "la musica no va si no se pide", "la musica se ha colado");
            check(names(zip).contains("data/decks/commander/Atraxa.dck")
                            && content(zip, "data/decks/commander/Atraxa.dck").contains("|ONE|1 (F)"),
                    "el mazo va tal cual: edicion, arte y foil dentro", "el mazo no va entero");
            final File zipMusic = new File(tmp, "con-musica.zip");
            NeoBackup.export(pa, zipMusic, true, "1.0.8", "windows");
            check(names(zipMusic).contains("data/neo/music/cancion.mp3"), "y va si se pide", "con musica no va");
            check(out.total() == in.total(), "lo exportado y lo leido cuadran", "no cuadran");

            // --- Un zip malicioso no escribe fuera ------------------------
            final NeoBackup.Places anyP = new NeoBackup.Places(new File(tmp, "x"), new File(tmp, "x/adv"));
            check(NeoBackup.destination(anyP, "data/../../evil.txt") == null
                            && NeoBackup.destination(anyP, "adventure/../../evil.txt") == null,
                    "un zip con ../ no puede escribir fuera de la carpeta", "ZIP SLIP: se escribe fuera");
            check(NeoBackup.destination(anyP, "data/secreto/x.txt") == null
                            && NeoBackup.destination(anyP, "otra/cosa.txt") == null,
                    "ni en carpetas que no son de ningun grupo", "acepta rutas de fuera de los grupos");

            // --- Android de destino: ANADIR --------------------------------
            final File b = new File(tmp, "android");
            final NeoBackup.Places pb = new NeoBackup.Places(b, new File(b, "adventure"));
            write(b, "decks/commander/Atraxa.dck", "[metadata]\nName=Atraxa\n# la mia\n");
            write(b, "decks/commander/Solo mio.dck", "[metadata]\nName=Solo mio\n");
            writeProps(b, "preferences/neo.properties", "uiScale", "0.8", "aiProfile", "Cautious",
                    "mio.Canción", "año 日本");
            NeoBackup.stage(b, zip, NeoBackup.Mode.ADD);
            check(NeoBackup.hasPending(b), "importar deja el zip preparado para el arranque", "no queda pendiente");
            NeoBackup.applyPending(pb);
            check(!NeoBackup.hasPending(b), "y al arrancar se aplica y se quita", "el pendiente sigue ahi");
            check(read(b, "decks/commander/Atraxa.dck").contains("# la mia"),
                    "Anadir no pisa tu mazo del mismo nombre", "Anadir ha pisado un mazo");
            check(new File(b, "decks/commander/Coleccion X/Zinnia.dck").isFile()
                            && new File(b, "decks/constructed/Elfos.dck").isFile(),
                    "y trae los que no tenias, con su coleccion", "no ha traido los mazos nuevos");
            check(new File(pb.adventure, "Shandalar/slot1.sav").isFile(),
                    "la Aventura del PC va a donde la lee Android", "la Aventura no ha llegado a su sitio");
            final Properties pAdd = readProps(b, "preferences/neo.properties");
            check(pAdd.getProperty("language") == null && pAdd.getProperty("uiScale").equals("0.8"),
                    "Anadir no mete el idioma ni la escala del otro dispositivo (el movil usaba el del sistema)",
                    "se ha colado el idioma o la escala: " + pAdd);
            check("Cautious".equals(pAdd.getProperty("aiProfile")) && "true".equals(pAdd.getProperty("ascent.active")),
                    "ajustes: se quedan los tuyos y entran los que no tenias (la run de Ascenso)",
                    "ajustes mal fundidos: " + pAdd);
            check("Ñandú 日本".equals(pAdd.getProperty("playerName")) && "sí".equals(pAdd.getProperty("nota.Evasión"))
                            && "año 日本".equals(pAdd.getProperty("mio.Canción")),
                    "los acentos y el japones llegan enteros, en el valor y en el nombre de la clave",
                    "acentos estropeados: " + pAdd);
            final Properties r1 = NeoBackup.takeResult(b);
            check(r1 != null && r1.getProperty("error") == null && new File(r1.getProperty("backup", "-")).isFile(),
                    "antes de tocar nada queda la copia de lo que habia (" + (r1 == null ? "?" : new File(r1.getProperty("backup", "-")).getName()) + ")",
                    "no hay copia previa o hubo error: " + r1);
            check(NeoBackup.takeResult(b) == null, "el resultado se ensenya una sola vez", "el resultado se repite");

            // --- REEMPLAZAR ------------------------------------------------
            NeoBackup.stage(b, zip, NeoBackup.Mode.REPLACE);
            NeoBackup.applyPending(pb);
            check(read(b, "decks/commander/Atraxa.dck").contains("(F)"),
                    "Reemplazar deja el mazo como en el zip", "Reemplazar no ha sustituido el mazo");
            check(!new File(b, "decks/commander/Solo mio.dck").exists(),
                    "y quita lo que no estaba en el zip", "Reemplazar ha dejado mazos de antes");
            final Properties pRep = readProps(b, "preferences/neo.properties");
            check("0.8".equals(pRep.getProperty("uiScale")) && "Reckless".equals(pRep.getProperty("aiProfile")),
                    "ajustes: los del zip, menos la escala de este dispositivo", "ajustes mal: " + pRep);
            check("Ñandú 日本".equals(pRep.getProperty("playerName")) && "sí".equals(pRep.getProperty("nota.Evasión"))
                            && "año 日本".equals(pRep.getProperty("mio.Canción")),
                    "y Reemplazar tampoco estropea los acentos", "acentos estropeados al reemplazar: " + pRep);
            final Properties r2 = NeoBackup.takeResult(b);
            check(r2 != null && "REPLACE".equals(r2.getProperty("mode")),
                    "y el resultado dice que fue Reemplazar", "resultado: " + r2);

            // --- Un zip que no es de Neo Forge ------------------------------
            final File bad = new File(tmp, "cualquiera.zip");
            try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(bad))) {
                z.putNextEntry(new ZipEntry("data/decks/commander/x.dck"));
                z.write("x".getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
            check(!NeoBackup.inspect(bad).valid, "un zip cualquiera no se acepta", "acepta un zip sin manifest");
            NeoBackup.stage(b, bad, NeoBackup.Mode.REPLACE);
            NeoBackup.applyPending(pb);
            final Properties r3 = NeoBackup.takeResult(b);
            check(!NeoBackup.hasPending(b) && r3 != null && r3.getProperty("error") != null
                            && new File(b, "decks/commander/Atraxa.dck").isFile(),
                    "y si llega al arranque, no toca nada, lo dice y no se reintenta",
                    "un zip malo ha hecho algo: " + r3);

            newFolders(tmp);
            realContents(tmp);
        } finally {
            delete(tmp);
        }
    }

    // ------------------------------------------------------------------

    /** Rogue Commander, los cubos y los perfiles de la IA no iban en la copia (26-12-2026). */
    private static void newFolders(final File tmp) throws IOException {
        final String[] files = {"rogue-commander/run.dat", "neo/cubes/abc.dck", "neo/ai/Mio.ai"};
        final File from = new File(tmp, "carpetas-pc");
        for (final String f : files) {
            write(from, f, "del PC: " + f);
        }
        final File zip = new File(tmp, "carpetas.zip");
        final NeoBackup.Summary s = NeoBackup.export(places(from), zip, false, "1.0.78", "windows");
        check(s.count(NeoBackup.Group.ROGUE) == 1 && s.count(NeoBackup.Group.CUBES) == 1
                        && s.count(NeoBackup.Group.AI_PROFILES) == 1
                        && NeoBackup.shownGroups().size() == NeoBackup.Group.values().length,
                "Rogue Commander, los cubos y los perfiles de la IA van en la copia, y se cuentan",
                "falta alguna de las tres carpetas: " + s.counts);
        for (final NeoBackup.Mode mode : NeoBackup.Mode.values()) {
            final File to = new File(tmp, "carpetas-" + mode);
            write(to, "neo/cubes/otro.dck", "mio");
            importar(to, zip, mode);
            check(tree(from, "rogue-commander", "neo/cubes/abc.dck", "neo/ai")
                            .equals(tree(to, "rogue-commander", "neo/cubes/abc.dck", "neo/ai"))
                            && new File(to, "neo/cubes/otro.dck").exists() == (mode == NeoBackup.Mode.ADD),
                    mode + ": las tres llegan enteras", mode + ": falta algo: " + tree(to));
        }

        // Una copia de una version anterior: ni las trae ni las nombra.
        final File old = zip(new File(tmp, "antigua.zip"),
                "data/decks/commander/Viejo.dck", "[metadata]\nName=Viejo\n",
                "data/decks/draft/Mi liga/human.dck", "[metadata]\nName=Mi. liga\n",
                "data/quest/saves/Q.dat", "q\n",
                "adventure/Shandalar/slot1.sav", "s\n",
                "data/preferences/neo.properties", "#x\nuiScale=1.5\naiProfile=Reckless\n",
                NeoBackup.MANIFEST, OLD_MANIFEST);
        for (final NeoBackup.Mode mode : NeoBackup.Mode.values()) {
            final File to = new File(tmp, "antigua-" + mode);
            for (final String f : files) {
                write(to, f, "mio: " + f);
            }
            final Map<String, String> mine = tree(to, "rogue-commander", "neo/cubes", "neo/ai");
            final Properties r = importar(to, old, mode);
            check(r.getProperty("error") == null
                            && read(to, "decks/commander/Viejo.dck").equals("[metadata]\nName=Viejo\n")
                            && read(to, "decks/draft/Mi liga/human.dck").equals("[metadata]\nName=Mi. liga\n")
                            && read(to, "quest/saves/Q.dat").equals("q\n")
                            && read(to, "adventure/Shandalar/slot1.sav").equals("s\n")
                            && "Reckless".equals(readProps(to, "preferences/neo.properties").getProperty("aiProfile")),
                    mode + ": una copia de una version anterior se importa entera",
                    mode + ": la copia antigua no entra: " + r + " " + tree(to));
            check(mine.equals(tree(to, "rogue-commander", "neo/cubes", "neo/ai")),
                    mode + ": y las tres carpetas que no trae se quedan como estaban",
                    mode + ": una copia antigua ha tocado carpetas que no trae: " + tree(to));
        }
    }

    /** El de verdad, exportado con la version anterior a los grupos nuevos (26-12-2026). */
    private static final String OLD_MANIFEST = "#Neo Forge\n#Sat Dec 26 19:50:00 UTC 2026\n"
            + "date=2026-12-26 19\\:50\ndecks=2\nformat=1\ngroup.ACHIEVEMENTS=0\ngroup.ADVENTURE_SAVES=1\n"
            + "group.DECKS=2\ngroup.LOOK=0\ngroup.PUZZLES=0\ngroup.QUEST=1\ngroup.SETTINGS=1\n"
            + "group.TOURNAMENT=0\nplatform=linux\nversion=1.0.77\n";

    /** Lo que se vacia lo decide lo que trae el zip, no lo que dice su manifest (26-12-2026). */
    private static void realContents(final File tmp) throws IOException {
        final File to = new File(tmp, "contenido");
        write(to, "decks/commander/Mio.dck", "mio");
        write(to, "quest/saves/Mia.dat", "mia");
        write(to, "adventure/Shandalar/slot1.sav", "mia");
        write(to, "neo/avatars/yo.png", "mio");
        write(to, "neo/music/mia.mp3", "mia");
        writeProps(to, "preferences/neo.properties", "uiScale", "0.8", "mio", "1");
        final File zip = zip(new File(tmp, "contenido.zip"),
                "data/decks/commander/Nuevo.dck", "nuevo",
                "data/quest/Thumbs.db", "basura",
                "data/neo/avatars/../import-en-curso", "fuera de su carpeta",
                "data/neo/music/nueva.mp3", "nueva",
                "data\\preferences\\neo.properties", "uiScale=1.5\nnuevo=1\n",
                NeoBackup.MANIFEST, "format=1\ngroup.DECKS=1\ngroup.QUEST=4\ngroup.ADVENTURE_SAVES=2\ngroup.LOOK=0\n");
        final Map<String, String> mine = tree(to, "quest", "adventure", "neo/avatars");
        final Properties r = importar(to, zip, NeoBackup.Mode.REPLACE);
        check(mine.equals(tree(to, "quest", "adventure", "neo/avatars")),
                "Reemplazar no vacia una carpeta de la que el zip no trae nada, aunque el manifest la nombre",
                "Reemplazar ha vaciado carpetas que el zip no trae: " + tree(to, "quest", "adventure", "neo/avatars"));
        check(tree(to, "decks").keySet().toString().equals("[decks/, decks/commander/, decks/commander/Nuevo.dck]")
                        && tree(to, "neo/music").keySet().toString().equals("[neo/music/, neo/music/nueva.mp3]")
                        && names(new File(r.getProperty("backup"))).contains("data/neo/music/mia.mp3"),
                "las que si trae quedan como en el zip, y lo que habia esta en la copia aunque el manifest las calle",
                "no ha quedado como en el zip: " + r + " " + tree(to));
        final Properties p = readProps(to, "preferences/neo.properties");
        check("0.8".equals(p.getProperty("uiScale")) && "1".equals(p.getProperty("mio"))
                        && "1".equals(p.getProperty("nuevo")),
                "unos ajustes con la ruta al estilo de Windows se funden igual", "ajustes sin fundir: " + p);

        final NeoBackup.Places x = places(new File(tmp, "x"));
        final StringBuilder in = new StringBuilder();
        for (final String bad : new String[] {
                "data/neo/avatars/../import-en-curso", "data/decks/./a.dck", "data/decks//a.dck",
                "data/decks/.. /a.dck", "data/decks/... /a.dck", "data\\decks\\..\\..\\a.dck", "/data/decks/a.dck",
                "\\\\pc\\data\\decks\\a.dck", "C:/data/decks/a.dck", "C:\\data\\decks\\a.dck",
                "adventure/C:/a.sav", "adventure/C:a.sav", "adventure//a.sav", "data/decks/", "adventure/"}) {
            if (NeoBackup.destination(x, bad) != null) {
                in.append(" [").append(bad).append(']');
            }
        }
        check(in.length() == 0 && !new File(to, "neo/import-en-curso").exists(),
                "ninguna ruta con .., absoluta o con letra de unidad pasa por buena", "aceptadas:" + in);
        // Un Mac guarda con ":" la barra de una carpeta llamada "U/R".
        check(new File(x.root, "decks/U:R/a.dck").getAbsoluteFile()
                        .equals(NeoBackup.destination(x, "data/decks/U:R/a.dck").getAbsoluteFile())
                        && new File(x.root, "decks/v1..2/a.dck").getAbsoluteFile()
                        .equals(NeoBackup.destination(x, "data\\decks\\v1..2\\a.dck").getAbsoluteFile()),
                "y una carpeta con dos puntos en el nombre si", "ha rechazado una carpeta buena");
    }

    // ------------------------------------------------------------------

    /** La Aventura dentro de la carpeta de datos, como en la version portable. */
    private static NeoBackup.Places places(final File root) {
        return new NeoBackup.Places(root, new File(root, "adventure"));
    }

    /** Lo que hace el juego: preparar el zip, cerrarse, y aplicarlo al volver a abrirse. */
    private static Properties importar(final File root, final File zip, final NeoBackup.Mode mode) throws IOException {
        NeoBackup.stage(root, zip, mode);
        NeoBackup.applyPending(places(root));
        return NeoBackup.takeResult(root);
    }

    /** Un zip hecho a mano: nombre, contenido, nombre, contenido... */
    private static File zip(final File zip, final String... kv) throws IOException {
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(zip))) {
            for (int i = 0; i + 1 < kv.length; i += 2) {
                z.putNextEntry(new ZipEntry(kv[i]));
                z.write(kv[i + 1].getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return zip;
    }

    /**
     * Todo lo que hay en esas carpetas (o en {@code root} entero), byte a byte:
     * ruta y contenido. Las carpetas tambien cuentan, acabadas en "/".
     */
    private static Map<String, String> tree(final File root, final String... only) throws IOException {
        final Map<String, String> out = new TreeMap<>();
        if (only.length == 0) {
            tree(root, "", out);
        }
        for (final String o : only) {
            tree(new File(root, o), o, out);
        }
        return out;
    }

    private static void tree(final File f, final String name, final Map<String, String> out) throws IOException {
        if (f.isFile()) {
            out.put(name, new String(Files.readAllBytes(f.toPath()), StandardCharsets.ISO_8859_1));
        } else if (f.isDirectory()) {
            out.put(name + "/", "");
            for (final String kid : f.list()) {
                tree(new File(f, kid), name.isEmpty() ? kid : name + "/" + kid, out);
            }
        }
    }

    private static java.util.Set<String> names(final File zip) throws IOException {
        final java.util.Set<String> out = new java.util.HashSet<>();
        try (ZipFile z = new ZipFile(zip)) {
            z.stream().forEach(e -> out.add(e.getName()));
        }
        return out;
    }

    private static String content(final File zip, final String name) throws IOException {
        try (ZipFile z = new ZipFile(zip)) {
            return new String(z.getInputStream(z.getEntry(name)).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void write(final File root, final String rel, final String text) throws IOException {
        final File f = new File(root, rel);
        f.getParentFile().mkdirs();
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(text);
        }
    }

    /** Como {@code NeoSettings}: por bytes, no por letras. Con un Reader UTF-8 no se veia que se estropeaban los acentos. */
    private static void writeProps(final File root, final String rel, final String... kv) throws IOException {
        final Properties p = new Properties();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            p.setProperty(kv[i], kv[i + 1]);
        }
        final File f = new File(root, rel);
        f.getParentFile().mkdirs();
        try (OutputStream out = new FileOutputStream(f)) {
            p.store(out, null);
        }
    }

    private static String read(final File root, final String rel) throws IOException {
        return new String(Files.readAllBytes(new File(root, rel).toPath()), StandardCharsets.UTF_8);
    }

    private static Properties readProps(final File root, final String rel) throws IOException {
        final Properties p = new Properties();
        try (InputStream in = new FileInputStream(new File(root, rel))) {
            p.load(in);
        }
        return p;
    }

    private static void delete(final File f) {
        final File[] kids = f.listFiles();
        if (kids != null) {
            for (final File k : kids) {
                delete(k);
            }
        }
        f.delete();
    }

    private static void check(final boolean ok, final String good, final String bad) {
        if (ok) {
            passed++;
            System.out.println("  [ok]   " + good);
        } else {
            failed++;
            System.out.println("  [MAL]  " + bad);
        }
    }
}
