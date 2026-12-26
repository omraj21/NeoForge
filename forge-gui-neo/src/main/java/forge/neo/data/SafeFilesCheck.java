package forge.neo.data;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Locale;
import java.util.function.IntConsumer;

import forge.neo.NeoSettings;

/**
 * Que un guardado a medias no se lleve los ajustes del jugador
 * ({@link SafeFiles} y la copia de {@link NeoSettings}), en carpetas
 * temporales. {@code run.cmd safefilescheck}.
 *
 * <p>Cada caso deja la carpeta como la dejaria el fallo y vuelve a leer, que es
 * lo que hace el juego al arrancar.
 */
public final class SafeFilesCheck {

    private SafeFilesCheck() {
    }

    private static final String TEXT = "Señor del Trueno\nsegunda línea 🐉 = #1!";

    private static int passed;
    private static int failed;

    public static void run() {
        passed = 0;
        failed = 0;
        try {
            runChecks();
        } catch (final IOException | RuntimeException e) {
            check(false, "", "ha reventado: " + e);
            e.printStackTrace();
        }
        System.out.printf(Locale.ROOT, "%n  %d bien, %d mal%n", passed, failed);
        if (failed > 0) {
            throw new IllegalStateException(failed + " comprobacion(es) de guardar sin perder nada han fallado");
        }
    }

    private static void runChecks() throws IOException {
        final File tmp = Files.createTempDirectory("neo-safefilescheck").toFile();
        try {
            // --- 1. Guardar y volver a leer --------------------------------
            final File first = start(tmp, "1");
            NeoSettings.set("texto", TEXT);
            NeoSettings.save();
            NeoSettings.reload();
            check(TEXT.equals(value("texto")), "1. acentos, emoji y saltos de linea vuelven igual",
                    "1. ha vuelto otra cosa: " + value("texto"));
            final Object old = identity(first);
            NeoSettings.set("texto", "otro");
            NeoSettings.save();
            check(old == null || !old.equals(identity(first)), "1b. guardar cambia el fichero por otro entero",
                    "1b. guardar vacia el fichero y escribe encima: un corte ahi lo pierde");

            // --- 2 y 3. El fichero roto y la copia sana --------------------
            broken(tmp, "2. vacio", "");
            broken(tmp, "3. cortado en un escape", "#cabecera\na=\\u00");
            broken(tmp, "3b. a ceros, como lo deja un corte de luz", "\0\0\0\0\0\0\0\0");

            // --- 4. Los dos rotos ------------------------------------------
            final File both = twoSessions(tmp, "4");
            write(both, "a=\\u00");
            write(bak(both), "b=\\u00");
            NeoSettings.reload();
            check(value("sesion") == null, "4. con los dos rotos se empieza de cero", "4. lee " + value("sesion"));
            check(asideHas(both, "a=\\u00") && asideHas(both, "b=\\u00"),
                    "4. y lo roto se aparta tal cual", "4. no se ha apartado: " + names(both));
            check(NeoSettings.exists(), "4. y no cuenta como la primera vez que se abre el juego",
                    "4. al que ya jugaba le saldria el tutorial");
            NeoSettings.set("sesion", "nueva");
            NeoSettings.save();
            NeoSettings.reload();
            check("nueva".equals(value("sesion")) && asideHas(both, "a=\\u00") && asideHas(both, "b=\\u00"),
                    "4. guardar despues no toca lo apartado", "4. guardar lo ha tocado: " + names(both));

            // --- 5. Sin fichero --------------------------------------------
            final File none = start(tmp, "5");
            check(value("sesion") == null && names(none).isEmpty() && !NeoSettings.exists(),
                    "5. sin fichero se empieza de cero y no se crea nada", "5. aparece " + names(none));
            final File onlyBak = twoSessions(tmp, "5b");
            Files.delete(onlyBak.toPath());
            NeoSettings.reload();
            check("primera".equals(value("sesion")), "5b. si falta pero hay copia, se usa la copia",
                    "5b. no ha usado la copia: " + value("sesion"));

            // --- Guardar cuando algo va mal --------------------------------
            final File during = twoSessions(tmp, "9");
            write(during, "");
            NeoSettings.save();
            final String kept = read(bak(during));
            NeoSettings.reload();
            check(kept.contains("sesion=primera") && "segunda".equals(value("sesion")),
                    "9. si se rompe con el juego abierto, lo roto no pisa la copia", "9. la copia queda en: " + kept);
            final File full = new File(start(tmp, "7").getParentFile(), "ocupado");
            full.mkdirs();
            write(new File(full, "dentro"), "lo de antes");
            boolean threw = false;
            try {
                SafeFiles.write(full, new byte[] {1});
            } catch (final IOException e) {
                threw = true;
            }
            check(threw && "lo de antes".equals(read(new File(full, "dentro"))),
                    "7. si no se puede cambiar, avisa y lo de antes sigue ahi", "7. " + threw + ", " + names(full));
            final IntConsumer real = SafeFiles.pause;
            SafeFiles.pause = ms -> delete(full); // y mientras se espera, lo sueltan
            String busy;
            try {
                SafeFiles.write(full, "nuevo".getBytes(StandardCharsets.UTF_8));
                busy = read(full);
            } catch (final IOException e) {
                busy = String.valueOf(e);
            } finally {
                SafeFiles.pause = real;
            }
            check("nuevo".equals(busy), "7b. si solo estaba ocupado un momento, insiste y lo guarda", "7b. " + busy);
            start(tmp, "8");
            NeoSettings.set("sesion", "interrumpida");
            Thread.currentThread().interrupt();
            NeoSettings.save();
            final boolean still = Thread.interrupted();
            NeoSettings.reload();
            check(still && "interrumpida".equals(value("sesion")),
                    "8. guardar desde un hilo interrumpido tambien guarda", "8. " + still + ", " + value("sesion"));

            // --- 6. Y nada por medio ---------------------------------------
            String left = "";
            for (final File dir : tmp.listFiles()) {
                for (final String name : dir.list()) {
                    if (name.endsWith(".tmp")) {
                        left += " " + dir.getName() + "/" + name;
                    }
                }
            }
            check(left.isEmpty(), "6. ningun caso deja ficheros temporales", "6. han quedado temporales:" + left);
        } finally {
            // neo.settingsFile se queda apuntando aqui: lo que hay en memoria es de
            // mentira y no puede acabar en los ajustes del jugador.
            delete(tmp);
        }
    }

    /** El fichero acaba en {@code content} y la copia esta sana. */
    private static void broken(final File tmp, final String name, final String content) throws IOException {
        final File f = twoSessions(tmp, name.substring(0, name.indexOf('.')));
        write(f, content);
        NeoSettings.reload();
        check("primera".equals(value("sesion")), name + ": se usa la copia", name + ": lee " + value("sesion"));
        NeoSettings.set("sesion", "tercera");
        NeoSettings.save();
        final String kept = read(bak(f));
        NeoSettings.reload();
        check(kept.contains("sesion=primera") && asideHas(f, content) && "tercera".equals(value("sesion")),
                name + ": al guardar siguen la copia y lo roto", name + ": al guardar queda " + names(f));
    }

    /** Dos sesiones que guardan: la copia se queda en la primera. */
    private static File twoSessions(final File tmp, final String name) throws IOException {
        final File f = start(tmp, name);
        for (final String s : new String[] {"primera", "segunda"}) {
            NeoSettings.set("sesion", s);
            NeoSettings.save();
            NeoSettings.set("cuantos", "2");
            NeoSettings.save();
            NeoSettings.reload();
        }
        return f;
    }

    /** Arranca con los ajustes en una carpeta vacia. */
    private static File start(final File tmp, final String name) {
        final File f = new File(new File(tmp, name), "neo.properties");
        f.getParentFile().mkdirs();
        System.setProperty("neo.settingsFile", f.getPath());
        NeoSettings.reload();
        return f;
    }

    private static String value(final String key) {
        return NeoSettings.get(key, null);
    }

    /** El inodo. En Windows no hay, y alli no se puede mirar: {@code null}. */
    private static Object identity(final File f) throws IOException {
        return Files.readAttributes(f.toPath(), java.nio.file.attribute.BasicFileAttributes.class).fileKey();
    }

    private static File bak(final File f) {
        return new File(f.getPath() + ".bak");
    }

    private static boolean asideHas(final File f, final String content) throws IOException {
        for (final String name : names(f)) {
            if (name.contains(".broken-") && content.equals(read(new File(f.getParentFile(), name)))) {
                return true;
            }
        }
        return false;
    }

    private static java.util.List<String> names(final File f) {
        return Arrays.asList(f.getParentFile().list());
    }

    private static void write(final File f, final String text) throws IOException {
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(final File f) throws IOException {
        return f.exists() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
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
