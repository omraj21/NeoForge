package forge.neo.data;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Properties;
import java.util.UUID;
import java.util.function.IntConsumer;

/**
 * <b>Guardar un fichero del jugador sin jugarse el que ya tenia</b> (26-12-2026).
 *
 * <p>Abrir un fichero para escribirlo lo vacia ANTES de escribir: si el juego se
 * cierra justo ahi se pierden lo nuevo y lo viejo. Aqui se escribe en otro al
 * lado, se baja al disco y se le cambia el nombre de una vez. Tras un corte
 * queda el viejo entero o el nuevo entero, nunca medio.
 *
 * <p>Java puro, sin JavaFX ni motor: las clases de {@code quest/} van tambien
 * en Android, y tiene que valerle a {@link NeoBackup}, que importa los datos
 * antes de arrancar Forge.
 */
public final class SafeFiles {

    private SafeFiles() {
    }

    /**
     * Cambia el contenido de {@code target}, o lo crea. Al volver ya esta en el
     * disco; si falla, el que habia sigue intacto. La carpeta tiene que existir.
     */
    public static void write(final File target, final byte[] content) throws IOException {
        // Un FileChannel se cierra solo si interrumpen el hilo (un FileOutputStream
        // no), y lo que se guardaba se perderia: se escribe igual y luego se
        // devuelve la interrupcion.
        final boolean interrupted = Thread.interrupted();
        try {
            replace(target, content);
        } catch (final ClosedByInterruptException e) {
            write(target, content);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void replace(final File target, final byte[] content) throws IOException {
        Path path = target.getAbsoluteFile().toPath();
        if (Files.isSymbolicLink(path) && Files.exists(path)) {
            // Quien lo tiene enlazado a otra carpeta quiere que se escriba alli.
            path = path.toRealPath();
        }
        final Path folder = path.getParent();
        // Sin createTempFile, que lo crea cerrado (0600) y asi se quedaria el del
        // jugador. Acaba en .tmp porque NeoBackup no exporta los .tmp.
        final Path tmp = folder.resolve("neo-" + UUID.randomUUID() + ".tmp");
        try {
            try (FileChannel out = FileChannel.open(tmp,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                final ByteBuffer left = ByteBuffer.wrap(content);
                while (left.hasRemaining()) {
                    out.write(left);
                }
                // ANTES de cambiar el nombre: si no, un corte de luz puede dejar
                // el nombre nuevo con el contenido a ceros.
                out.force(true);
            }
            // Ya cerrado: Windows no deja mover un fichero abierto.
            move(tmp, path);
        } finally {
            tmp.toFile().delete(); // si se ha movido, ya no esta
        }
        // El cambio de nombre tambien tiene que llegar al disco.
        try (FileChannel dir = FileChannel.open(folder, StandardOpenOption.READ)) {
            dir.force(true);
        } catch (final IOException ignored) {
            // Windows no deja abrir una carpeta. No es un fallo: el fichero ya esta.
        }
    }

    /** Lo que se espera entre un intento y el siguiente, en ms. La prueba lo cambia. */
    static IntConsumer pause = ms -> {
        try {
            Thread.sleep(ms);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    };

    /**
     * En Windows no se puede sustituir un fichero que otro programa tenga cogido, y
     * un antivirus lo coge un instante al verlo cambiar. Se insiste un poco: 150 ms
     * como mucho, y solo si ha fallado.
     */
    private static void move(final Path from, final Path to) throws IOException {
        for (int wait = 10; ; wait *= 2) {
            try {
                try {
                    Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (final AtomicMoveNotSupportedException e) {
                    Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (final IOException e) {
                if (wait > 80) {
                    throw e;
                }
                pause.accept(wait);
            }
        }
    }

    /**
     * {@code Properties} en el formato de {@code neo.properties}: ISO-8859-1 con
     * escapes. Los ficheros de la Quest van en UTF-8: esos, con {@link #write}.
     */
    public static void store(final Properties p, final File target, final String comment) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        p.store(out, comment);
        write(target, out.toByteArray());
    }

    /**
     * Lee lo que escribe {@link #store}. Un fichero cortado es un
     * {@code IOException}, y no unos ajustes vacios que luego se guarden encima.
     */
    public static Properties load(final File target) throws IOException {
        final ByteArrayOutputStream all = new ByteArrayOutputStream();
        // FileInputStream y no Files: que interrumpan el hilo no puede hacer pasar
        // por roto un fichero sano. Y sin preguntar antes cuanto mide: la Aventura
        // es otro proceso, lo puede cambiar justo entonces y se leeria a medias.
        try (FileInputStream in = new FileInputStream(target)) {
            final byte[] part = new byte[8192];
            for (int n = in.read(part); n > 0; n = in.read(part)) {
                all.write(part, 0, n);
            }
        }
        final byte[] content = all.toByteArray();
        // store() siempre pone una cabecera y nunca un byte a cero, que es lo que
        // deja un corte de luz en los ficheros que se estaban escribiendo.
        boolean cut = content.length == 0;
        for (final byte b : content) {
            cut |= b == 0;
        }
        if (cut) {
            throw new IOException("vacio o a ceros: " + target);
        }
        final Properties p = new Properties();
        try {
            p.load(new ByteArrayInputStream(content));
        } catch (final IllegalArgumentException e) {
            // Un escape a medias: Properties no lo da como error de lectura.
            throw new IOException("cortado: " + target, e);
        }
        return p;
    }
}
