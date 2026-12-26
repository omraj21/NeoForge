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
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import forge.neo.ascent.AscentRun;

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
            failures(tmp);
            leftHalfway(tmp);
            everyStep(new File(tmp, "pasos"), "", incoming(new File(tmp, "pasos.zip")));
            unfinishedUndo(tmp);
            refusals(tmp);
            ownFiles(tmp);
            links(tmp);
            oddNames(tmp);
            runs(tmp);
            events(tmp);
            seasons(tmp);
            withoutDecks(tmp);
            campaigns(tmp);
            limits(tmp);
            damaged(tmp);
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
    // Deshacer (26-12-2026)

    /** Un jugador con algo en cada sitio, para comparar antes y despues. {@code more}: otros ficheros, y lo que llevan. */
    private static File player(final File root, final String... more) throws IOException {
        write(root, "decks/commander/Mio.dck", "mio");
        write(root, "decks/commander/Los dos.dck", "el mio");
        write(root, "decks/X.broken-heart.dck", "un mazo como otro");
        new File(root, "decks/Vacia").mkdir();
        write(root, "quest/saves/Mia.dat", "mia");
        write(root, "quest/saves/Rota.dat.broken-20261226-101112-131", "rota");
        write(root, "adventure/Shandalar/slot1.sav", "mi aventura");
        write(root, "adventure/settings.json", "{\"mia\":true}");
        write(root, "neo/avatars/yo.png", "yo");
        write(root, "preferences/forge.preferences", "del motor");
        writeProps(root, SETTINGS, "uiScale", "0.8", "aiProfile", "Cautious", "playerName", "Ñandú 日本");
        writeProps(root, SETTINGS + ".bak", "aiProfile", "El de antes");
        for (int i = 0; i + 1 < more.length; i += 2) {
            write(root, more[i], more[i + 1]);
        }
        return root;
    }

    private static final String SETTINGS = "preferences/neo.properties";

    /** Un zip que le cambia algo en cada sitio. Los cubos no los tenia. */
    private static File incoming(final File zip) throws IOException {
        return zip(zip,
                "data/decks/commander/Los dos.dck", "el del zip",
                "data/decks/Coleccion/Nuevo.dck", "nuevo",
                "data/quest/saves/Suya.dat", "suya",
                "adventure/Otro/slot2.sav", "su aventura",
                "data/neo/cubes/cubo.dck", "cubo",
                "data/preferences/neo.properties", "uiScale=1.5\naiProfile=Reckless\nnuevo=1\n",
                NeoBackup.MANIFEST, "format=1\n");
    }

    /** Todo menos las copias previas y el resultado: asi se ve tambien si queda algo de la importacion. */
    private static Map<String, String> data(final File root) throws IOException {
        final Map<String, String> out = tree(root);
        out.keySet().removeIf(k -> k.startsWith("neo/backups") || k.equals(NeoBackup.RESULT));
        return out;
    }

    /** Lo mismo sin la fecha que pone Properties: para comparar dos importaciones. */
    private static Map<String, String> undated(final File root) throws IOException {
        final Map<String, String> out = data(root);
        out.replaceAll((k, v) -> k.startsWith(SETTINGS) ? v.replaceAll("(?m)^#.*\\R", "") : v);
        return out;
    }

    /**
     * Para en el paso numero {@code nth} de los que empiezan por {@code prefix}: con un
     * fallo, o con un corte, que es un Error porque nadie lo recoge para deshacer nada.
     */
    private static final class Stop extends NeoBackup.Probe {
        private final String prefix;
        private final boolean cut;
        private int left;
        /** Donde ha parado, o {@code null} si no ha llegado. */
        private String step;
        /** Si para entonces ya se habia apuntado que acabo bien. */
        private boolean done;

        Stop(final String prefix, final int nth, final boolean cut) {
            this.prefix = prefix;
            this.left = nth;
            this.cut = cut;
        }

        @Override
        void at(final String now) throws IOException {
            if (step == null && now.startsWith(prefix) && --left == 0) {
                step = now;
                if (cut) {
                    throw new Error("corte de prueba en " + now);
                }
                throw new IOException("fallo de prueba en " + now);
            }
            done |= step == null && now.equals("done");
        }
    }

    /** Un arranque que se corta: no llega a escribir el resultado. */
    private static void cutAt(final File root, final Stop stop) {
        NeoBackup.applyPending(places(root), stop);
        if (!stop.done) {
            new File(root, NeoBackup.RESULT).delete();
        }
    }

    private static void failures(final File tmp) throws IOException {
        final File zip = incoming(new File(tmp, "fallos.zip"));
        final Object[][] cases = {
            {NeoBackup.Mode.REPLACE, "written ", 1, "tras escribir el primer fichero"},
            {NeoBackup.Mode.ADD, "written ", 1, "tras escribir el primer fichero"},
            {NeoBackup.Mode.REPLACE, "aside ", 1, "antes de apartar la primera carpeta"},
            {NeoBackup.Mode.REPLACE, "aside ", 2, "antes de apartar la segunda"},
            {NeoBackup.Mode.REPLACE, "written data/neo/cubes/", 1, "con una carpeta que antes no existia"},
        };
        for (int i = 0; i < cases.length; i++) {
            final NeoBackup.Mode mode = (NeoBackup.Mode) cases[i][0];
            final File root = player(new File(tmp, "fallo-" + i));
            final Map<String, String> before = data(root);
            NeoBackup.stage(root, zip, mode);
            final Stop stop = new Stop((String) cases[i][1], (Integer) cases[i][2], false);
            NeoBackup.applyPending(places(root), stop);
            final Properties r = NeoBackup.takeResult(root);
            check(stop.step != null && before.equals(data(root)) && r.getProperty("error") != null
                            && r.getProperty("partial") == null && new File(r.getProperty("backup")).isFile(),
                    mode + ": un fallo " + cases[i][3] + " lo deja todo como estaba, byte a byte",
                    mode + ": un fallo " + cases[i][3] + " deja otra cosa: " + r + " " + data(root));
        }
    }

    /** Lo que deja un corte, hecho a mano: lo de la derecha es lo que lee el siguiente arranque. */
    private static void leftHalfway(final File tmp) throws IOException {
        final File zip = incoming(new File(tmp, "cortes.zip"));
        for (final String how : new String[] {"con el zip todavia", "con una carpeta ya devuelta", "sin el zip"}) {
            final File root = player(new File(tmp, "corte-" + how.hashCode()));
            final Map<String, String> before = data(root);
            if (!how.equals("sin el zip")) {
                NeoBackup.stage(root, zip, NeoBackup.Mode.REPLACE);
            }
            aside(root, "decks");
            aside(root, SETTINGS);
            write(root, "decks/Coleccion/Nuevo.dck", "a medi");
            write(root, "neo/cubes/cubo.dck", "cubo");
            write(root, "neo/avatars/suyo.png", "nuevo");
            final String[] items = {"file", "neo/avatars/suyo.png", "existed", SETTINGS, "existed", "decks",
                "existed", "quest", "absent", "neo/cubes", "folder", "neo/cubes"};
            journal(root, "started", items);
            if (how.equals("con una carpeta ya devuelta")) {
                delete(new File(root, "decks"));
                new File(root, "decks" + ImportJournal.ASIDE).renameTo(new File(root, "decks"));
            }
            final boolean pending = NeoBackup.hasPending(root);
            final Properties halfway = NeoBackup.takeResult(root);
            NeoBackup.applyPending(places(root));
            final Properties r = NeoBackup.takeResult(root);
            check(pending && before.equals(data(root)) && !NeoBackup.hasPending(root)
                            && r.getProperty("error") != null && r.getProperty("partial") == null,
                    "un corte a la mitad, " + how + ": al abrir se deshace, y no se vuelve a importar",
                    "un corte a la mitad, " + how + ", no se deshace: " + r + " " + data(root));
            check(halfway != null && halfway.getProperty("error") != null && "true".equals(halfway.getProperty("partial"))
                            && new File(root, "neo/backups").getAbsolutePath().equals(halfway.getProperty("backup")),
                    "y mientras no se deshace el resultado es a medias, aunque no haya fichero de resultado",
                    "no avisa de que esta a medias: " + halfway);
            journal(root, "started", items);
            NeoBackup.applyPending(places(root));
            NeoBackup.takeResult(root);
            check(before.equals(data(root)), "y deshacerlo otra vez no cambia nada",
                    "deshacer dos veces cambia algo: " + data(root));
        }

        // Acabo bien y solo faltaba limpiar.
        final File root = player(new File(tmp, "corte-limpiando"));
        final Map<String, String> after = data(root);
        after.put("decks/commander/Los dos.dck", "el del zip");
        after.keySet().removeAll(java.util.Arrays.asList("decks/commander/Mio.dck", "decks/X.broken-heart.dck", "decks/Vacia/"));
        NeoBackup.stage(root, zip, NeoBackup.Mode.REPLACE);
        aside(root, "decks");
        aside(root, "quest");
        write(root, "decks/commander/Los dos.dck", "el del zip");
        write(root, "quest/saves/Mia.dat", "mia");
        write(root, "quest/saves/Rota.dat.broken-20261226-101112-131", "rota");
        journal(root, "done", "existed", "decks", "existed", "quest", "existed", SETTINGS, "absent", "neo/avatars");
        NeoBackup.applyPending(places(root));
        check(after.equals(data(root)) && NeoBackup.takeResult(root) == null,
                "un corte limpiando: al abrir se acaba de limpiar, y lo importado se queda",
                "un corte limpiando acaba mal: " + data(root));

        // Un USB que hoy tiene otra letra, o esta en otro sistema.
        final File usb = player(new File(tmp, "usb"));
        final Map<String, String> before = data(usb);
        aside(usb, "decks");
        write(usb, "decks/commander/Los dos.dck", "el del zip");
        write(usb, "neo/avatars/suyo.png", "nuevo");
        write(usb, ImportJournal.FILE, "started\nroot E:\\NeoForge\\datos\\\nzip 1 1\n"
                + "file E:\\NeoForge\\datos\\neo\\avatars\\suyo.png\nexisted E:\\NeoForge\\datos\\decks\nend\n");
        NeoBackup.applyPending(places(usb));
        check(before.equals(data(usb)) && NeoBackup.takeResult(usb).getProperty("partial") == null,
                "y si la carpeta de datos ha cambiado de sitio, se deshace igual",
                "con la carpeta en otro sitio no se deshace: " + data(usb));

        // Un diario que no se entiende. No deberia pasar: se escribe de una vez.
        final File odd = player(new File(tmp, "ilegible"));
        final String path = odd.getAbsolutePath() + File.separator;
        final StringBuilder bad = new StringBuilder();
        for (final String text : new String[] {"", "started\n", "a medias\nroot " + path + "\nzip 1 1\nend\n",
            "started\nroot " + path + "\nzip 1 1\nexisted " + path + "neo/avatars\nabsent " + path + "dec",
            "started\nroot " + path + "\nzip 1 1\notra " + path + "decks\nend\n",
            "started\nroot E:\\datos\\\nzip 1 1\nabsent " + path + "decks\nend\n"}) {
            NeoBackup.stage(odd, zip, NeoBackup.Mode.REPLACE);
            // Un grupo que este zip no trae: si no, lo pararia lo apartado y no el diario.
            aside(odd, "neo/avatars");
            write(odd, ImportJournal.FILE, text);
            final Map<String, String> now = data(odd);
            NeoBackup.applyPending(places(odd));
            final Properties r = NeoBackup.takeResult(odd);
            if (!now.equals(data(odd)) || r == null || r.getProperty("error") == null || r.getProperty("partial") == null) {
                bad.append(" [").append(text).append("] ").append(r);
            }
            new File(odd, "neo/avatars" + ImportJournal.ASIDE).renameTo(new File(odd, "neo/avatars"));
        }
        check(bad.length() == 0, "con un diario ilegible no se toca nada, no se importa y se avisa",
                "ha hecho algo con un diario ilegible:" + bad);
    }

    /**
     * Un fallo o un corte en CADA paso, y no solo en los que se nos ocurren.
     *
     * @param folder donde poner al jugador, una vez por paso
     * @param more   lo que tiene, ademas de lo de {@link #player}
     */
    private static void everyStep(final File folder, final String what, final File zip, final String... more)
            throws IOException {
        for (final NeoBackup.Mode mode : NeoBackup.Mode.values()) {
            final File whole = player(new File(folder.getPath() + "-entera-" + mode), more);
            importar(whole, zip, mode);
            final Map<String, String> imported = undated(whole);
            for (final boolean cut : new boolean[] {false, true}) {
                final StringBuilder bad = new StringBuilder();
                int n = cut ? 1 : 0; // el primero es antes de tocar nada: no hay corte que valga
                Stop stop;
                do {
                    final File root = player(folder, more);
                    final Map<String, String> before = data(root);
                    NeoBackup.stage(root, zip, mode);
                    stop = new Stop("", ++n, cut);
                    if (cut) {
                        cutAt(root, stop);
                    } else {
                        NeoBackup.applyPending(places(root), stop);
                    }
                    if (cut || stop.done) {
                        NeoBackup.applyPending(places(root));
                    }
                    final Properties r = NeoBackup.takeResult(root);
                    if (r == null || r.getProperty("partial") != null || (r.getProperty("error") == null) != stop.done
                            || !(stop.done ? imported.equals(undated(root)) : before.equals(data(root)))) {
                        bad.append(" [").append(stop.step).append("] ").append(r);
                    }
                    delete(root);
                } while (stop.step != null);
                check(bad.length() == 0 && n > 12,
                        mode + what + ": " + (cut ? "un corte" : "un fallo") + " en cualquiera de sus " + (n - 1)
                                + " pasos deja lo de antes entero o lo importado entero",
                        mode + what + ": " + (cut ? "un corte" : "un fallo") + " deja datos a medias en" + bad);

                // El arranque que deshace, y que tambien falla o se corta en cada paso.
                bad.setLength(0);
                n = 0;
                do {
                    final File root = player(folder, more);
                    final Map<String, String> before = data(root);
                    NeoBackup.stage(root, zip, mode);
                    cutAt(root, new Stop("done", 1, true));
                    stop = new Stop("", ++n, cut);
                    NeoBackup.applyPending(places(root), stop);
                    final Properties r = NeoBackup.takeResult(root);
                    NeoBackup.applyPending(places(root));
                    if (stop.step != null && r.getProperty("partial") == null || NeoBackup.hasPending(root)
                            || !before.equals(data(root))) {
                        bad.append(" [").append(stop.step).append("] ").append(r);
                    }
                    delete(root);
                } while (stop.step != null);
                check(bad.length() == 0 && n > 6,
                        mode + what + ": y si " + (cut ? "se corta" : "falla") + " tambien al deshacer, en cualquiera de sus "
                                + (n - 1) + " pasos, lo acaba el siguiente arranque",
                        mode + what + ": deshacer no se puede repetir en" + bad);
            }
        }
    }

    private static void unfinishedUndo(final File tmp) throws IOException {
        final File zip = incoming(new File(tmp, "sin-acabar.zip"));
        final File root = player(new File(tmp, "sin-acabar"));
        final Map<String, String> before = data(root);
        NeoBackup.stage(root, zip, NeoBackup.Mode.REPLACE);
        NeoBackup.applyPending(places(root), new NeoBackup.Probe() {
            @Override
            void at(final String step) throws IOException {
                if (step.equals("done") || step.equals("back " + new File(root, "decks").getAbsolutePath())) {
                    throw new IOException("fallo de prueba en " + step);
                }
            }
        });
        final Properties r = NeoBackup.takeResult(root);
        check("true".equals(r.getProperty("partial")) && new File(r.getProperty("backup")).isFile()
                        && "mio".equals(read(root, "decks" + ImportJournal.ASIDE + "/commander/Mio.dck")),
                "si algo no vuelve a su sitio se avisa, con la copia previa, y lo apartado sigue ahi",
                "un deshacer a medias no avisa: " + r + " " + data(root));
        // El jugador no hace caso y sigue jugando con lo que si habia vuelto.
        write(root, "quest/saves/Mia.dat", "mia, un dia despues");
        write(root, "neo/cubes/cubo.dck", "otro cubo");
        before.put("quest/saves/Mia.dat", "mia, un dia despues");
        before.put("neo/cubes/", "");
        before.put("neo/cubes/cubo.dck", "otro cubo");
        NeoBackup.applyPending(places(root));
        check(before.equals(data(root)), "al volver a abrir vuelve el resto, sin tocar lo jugado mientras tanto",
                "acabar de deshacer ha tocado lo que ya estaba en su sitio: " + data(root));

        // En una carpeta de red, escribir puede dar error y haberse escrito.
        final File whole = player(new File(tmp, "en-red-sin-error"));
        importar(whole, zip, NeoBackup.Mode.REPLACE);
        final File net = player(new File(tmp, "en-red"));
        NeoBackup.stage(net, zip, NeoBackup.Mode.REPLACE);
        NeoBackup.applyPending(places(net), new NeoBackup.Probe() {
            @Override
            void at(final String step) throws IOException {
                if (step.equals("done")) {
                    write(net, ImportJournal.FILE, read(net, ImportJournal.FILE).replaceFirst("started", "done"));
                    throw new IOException("fallo de prueba en " + step);
                }
                if (step.startsWith("back ")) {
                    throw new Error("corte de prueba en " + step);
                }
            }
        });
        NeoBackup.applyPending(places(net));
        check(undated(whole).equals(undated(net)) && NeoBackup.takeResult(net).getProperty("error") == null,
                "si se ha apuntado que acabo bien ya no se deshace, aunque apuntarlo haya dado error",
                "se deshace algo que ya estaba apuntado como acabado: " + data(net));

        // Importo bien, no se pudo limpiar, y el jugador prepara otro zip.
        final File other = zip(new File(tmp, "otro.zip"), "data/decks/Otro.dck", "otro", NeoBackup.MANIFEST, "format=1\n");
        for (final boolean locked : new boolean[] {true, false}) {
            final File d = player(new File(tmp, "sin-limpiar-" + locked));
            final File old = new File(d, "decks" + ImportJournal.ASIDE);
            NeoBackup.stage(d, zip, NeoBackup.Mode.REPLACE);
            NeoBackup.applyPending(places(d), new Stop("delete " + old.getAbsolutePath(), 1, false));
            final Properties first = NeoBackup.takeResult(d);
            NeoBackup.stage(d, other, NeoBackup.Mode.ADD);
            NeoBackup.applyPending(places(d), new Stop(locked ? "delete " + old.getAbsolutePath() : "nunca", 1, false));
            final Properties second = NeoBackup.takeResult(d);
            check(first.getProperty("error") == null && old.exists() == locked && !new File(d, NeoBackup.PENDING).exists()
                            && (second.getProperty("error") == null) == !locked && second.getProperty("partial") == null
                            && new File(d, "decks/Otro.dck").exists() == !locked
                            && "el del zip".equals(read(d, "decks/commander/Los dos.dck")),
                    locked ? "con restos de otra importacion que no se dejan borrar, no se importa encima"
                            : "y si ya se dejan, se limpian y se importa el zip nuevo",
                    "restos de otra importacion (" + locked + "): " + first + " " + second + " " + data(d));
        }
    }

    private static void refusals(final File tmp) throws IOException {
        final String[] settings = {SETTINGS, SETTINGS + ".bak"};
        final File zip = incoming(new File(tmp, "no.zip"));
        for (final NeoBackup.Mode mode : NeoBackup.Mode.values()) {
            for (final String f : new String[] {"decks", "neo/cubes", "adventure", SETTINGS}) {
                final File root = player(new File(tmp, "apartado-" + mode + f.hashCode()));
                write(root, f + ImportJournal.ASIDE + (f.equals(SETTINGS) ? "" : "/Unica.dck"), "la unica copia");
                refused(root, zip, mode, "hay un " + f + ImportJournal.ASIDE + " y no se sabe de que es");
            }
            final File zeros = player(new File(tmp, "ceros-" + mode));
            write(zeros, SETTINGS, "\0\0\0\0\0\0\0\0");
            refused(zeros, zip, mode, "no se pueden leer sus ajustes");
            final File copy = player(new File(tmp, "copia-ceros-" + mode));
            new File(copy, SETTINGS).delete();
            write(copy, SETTINGS + ".bak", "");
            refused(copy, zip, mode, "solo queda la copia de sus ajustes, y no se puede leer");
            final File full = player(new File(tmp, "sin-copia-" + mode));
            write(full, "neo/backups", "aqui no se puede escribir la copia previa");
            refused(full, zip, mode, "no se puede guardar la copia previa");

            // Como al arrancar el juego: si solo queda la copia, valen los de la copia.
            final File only = player(new File(tmp, "solo-copia-" + mode));
            new File(only, SETTINGS).delete();
            writeProps(only, SETTINGS + ".bak", "mio", "de la copia", "aiProfile", "Cautious");
            final Properties r = importar(only, zip, mode);
            final Properties p = readProps(only, SETTINGS);
            check(r.getProperty("error") == null && "de la copia".equals(p.getProperty("mio")) && "1".equals(p.getProperty("nuevo"))
                            && (mode == NeoBackup.Mode.ADD ? "Cautious" : "Reckless").equals(p.getProperty("aiProfile")),
                    mode + ": si solo queda la copia de sus ajustes, se funde con ella",
                    mode + ": con solo la copia de sus ajustes: " + r + " " + p);
            check(p.equals(readProps(only, settings[1])),
                    mode + ": y la copia queda como los ajustes nuevos, para que no vuelvan los de antes",
                    mode + ": la copia de los ajustes es otra: " + readProps(only, settings[1]));
        }
    }

    private static void refused(final File root, final File zip, final NeoBackup.Mode mode, final String why)
            throws IOException {
        final Map<String, String> before = data(root);
        final Properties r = importar(root, zip, mode);
        final String[] copies = new File(root, NeoBackup.BACKUPS).list();
        check(before.equals(data(root)) && r.getProperty("error") != null && r.getProperty("partial") == null
                        && (copies == null || copies.length == 0),
                mode + ": no se importa si " + why + ", y no cambia nada",
                mode + ": " + why + ": " + r + " " + data(root));
    }

    /** Lo de este equipo que no va en ninguna copia: ni sale en el zip, ni entra de uno, ni se pierde. */
    private static void ownFiles(final File tmp) throws IOException {
        final String broken = "quest/saves/Rota.dat.broken-20261226-101112-131";
        final File root = player(new File(tmp, "propios"));
        write(root, ImportJournal.FILE, "x");
        write(root, "decks/a.dck" + ImportJournal.ASIDE, "x");
        writes(root, "decks/Icon\r", "x");
        final File out = new File(tmp, "propios.zip");
        NeoBackup.export(places(root), out, true, "1", "linux");
        final java.util.Set<String> in = names(out);
        check(in.contains("data/decks/X.broken-heart.dck") && !in.contains("data/" + broken)
                        && !in.contains("data/decks/Icon\r") && !in.contains("data/" + ImportJournal.FILE)
                        && !in.toString().contains(ImportJournal.ASIDE),
                "lo apartado y el diario no van en una copia, y un mazo llamado X.broken-heart si",
                "una copia lleva lo que no debe, o le falta un mazo: " + in);
        new File(root, ImportJournal.FILE).delete();
        final Properties r = importar(root, zip(new File(tmp, "propios-2.zip"),
                "data/" + ImportJournal.FILE, "malo", "data/decks/b.dck" + ImportJournal.ASIDE, "malo",
                "data/quest/saves/Otra.dat.broken-20261226-101112-131", "malo", "data/decks/Icon\r", "malo",
                "data/quest/saves/Suya.dat", "suya", "data/decks/Suyo.dck", "suyo",
                "adventure/Otro/slot2.sav", "su aventura", NeoBackup.MANIFEST, "format=1\n"), NeoBackup.Mode.REPLACE);
        check(r.getProperty("error") == null && !data(root).containsValue("malo")
                        && new File(root, "decks/Suyo.dck").isFile() && !new File(root, "decks/commander").exists(),
                "ni los escribe una importacion, y lo demas si", "ha escrito lo que no debe: " + r + " " + data(root));
        check("{\"mia\":true}".equals(read(root, "adventure/settings.json")) && new File(root, "adventure/Otro/slot2.sav").isFile()
                        && !new File(root, "adventure/Shandalar").exists(),
                "Reemplazar deja la configuracion de la Aventura de este equipo",
                "Reemplazar ha perdido la configuracion de la Aventura: " + data(root));
        check(new File(root, broken).isFile() && "rota".equals(read(root, broken)),
                "y lo que el juego aparto por ilegible, que no esta en ninguna copia",
                "Reemplazar ha perdido una partida apartada: " + data(root));
    }

    /** Una carpeta enlazada a otro sitio: lo de alli no es de aqui. */
    private static void links(final File tmp) throws IOException {
        final File zip = incoming(new File(tmp, "enlaces.zip"));
        for (final NeoBackup.Mode mode : NeoBackup.Mode.values()) {
            final File there = new File(tmp, "otro-disco-" + mode);
            write(there, "Lejos.dck", "lejos");
            final File root = player(new File(tmp, "enlaces-" + mode));
            final File dead = player(new File(tmp, "enlace-roto-" + mode));
            delete(new File(root, "quest"));
            try {
                Files.createSymbolicLink(new File(root, "quest").toPath(), there.toPath());
                Files.createSymbolicLink(new File(root, "decks/Fuera").toPath(), there.toPath());
                Files.createSymbolicLink(new File(dead, "decks/Roto.dck").toPath(), new File(tmp, "no-existe").toPath());
            } catch (final IOException | UnsupportedOperationException e) {
                System.out.println("  [--]   sin permiso para crear enlaces: esos casos no se prueban");
                return;
            }
            final Map<String, String> before = data(root);
            final Map<String, String> far = tree(there);
            NeoBackup.stage(root, zip, mode);
            NeoBackup.applyPending(places(root), new Stop("done", 1, false));
            NeoBackup.takeResult(root);
            check(before.equals(data(root)) && far.equals(tree(there)),
                    mode + ": al deshacer, un enlace vuelve como enlace y lo del otro lado sigue como estaba",
                    mode + ": deshacer con enlaces: " + tree(there) + " " + data(root));
            final Properties r = importar(root, zip, mode);
            check(r.getProperty("error") == null && "lejos".equals(read(there, "Lejos.dck"))
                            && "suya".equals(read(root, "quest/saves/Suya.dat"))
                            && new File(there, "saves").exists() == (mode == NeoBackup.Mode.ADD),
                    mode + ": y al importar no se borra nada de alli",
                    mode + ": importar con enlaces: " + r + " " + tree(there) + " " + data(root));
            refused(dead, zip, mode, "un enlace roto no deja hacer la copia previa");
        }
    }

    /** Una copia hecha por el juego se importa en el mismo equipo, se llamen como se llamen sus ficheros. */
    private static void oddNames(final File tmp) throws IOException {
        // De una lista pegada con un salto de linea o una tabulacion en el nombre salia un
        // mazo que se llama asi. Windows no los admite: alli se prueba lo demas.
        final File from = new File(tmp, "nombres");
        final boolean any = writes(from, "decks/a\nb.dck", "con un salto") && writes(from, "decks/a\tb.dck", "con un tabulador");
        if (!any) {
            System.out.println("  [--]   este sistema no admite un salto de linea en un nombre: esos no se prueban");
        }
        final String br = any ? "\n" : " ";
        write(from, "decks/a%0Ab.dck", "como apunta el diario el del salto");
        write(from, "decks/100%" + br + "25/c.dck", "en una carpeta");
        write(from, SAVES + "Ana%" + br + "1.dat", "suya");
        writeProps(from, SETTINGS, "nuevo", "1");
        final File zip = new File(tmp, "nombres.zip");
        NeoBackup.export(places(from), zip, true, "1", "linux");
        for (final NeoBackup.Mode mode : NeoBackup.Mode.values()) {
            final File root = new File(tmp, "nombres-" + mode);
            final Properties r = importar(root, zip, mode);
            check(r.getProperty("error") == null && tree(from, "decks").equals(tree(root, "decks")),
                    mode + ": los mazos con un salto de linea, un tabulador o un % en el nombre vuelven todos",
                    mode + ": con nombres raros: " + r + " " + tree(root, "decks"));
        }
        everyStep(new File(tmp, "datos 100%" + br + "%0A"), " con nombres raros", zip,
                SAVES + "Ana%" + br + "1.torneo", "de otra que borro");

        final File never = zip(new File(tmp, "imposible.zip"), "data/decks/Bueno.dck", "x", "data/decks/a\0b.dck", "x",
                NeoBackup.MANIFEST, "format=1\n");
        for (final NeoBackup.Mode mode : NeoBackup.Mode.values()) {
            final File root = player(new File(tmp, "imposible-" + mode));
            final Map<String, String> before = data(root);
            final Properties r = importar(root, never, mode);
            check(before.equals(data(root)) && r.getProperty("error") != null && r.getProperty("partial") == null
                            && !NeoBackup.hasPending(root),
                    mode + ": con un nombre que el sistema no admite falla, y no cambia nada",
                    mode + ": con un nombre que el sistema no admite: " + r + " " + data(root));
        }
    }

    private static void aside(final File root, final String what) {
        new File(root, what).renameTo(new File(root, what + ImportJournal.ASIDE));
    }

    /** Un diario escrito a mano: tipo, ruta, tipo, ruta... */
    private static void journal(final File root, final String state, final String... items) throws IOException {
        final File zip = new File(root, NeoBackup.PENDING);
        final StringBuilder s = new StringBuilder(state).append("\nroot ").append(root.getAbsolutePath())
                .append(File.separator).append("\nzip ").append(zip.length()).append(' ').append(zip.lastModified()).append('\n');
        for (int i = 0; i + 1 < items.length; i += 2) {
            s.append(items[i]).append(' ').append(new File(root, items[i + 1]).getAbsolutePath()).append('\n');
        }
        write(root, ImportJournal.FILE, s.append("end\n").toString());
    }

    // ------------------------------------------------------------------
    // Lo que entra entero o no entra (26-12-2026)

    private static void runs(final File tmp) throws IOException {
        final String[] mine = {"ascent.active", "true", "ascent.act", "2", "ascent.life", "11", "ascent.deck", "Mia",
            "ascent.melee", "true", "ascent.shieldsBroken", "1", "ascent.reward", "1-0", "ascent.reward.melee", "true",
            "ascentChallenge.daily.streak", "4"};
        final String[] over = {"ascent.active", "false", "ascent.shieldsBroken", "3"};
        final String[] theirs = {"ascent.active", "true", "ascent.act", "1", "ascent.life", "30", "ascent.deck", "Suya: 2",
            "ascent.cut", "Sol Ring", "ascent.reward", "2-1", "ascent.reward.life", "30",
            "ascentChallenge.daily", "x", "ascentChallenge.weekly.streak", "2"};
        final String[] challenge = {"ascentChallenge.daily", "x", "ascentChallenge.weekly.streak", "2"};
        final String[] my = {"decks/ascenso/Mia.dck", "mia"};
        final String[] its = {"decks/ascenso/Suya 2.dck", "suya", "decks/ascenso/Suya 2.premio", "suya al ganar"};
        final String[] other = {"decks/ascenso/Suya 2.dck", "otro mazo que se llama igual"};
        final String[] none = {};
        final String[] loose = {"decks/a.dck", "a"};
        final String[] pref = {"otra", "1"};

        merged("con una run en marcha se queda la suya entera, y de la del zip no entra ni el mazo ni el premio", NeoBackup.Mode.ADD,
                folder(tmp, my, mine), folder(tmp, its, theirs), folder(tmp, my, mine));
        merged("sin run en marcha entra la del zip entera, con su premio por elegir y sin restos de la de antes", NeoBackup.Mode.ADD,
                folder(tmp, none, over), folder(tmp, its, theirs), folder(tmp, its, theirs));
        merged("y tambien si el mazo ya esta y es el mismo", NeoBackup.Mode.ADD,
                folder(tmp, its, over), folder(tmp, its, theirs), folder(tmp, its, theirs));
        merged("pero no si hay otro mazo con ese nombre: la run seguiria con el que no es", NeoBackup.Mode.ADD,
                folder(tmp, other, over), folder(tmp, its, theirs), folder(tmp, other, over, challenge));
        merged("ni si el zip no trae el suyo para compararlo", NeoBackup.Mode.ADD,
                folder(tmp, other, over), folder(tmp, my, theirs), folder(tmp, join(other, my), over, challenge));
        merged("una run terminada no entra: no hay nada que traer", NeoBackup.Mode.ADD,
                folder(tmp, none), folder(tmp, none, over), folder(tmp, none));
        merged("la run y el reto quedan como en el zip, sin claves de los de antes", NeoBackup.Mode.REPLACE,
                folder(tmp, my, mine), folder(tmp, its, theirs), folder(tmp, its, theirs));
        merged("y si el zip no trae run, no queda ninguna", NeoBackup.Mode.REPLACE,
                folder(tmp, my, mine), folder(tmp, loose, pref), folder(tmp, loose, pref));

        // Lo que empieza igual y no es de la partida: preferencias y desbloqueos.
        final String[] prefs = {"ascent.rememberArt", "false", "ascentUnlock.mio", "1", "tournament.rivals.PAUPER", "mios",
            "tournament.rivals.ESTANDAR", "mios"};
        final String[] itsPrefs = {"ascent.rememberArt", "true", "ascentUnlock.suyo", "1", "ascent.deckByType", "x",
            "tournament.rivals.PAUPER", "suyos", "tournament.rivals.COMMANDER", "suyos"};
        merged("las preferencias y los desbloqueos entran clave a clave, los que faltan", NeoBackup.Mode.ADD,
                folder(tmp, my, mine, prefs), folder(tmp, its, theirs, itsPrefs),
                folder(tmp, my, mine, itsPrefs, prefs));
        merged("y con Reemplazar, todos los del zip encima de los suyos", NeoBackup.Mode.REPLACE,
                folder(tmp, my, mine, prefs), folder(tmp, its, theirs, itsPrefs),
                folder(tmp, its, theirs, prefs, itsPrefs));

        // El .class lleva todas las claves que se guardan, se usen o no, y leerlo no lo carga.
        final String code = new String(BackupCheck.class.getResourceAsStream("/forge/neo/ascent/AscentRun.class")
                .readAllBytes(), StandardCharsets.ISO_8859_1);
        final Object[] missing = Pattern.compile("(?<![\\w.])ascent\\.\\w+").matcher(code).results()
                .map(MatchResult::group).filter(k -> !AscentRun.Keys.contains(k)).toArray();
        check(code.contains("ascent.seed") && missing.length == 0, "la run no guarda ninguna clave que falte en su lista",
                "faltan en AscentRun.Keys: " + java.util.Arrays.toString(missing));
    }

    private static void events(final File tmp) throws IOException {
        final String[] nueva = {"draft.Nueva.wins", "3", "draft.Nueva.label", "a.b", "draft.Nueva.seats", "1;2"};
        final String[] dots = {"draft.Liga 1.5.wins.losses", "6", "draft.Que? / si.arena", "true", "draft.Vacia.wins", "1",
            "sealed.Mi. liga.pods", "true"};
        final String[] torneo = {"tournament.Torneo 1.format", "PAUPER", "tournament.Torneo 1.roundCount", "1",
            "tournament.Torneo 1.round.0", "0,2", "tournament.Torneo 1.pending", "-1"};
        final String[] skipped = {"draft.Mi. liga.wins", "2", "draft.Mi. liga.losses", "1", "draft.Mi. liga.label", "Suya",
            "draft.Repetida.wins", "1", "draft.Sin mazo.wins", "1", "tournament.Torneo 2.round.0", "1,2", "tournament.Torneo 2.format", "COMMANDER"};
        final File theirs = folder(tmp, new String[] {"decks/commander/b.dck", "b"}, nueva, dots, torneo, skipped, new String[] {
            "draft.Borrada.wins", "4", "draftCurrent", "Nueva", "tournamentCurrent", "Torneo 1", "sealedCurrent", "Borrado"});
        for (final String kind : new String[] {"draft/Mi. liga", "draft/Nueva", "draft/Liga 1.5.wins", "draft/Vacia",
            "draft/Repetida", "draft/Sin mazo", "sealed/Mi. liga"}) {
            event(theirs, kind, kind.substring(kind.indexOf('/') + 1), 7, "suya");
        }
        event(theirs, "draft/Que  si", "Que? / si", 7, "suya");
        event(theirs, "tournament/Torneo 1", "Su mazo", 3, "suya");
        event(theirs, "tournament/Torneo 2", "Su mazo", 3, "suya");

        final String[] mine = {"draft.Repetida.wins", "5", "draft.Repetida.season", "s1", "tournament.Torneo 2.format", "PAUPER",
            "draftCurrent", "Mi. liga"};
        final String[] myDecks = {"decks/commander/a.dck", "a"};
        final File root = folder(tmp, myDecks, mine, new String[] {
            "draft.Nueva.losses", "9", "draft.Nueva.arena", "true", "tournamentCurrent", "Torneo 9"});
        final File want = folder(tmp, join(myDecks, new String[] {"decks/commander/b.dck", "b"}), mine, nueva, dots, torneo,
                new String[] {"tournamentCurrent", "Torneo 1"});
        for (final File f : new File[] {root, want}) {
            event(f, "draft/Mi. liga", "Mi. liga", 3, "mia");
            event(f, "draft/Con otro nombre", "Repetida", 2, "mia");
            event(f, "tournament/Torneo 2", "Mi mazo", 3, "mia");
            new File(f, "decks/draft/Vacia").mkdir();
            write(f, "decks/draft/Sin mazo/ai-1.dck", "mia");
        }
        for (final String kind : new String[] {"draft/Nueva", "draft/Liga 1.5.wins", "draft/Vacia", "sealed/Mi. liga"}) {
            event(want, kind, kind.substring(kind.indexOf('/') + 1), 7, "suya");
        }
        event(want, "draft/Que  si", "Que? / si", 7, "suya");
        event(want, "tournament/Torneo 1", "Su mazo", 3, "suya");

        final Map<String, String> before = tree(root, "decks/draft/Mi. liga");
        merged("cada draft, sellado y torneo del zip entra entero, o si ya lo tiene no entra nada", NeoBackup.Mode.ADD,
                root, theirs, want);
        final Properties p = readProps(root, SETTINGS);
        check(before.equals(tree(root, "decks/draft/Mi. liga")) && p.getProperty("draft.Mi. liga.wins") == null,
                "con dos drafts que se llaman igual se queda el suyo, sin rivales ni resultados del otro",
                "ha mezclado dos drafts que se llaman igual: " + tree(root, "decks/draft/Mi. liga") + " " + p);
        check("5".equals(p.getProperty("draft.Repetida.wins")) && !new File(root, "decks/draft/Repetida").exists(),
                "tambien si el suyo esta en una carpeta con otro nombre: las claves van por el nombre",
                "le ha cambiado los resultados a un draft suyo: " + p);
        check("3".equals(p.getProperty("draft.Nueva.wins")) && p.getProperty("draft.Nueva.losses") == null,
                "el que entra trae sus resultados, sin restos de uno que borro y se llamaba igual",
                "un draft nuevo tiene resultados de otro: " + p);
        check("Torneo 1".equals(p.getProperty("tournamentCurrent")) && "Mi. liga".equals(p.getProperty("draftCurrent")),
                "un torneo que entra se puede seguir, y el draft que tenia a medias sigue siendo ese",
                "no se sabe cual era la partida a medias: " + p);

        final Map<String, String> all = tree(root, "decks", "preferences");
        importar(root, zip(new File(tmp, "sin-ajustes.zip"), NeoBackup.MANIFEST, OLD_MANIFEST,
                "data/decks/draft/Mi. liga/human.dck", "suya", "data/decks/draft/Mi. liga/ai-4.dck", "suya"), NeoBackup.Mode.ADD);
        check(all.equals(tree(root, "decks", "preferences")), "sin ajustes en el zip tampoco mezcla los rivales",
                "un zip sin ajustes mezcla los rivales de dos drafts: " + tree(root, "decks/draft/Mi. liga"));

        final File replaced = folder(tmp, myDecks, mine, new String[] {"tournament.Torneo 9.roundCount", "2",
            "sealed.Suyo.wins", "1", "sealedCurrent", "Suyo", "season.s1.spec", "all", "seasons", "s1", "seasons.made", "4"});
        event(replaced, "draft/Mi. liga", "Mi. liga", 3, "mia");
        event(replaced, "sealed/Suyo", "Suyo", 3, "mia");
        final Properties asInZip = readProps(theirs, SETTINGS);
        asInZip.remove("draft.Borrada.wins"); // no tiene carpeta: son restos
        importar(replaced, new File(theirs.getPath() + ".zip"), NeoBackup.Mode.REPLACE);
        check(asInZip.equals(readProps(replaced, SETTINGS)) && tree(theirs, "decks").equals(tree(replaced, "decks")),
                "Reemplazar deja los drafts, los sellados y los torneos del zip, y ninguno de los suyos",
                "Reemplazar mezcla partidas: " + readProps(replaced, SETTINGS) + " y no " + asInZip);
    }

    private static void seasons(final File tmp) throws IOException {
        final String two = "Dos, el 2\u00ba";
        final String[] mine = {"seasons", "s9", "season.s9.spec", "all", "season.s9.number", "5", "season.s9.events", "Perdida,Otra",
            "season.s9.d0.you", "WW", "season.s9.d0.power", "1,2", "draft.Otra.season", "s9"};
        final String[] s1 = {"season.s1.number", "1", "season.s1.total", "3", "season.s1.spec", "set:KTK", "season.s1.product", "Khans",
            "season.s1.seats", "1;2", "season.s1.events", "Uno," + java.net.URLEncoder.encode(two, "UTF-8") + ",Borrada",
            "season.s1.d0.power", "1.5,2", "season.s1.d0.you", "WL", "season.s1.d2.you", "L",
            "draft.Uno.season", "s1", "draft.Uno.wins", "1", "draft." + two + ".season", "s1"};
        final String[] s2 = {"season.s2.spec", "all", "season.s2.events", "Tres,La+tengo", "season.s2.d0.you", "W"};
        final File root = folder(tmp, new String[0], mine, new String[] {"seasons.made", "5"});
        final File theirs = folder(tmp, new String[0], s1, s2, new String[] {"seasons", "s1,s2,s9", "seasons.made", "7",
            "draft.Tres.season", "s2", "draft.Tres.wins", "1", "draft.La tengo.season", "s2",
            "season.s9.spec", "all", "season.s9.number", "5", "season.s9.events", "Perdida", "season.s9.d0.you", "L",
            "draft.Perdida.season", "s9"});
        final File want = folder(tmp, new String[0], mine, s1, new String[] {"seasons", "s9,s1", "seasons.made", "7",
            "draft.Tres.wins", "1", "draft.Perdida.season", "s9"});
        for (final File f : new File[] {root, want}) {
            event(f, "draft/La tengo", "La tengo", 3, "mia");
            event(f, "draft/Otra", "Otra", 2, "mia");
        }
        for (final String name : new String[] {"Uno", two, "Tres", "La tengo", "Perdida"}) {
            event(theirs, "draft/" + name, name, 3, "suya");
            if (!name.equals("La tengo")) {
                event(want, "draft/" + name, name, 3, "suya");
            }
        }
        merged("una temporada entra si entran todos sus drafts, o ya no existian", NeoBackup.Mode.ADD, root, theirs, want);
        final Properties p = readProps(root, SETTINGS);
        check("s9,s1".equals(p.getProperty("seasons")) && "s1".equals(p.getProperty("draft." + two + ".season"))
                        && "WL".equals(p.getProperty("season.s1.d0.you")),
                "queda en la lista, completa y con sus drafts, tambien con uno borrado hace tiempo",
                "una temporada nueva no ha entrado bien: " + p);
        check(p.getProperty("season.s2.spec") == null && p.getProperty("draft.Tres.season") == null
                        && "1".equals(p.getProperty("draft.Tres.wins")),
                "si ya tiene uno de sus drafts no entra, y ningun draft se queda apuntando a ella",
                "ha entrado una temporada con un draft que no es el suyo: " + p);
        check("WW".equals(p.getProperty("season.s9.d0.you")) && "s9".equals(p.getProperty("draft.Perdida.season")),
                "la suya no cambia, y si recupera un draft que ella tenia apuntado sigue siendo de ella",
                "le ha cambiado su temporada: " + p);

        final File replaced = folder(tmp, new String[] {"decks/a.dck", "a"}, mine, new String[] {"seasons.made", "12",
            "season.s9.d1.you", "L"});
        importar(replaced, new File(theirs.getPath() + ".zip"), NeoBackup.Mode.REPLACE);
        check(readProps(theirs, SETTINGS).equals(readProps(replaced, SETTINGS)),
                "Reemplazar deja las temporadas como en el zip",
                "Reemplazar mezcla temporadas: " + readProps(replaced, SETTINGS));
    }

    private static void withoutDecks(final File tmp) throws IOException {
        final String[] mine = {"draft.Mia.wins", "4", "draft.Mia.season", "s1", "draftCurrent", "Mia", "seasons", "s1", "seasons.made", "1",
            "season.s1.spec", "all", "season.s1.events", "Mia", "tournament.Torneo 1.format", "PAUPER"};
        final String[] theirs = {"draft.Mia.wins", "1", "draft.Mia.arena", "true", "draft.Suya.wins", "2", "draftCurrent", "Suya",
            "seasons", "s2", "seasons.made", "8", "season.s2.spec", "all", "tournament.Torneo 1.pending", "0", "pref", "1"};
        for (final NeoBackup.Mode mode : NeoBackup.Mode.values()) {
            final File root = folder(tmp, new String[0], mine);
            final File want = folder(tmp, new String[0], mine, new String[] {"pref", "1"});
            event(root, "draft/Mia", "Mia", 3, "mia");
            event(want, "draft/Mia", "Mia", 3, "mia");
            merged("un zip con ajustes y sin mazos no toca los resultados de sus drafts ni sus temporadas", mode,
                    root, folder(tmp, new String[0], theirs), want);
        }
    }

    /** Importa la copia de {@code theirs}, hecha con Exportar, y compara todos los ajustes y todos los mazos. */
    private static void merged(final String what, final NeoBackup.Mode mode, final File mine, final File theirs,
                               final File want) throws IOException {
        final File zip = new File(theirs.getPath() + ".zip");
        NeoBackup.export(places(theirs), zip, true, "1", "linux");
        final Properties r = importar(mine, zip, mode);
        final Properties p = readProps(mine, SETTINGS);
        check(r.getProperty("error") == null && readProps(want, SETTINGS).equals(p)
                        && tree(want, "decks").equals(tree(mine, "decks")),
                mode + ": " + what,
                mode + ": no se cumple que " + what + ": " + r + " " + p + " y no " + readProps(want, SETTINGS) + " "
                        + tree(mine, "decks"));
    }

    private static int folders;

    /** Una carpeta de datos con esos mazos y esos ajustes; si uno se repite, vale el ultimo. */
    private static File folder(final File tmp, final String[] decks, final String[]... settings) throws IOException {
        final File root = new File(tmp, "bloque-" + ++folders);
        new File(root, "decks").mkdirs();
        for (int i = 0; i + 1 < decks.length; i += 2) {
            write(root, decks[i], decks[i + 1]);
        }
        String[] all = {};
        for (final String[] s : settings) {
            all = join(all, s);
        }
        writeProps(root, SETTINGS, all);
        return root;
    }

    /** Un draft, un sellado o un torneo como los guarda el motor: su mazo y los de los rivales. */
    private static void event(final File root, final String folder, final String name, final int rivals, final String card)
            throws IOException {
        final String dir = "decks/" + folder + "/";
        // Como si lo hubiera tocado a mano: el motor lo lee igual.
        final String head = name.contains("?") ? "# Name=no\r\n[metadata]\r\n#Name=no\r\n name = " : "[metadata]\nName=";
        write(root, dir + "human.dck", head + name + "\r\n[Main]\n1 " + card + "\nName=no\n");
        for (int i = 1; i <= rivals; i++) {
            write(root, dir + "ai-" + i + ".dck", "[metadata]\nName=AI " + i + "\n[Main]\n1 " + card + "\n");
        }
    }

    private static String[] join(final String[] a, final String[] b) {
        final String[] out = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    // ------------------------------------------------------------------
    // Una campanya de la Quest, con todos sus ficheros o con ninguno (26-12-2026)

    private static final String SAVES = "quest/saves/";

    private static void campaigns(final File tmp) throws IOException {
        // Que se comprueba, lo que tiene, lo que trae el zip y lo que queda.
        final String[][] cases = {
            {"de una campanya que ya tienes no entra nada, tampoco lo que te falta o no se conoce",
                "Ana.dat, Ana.torneo", "Ana.dat, Ana.dat.bak, Ana.torneo, Ana.coliseo-pagado, Ana.algo.nuevo",
                "mia Ana.dat, mia Ana.torneo"},
            {"una que no tienes entra con todos sus ficheros",
                "Otra.dat, Otra.torneo", "Ana.dat, Ana.dat.bak, Ana.torneo, Ana.coliseo-pagado, Ana.algo.nuevo",
                "mia Otra.dat, mia Otra.torneo, suya Ana.dat, suya Ana.dat.bak, suya Ana.torneo, suya Ana.coliseo-pagado, "
                    + "suya Ana.algo.nuevo"},
            {"y sin nada de lo que dejo otra tuya que se llamaba igual y borraste",
                "Ana.dat.bak, Ana.torneo, Ana.torneo-en-juego, Ana.neo-rivales, Ana.algo.nuevo, Anabel.torneo, Ana 2.torneo",
                "Ana.dat, Ana.torneo, Ana.vitrina",
                "mia Anabel.torneo, mia Ana 2.torneo, suya Ana.dat, suya Ana.torneo, suya Ana.vitrina"},
            {"lo que el juego aparto por ilegible se queda, que no va en la copia previa",
                "Ana.dat.broken-20261226-101112-131, Ana.torneo", "Ana.dat",
                "mia Ana.dat.broken-20261226-101112-131, suya Ana.dat"},
            {"Ana.B no es de Ana: entra entera, sin sus restos y sin tocar los de Ana",
                "Ana.dat, Ana.torneo, Ana.B.torneo", "Ana.B.dat, Ana.B.vitrina, Ana.vitrina",
                "mia Ana.dat, mia Ana.torneo, suya Ana.B.dat, suya Ana.B.vitrina"},
            {"y al reves",
                "Ana.B.dat, Ana.B.torneo, Ana.torneo", "Ana.dat, Ana.vitrina, Ana.B.vitrina",
                "mia Ana.B.dat, mia Ana.B.torneo, suya Ana.dat, suya Ana.vitrina"},
            {"si entra una que se llama Ana.dat, la copia de Ana sigue siendo de Ana",
                "Ana.dat, Ana.dat.bak, Ana.torneo", "Ana.dat.dat, Ana.dat.dat.bak, Ana.dat.torneo",
                "mia Ana.dat, mia Ana.dat.bak, mia Ana.torneo, suya Ana.dat.dat, suya Ana.dat.dat.bak, suya Ana.dat.torneo"},
            {"y al reves tambien",
                "Ana.dat.dat, Ana.dat.torneo, Ana.dat.bak", "Ana.dat, Ana.dat.bak, Ana.torneo",
                "mia Ana.dat.dat, mia Ana.dat.torneo, suya Ana.dat, suya Ana.dat.bak, suya Ana.torneo"},
            {"un fichero de una que ya tienes no entra aunque el zip no traiga su .dat",
                "Ana.dat", "Ana.torneo, Ana.dat.bak", "mia Ana.dat"},
            {"y si no la tiene nadie entra lo que te falte",
                "Ana.torneo", "Ana.torneo, Ana.vitrina, Ana.dat.bak",
                "mia Ana.torneo, suya Ana.vitrina, suya Ana.dat.bak"},
            {"lo que no es de ninguna, igual, y lo de una carpeta no es de ninguna",
                "notas.txt, sub/Ana.dat", "Ana.dat, notas.txt, otras.txt, sub/Ana.dat, sub/Ana.vitrina",
                "mia notas.txt, mia sub/Ana.dat, suya Ana.dat, suya otras.txt, suya sub/Ana.vitrina"},
        };
        for (final String[] c : cases) {
            campaign(new File(tmp, "campanya-" + ++folders), c[0], c[1], c[2], c[3]);
        }

        // En Windows, en macOS y en Android "ana.torneo" y "Ana.torneo" son el mismo.
        final String[] any = {"ana.torneo, ANA.neo-rivales", "Ana.dat, Ana.torneo, ana.vitrina",
            "suya Ana.dat, suya Ana.torneo, suya ana.vitrina"};
        final File ignores = new File(tmp, "sin-mayusculas");
        write(ignores, NeoBackup.PENDING.toUpperCase(Locale.ROOT), "");
        campaign(ignores, "sin distinguir mayusculas, los restos de ana son de Ana", any[0], any[1], any[2]);
        final File twins = new File(tmp, "gemelas");
        write(twins, NeoBackup.PENDING.toUpperCase(Locale.ROOT), "");
        campaign(twins, "y si el zip trae las dos, que aqui serian la misma, entra la primera",
                "Otra.dat", "Ana.dat, Ana.torneo, ana.dat, ana.vitrina", "mia Otra.dat, suya Ana.dat, suya Ana.torneo");
        if (!new File(tmp.getPath().toUpperCase(Locale.ROOT)).exists()) {
            campaign(new File(tmp, "mayusculas"), "y si se distinguen, ana es otra", any[0], any[1],
                    "mia ana.torneo, mia ANA.neo-rivales, " + any[2]);
        }

        final File zip = zip(new File(tmp, "campanya.zip"), "data/" + SAVES + "Ana.dat", "suya",
                "data/" + SAVES + "Ana.torneo", "suyo", "data/" + SAVES + "Ana.vitrina", "suya",
                "data/" + SETTINGS, "nuevo=1\n", NeoBackup.MANIFEST, "format=1\n");
        final String[] left = {SAVES + "Ana.torneo", "el de antes", SAVES + "Ana.torneo-en-juego", "",
            SAVES + "Ana.neo-rivales", "los de antes", SAVES + "Ana.1\\2.torneo", "con una barra que no es de carpeta"};
        everyStep(new File(tmp, "restos"), " con restos de una campanya", zip, left);
        refused(player(new File(tmp, "resto-apartado"), join(left, new String[] {
            SAVES + "Ana.torneo" + ImportJournal.ASIDE, "la unica copia"})), zip, NeoBackup.Mode.ADD,
                "al lado de un resto hay un " + ImportJournal.ASIDE + " y no se sabe de que es");
    }

    /**
     * Anyade a quien tiene esos ficheros en quest/saves un zip con esos otros, y compara todos los que
     * quedan. Por dentro dicen de quien son. De lo que se quita tiene que haber copia.
     */
    private static void campaign(final File root, final String what, final String mine, final String theirs,
                                 final String want) throws IOException {
        for (final String f : mine.split(", ")) {
            write(root, SAVES + f, "mia " + f);
        }
        String[] entries = {NeoBackup.MANIFEST, "format=1\n"};
        for (final String f : theirs.split(", ")) {
            entries = join(entries, new String[] {"data/" + SAVES + f, "suya " + f});
        }
        final Map<String, String> expected = new TreeMap<>();
        for (final String f : want.split(", ")) {
            expected.put(SAVES + f.substring(f.indexOf(' ') + 1), f);
        }
        final Properties r = importar(root, zip(new File(root.getPath() + ".zip"), entries), NeoBackup.Mode.ADD);
        final Map<String, String> now = tree(root, "quest");
        now.keySet().removeIf(f -> f.endsWith("/"));
        final StringBuilder lost = new StringBuilder();
        for (final String f : mine.split(", ")) {
            if (!("mia " + f).equals(now.get(SAVES + f)) && (r.getProperty("backup") == null
                    || !names(new File(r.getProperty("backup"))).contains("data/" + SAVES + f))) {
                lost.append(" [").append(f).append(']');
            }
        }
        final long entered = expected.values().stream().filter(f -> f.startsWith("suya ")).count();
        check(r.getProperty("error") == null && expected.equals(now) && lost.length() == 0
                        && String.valueOf(entered).equals(r.getProperty("written"))
                        && String.valueOf(theirs.split(", ").length - entered).equals(r.getProperty("kept")),
                "Anadir: " + what,
                "Anadir: no se cumple que " + what + ": " + r + " " + now.values() + ", sin copia:" + lost);
    }

    // ------------------------------------------------------------------
    // Un zip enorme o estropeado (26-12-2026)

    private static void limits(final File tmp) throws IOException {
        final String big = "data/decks/Grande.dck";
        final int size = 100_000;
        final File zip = zip(new File(tmp, "grande.zip"),
                "data/decks/commander/Los dos.dck", "el del zip",
                "data/quest/saves/Suya.dat", "suya",
                "data/" + SETTINGS, "aiProfile=Reckless\n",
                NeoBackup.MANIFEST, "format=1\n",
                big, repeat('x', size));
        final int entries = 5;
        // El tamanyo que declara es mentira: hay que contar lo que sale.
        overwrite(zip, big, -22, 1, 0, 0, 0);
        try (ZipFile z = new ZipFile(zip)) {
            check(z.size() == entries && z.getEntry(big).getSize() == 1,
                    "el zip de prueba dice que su mazo grande ocupa un byte",
                    "el zip de prueba no miente: " + z.getEntry(big).getSize());
        }
        for (final NeoBackup.Mode mode : NeoBackup.Mode.values()) {
            // Con Anyadir no se escribe el mazo que ya tiene.
            final int bytes = size + "suya".length() + (mode == NeoBackup.Mode.ADD ? 0 : "el del zip".length());
            final File fits = player(new File(tmp, "cabe-" + mode));
            final Properties r = importar(fits, zip, mode, new Limits(entries, bytes));
            check(r.getProperty("error") == null && read(fits, "decks/Grande.dck").length() == size,
                    mode + ": un zip que llega justo al limite de ficheros y de bytes se importa",
                    mode + ": no deja importar uno que cabe: " + r);

            final Limits few = new Limits(entries - 1, bytes);
            unchanged(tmp, zip, mode, few, "tiene un fichero de mas");
            check(few.written == 0, mode + ": y se sabe antes de tocar nada", mode + ": ha escrito " + few.written);
            final Limits full = new Limits(entries, bytes - 1);
            unchanged(tmp, zip, mode, full, "ocupa un byte de mas, aunque diga que ocupa menos");
            check(full.written > 0, mode + ": y lo que ya habia escrito se deshace",
                    mode + ": la prueba no ha llegado a escribir nada");
        }
    }

    private static void damaged(final File tmp) throws IOException {
        // Sin comprimir: un byte cambiado no lo nota nadie mas que la suma del zip.
        final File flipped = new File(tmp, "byte.zip");
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(flipped))) {
            z.setLevel(0);
            for (final String[] e : new String[][] {{"data/decks/commander/Los dos.dck", "el del zip"},
                    {"data/quest/saves/Suya.dat", "suya"}, {NeoBackup.MANIFEST, "format=1\n"}}) {
                z.putNextEntry(new ZipEntry(e[0]));
                z.write(e[1].getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        overwrite(flipped, "suya", 0, 'S');
        check("Suya".equals(content(flipped, "data/quest/saves/Suya.dat")),
                "el zip de prueba tiene un byte cambiado, y se lee sin error",
                "el zip de prueba no esta como se queria");
        // Una linea de comentario: serian unos ajustes buenos si no fuera por lo que ocupan.
        final String huge = "#" + repeat('x', (int) ImportZip.MAX_SMALL);
        final String[][] settings = {{"vacios", ""}, {"a ceros", "\0\0\0\0"}, {"cortados", "aiProfile=Reckless\nmio=\\u00"},
                {"mas grandes de lo que se lee a la memoria", huge}};
        for (final NeoBackup.Mode mode : NeoBackup.Mode.values()) {
            unchanged(tmp, flipped, mode, new NeoBackup.Probe(), "tiene un byte cambiado");
            for (final String[] what : settings) {
                final File zip = zip(new File(tmp, "ajustes-malos.zip"), "data/decks/Bueno.dck", "x",
                        "data/" + SETTINGS, what[1], NeoBackup.MANIFEST, "format=1\n");
                unchanged(tmp, zip, mode, new NeoBackup.Probe(), "trae los ajustes " + what[0]);
            }
        }
        check(!NeoBackup.inspect(zip(new File(tmp, "manifiesto.zip"), NeoBackup.MANIFEST, "format=1\n" + huge)).valid,
                "un manifiesto enorme no se lee entero: no es una copia",
                "se ha leido un manifiesto enorme");
    }

    /** Se rechaza por estropeado, y no cambia nada del jugador. */
    private static void unchanged(final File tmp, final File zip, final NeoBackup.Mode mode, final NeoBackup.Probe probe,
            final String why) throws IOException {
        final File root = player(new File(tmp, "igual"));
        final Map<String, String> before = data(root);
        final Properties r = importar(root, zip, mode, probe);
        check(before.equals(data(root)) && r.getProperty("error", "").startsWith("damaged-backup: ")
                        && r.getProperty("partial") == null && !NeoBackup.hasPending(root),
                mode + ": no se importa si el zip " + why + ", y no cambia nada",
                mode + ": el zip " + why + ": " + r + " " + data(root));
        delete(root);
    }

    /** Con otros limites, y contando lo que ha llegado a escribir. */
    private static final class Limits extends NeoBackup.Probe {
        private int written;

        Limits(final int entries, final long bytes) {
            maxEntries = entries;
            maxBytes = bytes;
        }

        @Override
        void at(final String step) {
            written += step.startsWith("written ") ? 1 : 0;
        }
    }

    /** Cambia bytes de un fichero, contando desde la ultima vez que sale {@code text}. */
    private static void overwrite(final File f, final String text, final int offset, final int... bytes) throws IOException {
        final byte[] all = Files.readAllBytes(f.toPath());
        final int at = new String(all, StandardCharsets.ISO_8859_1).lastIndexOf(text) + offset;
        for (int i = 0; i < bytes.length; i++) {
            all[at + i] = (byte) bytes[i];
        }
        Files.write(f.toPath(), all);
    }

    private static String repeat(final char c, final int n) {
        final char[] out = new char[n];
        java.util.Arrays.fill(out, c);
        return new String(out);
    }

    // ------------------------------------------------------------------

    /** La Aventura dentro de la carpeta de datos, como en la version portable. */
    private static NeoBackup.Places places(final File root) {
        return new NeoBackup.Places(root, new File(root, "adventure"));
    }

    /** Lo que hace el juego: preparar el zip, cerrarse, y aplicarlo al volver a abrirse. */
    private static Properties importar(final File root, final File zip, final NeoBackup.Mode mode) throws IOException {
        return importar(root, zip, mode, new NeoBackup.Probe());
    }

    private static Properties importar(final File root, final File zip, final NeoBackup.Mode mode,
            final NeoBackup.Probe probe) throws IOException {
        NeoBackup.stage(root, zip, mode);
        NeoBackup.applyPending(places(root), probe);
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
        if (Files.isSymbolicLink(f.toPath())) {
            out.put(name, "-> " + Files.readSymbolicLink(f.toPath()));
        } else if (f.isFile()) {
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

    /** Lo escribe, si el sistema admite ese nombre. */
    private static boolean writes(final File root, final String rel, final String text) {
        try {
            write(root, rel, text);
            return true;
        } catch (final IOException e) {
            return false;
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
